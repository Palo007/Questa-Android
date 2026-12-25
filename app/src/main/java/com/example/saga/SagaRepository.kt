package com.example.saga

import androidx.room.withTransaction
import com.example.data.RpgEngine
import com.example.data.RpgRepository
import com.example.data.local.entities.EventLogEntity
import com.example.data.local.entities.TaskEntity
import com.example.saga.data.EmberCreditEntity
import com.example.saga.data.FindEntity
import com.example.saga.data.LanternDatabase
import com.example.saga.data.SagaChoiceEntity
import com.example.saga.data.SagaItemEntity
import com.example.saga.data.SagaMemoryEntity
import com.example.saga.data.SagaStateEntity
import com.example.saga.data.ShadeEntity
import com.example.saga.data.StrikeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** What every write to the game shares, whichever [SagaRepository] it comes from. */
object SagaWrites {
    internal val lock = Mutex()
    private val _replaced = MutableStateFlow(0)

    /** Goes up when the whole game was erased or loaded from a file: what belonged to the old one is void. */
    val replaced: StateFlow<Int> = _replaced.asStateFlow()

    internal fun noteReplaced() = _replaced.update { it + 1 }

    /** Empties the game. Waits for a write that is under way, which would bring old rows back. Not on the main thread. */
    suspend fun wipe(db: LanternDatabase) = lock.withLock {
        db.clearAllTables()
        noteReplaced()
    }
}

/**
 * The game's state: embers counted from the app's event log, the open scene, choices and the save
 * file. From the app's own database it only reads, except for the class of the character.
 */
class SagaRepository(
    private val db: LanternDatabase,
    private val core: RpgRepository,
    val book: SagaBook,
    private val zone: () -> java.time.ZoneId = { com.example.data.boot.BootGate.zoneProvider() },
    private val newSeed: () -> Long = { java.security.SecureRandom().nextLong() },
) {
    private val dao = db.dao()

    /** Every write goes through this, so a double tap cannot pay or play twice. */
    private val mutex = SagaWrites.lock

    /** Counted up to read the view again when only the day has changed. */
    private val refresh = MutableStateFlow(0)

    /** Re-emits after every change of the saga tables, the tags or the tasks. */
    val view: Flow<SagaView> = combine(
        combine(
            dao.observeState(),
            dao.observeCredits(),
            dao.observeChoices(),
            dao.observeMemories(),
            dao.observeItems(),
        ) { _, _, _, _, _ -> },
        combine(dao.observeStrikes(), dao.observeShades(), dao.observeFinds()) { _, _, _ -> },
        core.allTags,
        core.allTasks,
        refresh,
    ) { _, _, _, tasks, _ -> tasks }
        // The flows only say that something changed; the tables are read together.
        .map { tasks -> buildView(db.withTransaction { readAll() }, tasks) }
        .flowOn(Dispatchers.Default)

    /** Only embers, road and Shade of [view]; the task screen always has it on, so the story is not read. */
    val strip: Flow<SagaView> = combine(dao.observeState(), dao.observeCredits(), dao.observeStrikes(), dao.observeShades()) { _, _, _, _ -> }
        .map { buildView(db.withTransaction { readStrip() }, emptyList()) }
        .flowOn(Dispatchers.Default)

    /** The balance, for the header badge. */
    val emberCount: Flow<Int> = combine(dao.observeState(), dao.observeCredits()) { state, credits ->
        balance(state, credits)
    }.distinctUntilChanged()

    // ------------------------------------------------------------ embers and strikes

    /** Creates the state on the first run, then turns new log events into credits and strikes. Idempotent. */
    suspend fun collectEmbers(): Collected = mutex.withLock {
        val z = zone()
        val pause = core.readSyncPrefs()
        val pausedNow = pause?.paused == true
        val state = startStrikes(trackPause(ensureState(), pausedNow, pause?.pausedAt, z), z)
        val from = SagaEngine.date(state.startDay).atStartOfDay(z).toInstant().toEpochMilli()
        val tallies = tallyHabits()
        val events = core.getCountableLogsSync(from, Long.MAX_VALUE).map { it.toEvent(tallies) }
        val virtueByTask = virtueByTask(decodeMap(state.tagLinksJson)) + decodeMap(state.taskLinksJson)
        val existing = dao.credits().map { it.toCredit() }
        val result = SagaEngine.credit(
            events = events,
            existing = existing,
            startDay = state.startDay,
            pausedDays = pause?.pausedDays.orEmpty().toSet() + pausedSpan(state, z),
            zone = z,
            pausedNow = pausedNow,
            virtueOf = { virtueByTask[it] },
        )
        val shade = ensureShade(state, z)
        val known = dao.strikes().map { it.toStrike() }
        val struck = SagaEngine.strikes(events, known, state.strikeDay, z, shade?.vowTaskId).toMutableList()
        val lantern = fullLantern(events, known, z)
        if (lantern != null) struck += lantern
        val finds = newFinds(state, existing + result.added)
        val newKeys = struck.mapTo(HashSet()) { it.eventKey } + result.added.map { it.eventKey }
        if (newKeys.isEmpty() && finds.isEmpty()) return@withLock Collected()

        // With no Shade left to come, strikes after the last fall help nothing and are not announced.
        val forNext = shade?.fellBy != null && moreShades(shade)
        var hit = shade
        db.withTransaction {
            dao.addCredits(result.added.map { EmberCreditEntity(it.localDay, it.taskId, it.eventKey, it.embers, it.virtue) })
            if (result.missedBefore >= SagaEngine.WELCOME_BACK_AFTER && classChosen(state)) {
                dao.putState(state.copy(welcomePending = true))
            }
            dao.addStrikes(struck.map { it.toEntity(shade?.stage ?: 0) })
            dao.addFinds(finds)
            if (shade != null && shade.fellBy == null) {
                val all = dao.strikes().filter { it.stage == shade.stage }.map { it.toStrike() }
                SagaEngine.fellingStrike(shade.health, shade.carried, all)?.let {
                    hit = shade.copy(fellBy = it.title).also { fallen -> dao.putShade(fallen) }
                }
            }
        }
        Collected(
            embers = result.added.sumOf { it.embers },
            strikes = if (shade == null || (shade.fellBy != null && !forNext)) 0 else struck.sumOf { it.strikes },
            shadeName = shade?.let { book.shade(it.stage) }?.let { SagaContent.fill(it.name, words(state)) },
            damage = shade?.let { damage(it, dao.strikes()) } ?: 0,
            health = shade?.health ?: 0,
            fell = shade != null && shade.fellBy == null && hit?.fellBy != null,
            forNext = forNext,
            fullLantern = lantern != null,
            find = finds.isNotEmpty(),
            newestAt = events.filter { it.key in newKeys }.maxOfOrNull { it.timestamp } ?: 0,
        )
    }

    /** Ids of tally-only habits. Their bulk reps carry no mark of their own in the log. */
    private suspend fun tallyHabits(): Set<String> =
        core.getAllTasksSync().filter { it.isTally() }.mapTo(HashSet()) { it.id }

    private fun TaskEntity.isTally() = type == "habit" && difficulty.lowercase() == "log"

    private fun TaskEntity.canStrike() = type == "daily" || (type == "habit" && !isTally() && up != false)

    private fun EventLogEntity.toEvent(tallies: Set<String>) = EmberEvent(
        key = uid ?: "id:$id",
        timestamp = timestamp,
        kind = kind,
        taskId = taskId,
        direction = direction,
        taskType = taskType,
        title = taskTitle,
        streak = streak,
        value = value,
        logOnly = taskId in tallies || payloadJson?.contains("\"log\":true") == true,
        late = payloadJson?.contains("\"late\":true") == true,
    )

    /** Whether a later stage has a Shade, which left over strikes can help against. */
    private fun moreShades(shade: ShadeEntity) = book.stages.any { it.number > shade.stage && book.shade(it.number) != null }

    /** Strikes count from the day the game first knows them, never for older history. */
    private suspend fun startStrikes(state: SagaStateEntity, z: java.time.ZoneId): SagaStateEntity =
        if (state.strikeDay != 0) state
        else state.copy(strikeDay = SagaEngine.dayOf(core.physicalNow(), z)).also { dao.putState(it) }

    /**
     * The Shade of the stage the hero is in, made on first sight. Null when the road is walked, the
     * stage has none, or the scene it would guard is already open (a game older than the Shades).
     */
    private suspend fun ensureShade(state: SagaStateEntity, z: java.time.ZoneId): ShadeEntity? {
        val roadId = book.road.getOrNull(state.walked) ?: return null
        val stage = book.stageOf(roadId) ?: return null
        if (book.shade(stage.number) == null) return null
        val shades = dao.shades()
        val known = shades.firstOrNull { it.stage == stage.number }
        if (known != null) {
            // Until its first strike it still fits itself to the log, which a backup may have just brought.
            val touched = known.fellBy != null || known.carried != 0 || dao.strikes().any { it.stage == known.stage }
            val fitted = if (touched) known else known.copy(health = usualHealth(z))
            if (fitted != known) dao.putShade(fitted)
            return fitted
        }
        if (state.openKind == KIND_ROAD && state.openSceneId != null && roadId == stage.scenes.last()) return null

        val health = usualHealth(z)
        val before = shades.lastOrNull { it.stage < stage.number }
        val excess = if (before == null) 0 else before.carried + dao.strikes().filter { it.stage == before.stage }.sumOf { it.strikes } - before.health
        return ShadeEntity(stage = stage.number, health = health, carried = SagaEngine.carryOver(excess, health))
            .also { dao.putShade(it) }
    }

    /** Health for a Shade that appears today, from the days before today. */
    private suspend fun usualHealth(z: java.time.ZoneId): Int {
        val today = java.time.Instant.ofEpochMilli(core.physicalNow()).atZone(z).toLocalDate()
        val firstDay = today.minusDays(SagaEngine.PACE_DAYS.toLong())
        fun millis(d: java.time.LocalDate) = d.atStartOfDay(z).toInstant().toEpochMilli()
        val tallies = tallyHabits()
        val history = core.getCountableLogsSync(millis(firstDay), millis(today) - 1).map { it.toEvent(tallies) }
        return SagaEngine.shadeHealth(SagaEngine.strikes(history, emptyList(), SagaEngine.dayStamp(firstDay), z))
    }

    /** The bonus for today once every daily due today is done today, or null. */
    private suspend fun fullLantern(events: List<EmberEvent>, known: List<Strike>, z: java.time.ZoneId): Strike? {
        val now = core.physicalNow()
        val today = SagaEngine.dayOf(now, z)
        val key = FULL_LANTERN + today
        if (known.any { it.eventKey == key }) return null
        // "done" alone may still be yesterday's tick, before the new day has started in the app.
        val ticked = events.filter { it.kind == "complete" && !it.late && SagaEngine.dayOf(it.timestamp, z) == today }
            .mapTo(HashSet()) { it.taskId }
        if (ticked.isEmpty()) return null
        val due = dueToday(core.getAllTasksSync(), z)
        if (due.isEmpty() || due.any { !it.done || it.id !in ticked }) return null
        return Strike(key, today, "", "Every daily of the day", SagaEngine.FULL_LANTERN_STRIKES, now)
    }

    private fun dueToday(tasks: List<TaskEntity>, z: java.time.ZoneId): List<TaskEntity> {
        val dow = java.time.Instant.ofEpochMilli(core.physicalNow()).atZone(z).dayOfWeek.value % 7
        return tasks.filter { it.type == "daily" && RpgEngine.isDailyDueOn(it, dow) }
    }

    /** One find for each day with enough different tasks; none comes twice before all were found. */
    private suspend fun newFinds(state: SagaStateEntity, credits: List<Credit>): List<FindEntity> {
        if (book.finds.isEmpty()) return emptyList()
        val had = dao.finds()
        val days = had.mapTo(HashSet()) { it.localDay }
        val times = had.groupingBy { it.findId }.eachCount().toMutableMap()
        return credits.groupingBy { it.localDay }.eachCount()
            .filter { (day, tasks) -> day >= state.strikeDay && tasks >= SagaEngine.FIND_AT && day !in days }
            .keys.sorted()
            .map { day ->
                val least = book.finds.minOf { times[it.id] ?: 0 }
                val pool = book.finds.filter { (times[it.id] ?: 0) == least }
                val pick = pool[Math.floorMod(newSeed(), pool.size.toLong()).toInt()]
                times[pick.id] = least + 1
                FindEntity(day, pick.id)
            }
    }

    /** Reads the view again, for a new day. */
    fun lookAgain() = refresh.update { it + 1 }

    /**
     * Remembers the last pause from its first to its last day. The app itself lists a paused day
     * only when it was opened on it, so a pause spent away would look like missed days.
     */
    private suspend fun trackPause(state: SagaStateEntity, paused: Boolean, changedAt: Long?, z: java.time.ZoneId): SagaStateEntity {
        val now = core.physicalNow()
        val day = SagaEngine.dayOf((changedAt ?: now).coerceIn(0L, now), z)
        val open = state.pausedFrom != 0 && state.pausedTo == 0
        val tracked = when {
            paused && !open -> state.copy(pausedFrom = day, pausedTo = 0)
            !paused && open -> state.copy(pausedTo = maxOf(day, state.pausedFrom))
            else -> return state
        }
        dao.putState(tracked)
        return tracked
    }

    private fun pausedSpan(state: SagaStateEntity, z: java.time.ZoneId): Set<Int> {
        if (state.pausedFrom == 0) return emptySet()
        val end = SagaEngine.date(if (state.pausedTo != 0) state.pausedTo else SagaEngine.dayOf(core.physicalNow(), z))
        return generateSequence(SagaEngine.date(state.pausedFrom)) { it.plusDays(1) }
            .takeWhile { !it.isAfter(end) }
            .mapTo(HashSet()) { SagaEngine.dayStamp(it) }
    }

    /** taskId -> the virtue of the first of its tags that has a link. */
    private suspend fun virtueByTask(links: Map<String, String>): Map<String, String> {
        if (links.isEmpty()) return emptyMap()
        // A task may still hold a tag NAME instead of its id (see RpgRepository.bulkUpdateTags).
        val idByName = core.getAllTagsSync().associate { it.name to it.id }
        return core.allTasks.first().mapNotNull { task ->
            task.tags.firstNotNullOfOrNull { links[idByName[it] ?: it] }?.let { task.id to it }
        }.toMap()
    }

    suspend fun noteDeathFlag(needsDeathAcknowledge: Boolean) = mutex.withLock {
        val state = ensureState()
        if (needsDeathAcknowledge == state.deathNoted) return@withLock
        dao.putState(
            state.copy(
                deathNoted = needsDeathAcknowledge,
                comebackPending = state.comebackPending || (needsDeathAcknowledge && state.classId != null),
            )
        )
    }

    // ------------------------------------------------------------ play

    /** Opens what `view.next` says. A road scene costs 1 ember. */
    suspend fun openNext() = mutex.withLock {
        val state = ensureState()
        if (openScene(state) != null) return@withLock
        ensureShade(state, zone())
        val all = readAll()
        val next = nextStep(state, all)
        val (sceneId, kind) = when (next) {
            is NextStep.Prologue -> next.sceneId to KIND_PROLOGUE
            is NextStep.Extra -> next.sceneId to if (state.comebackPending) KIND_COMEBACK else KIND_WELCOME
            is NextStep.Road -> next.sceneId to KIND_ROAD
            is NextStep.ChooseClass, NextStep.RoadGoesOn -> return@withLock
        }
        if (next is NextStep.Road && next.guarded) return@withLock
        val cost = if (kind == KIND_ROAD) 1 else 0
        if (balance(state, all.credits) < cost) return@withLock
        dao.putState(
            state.copy(
                embersSpent = state.embersSpent + cost,
                openSceneId = sceneId,
                openKind = kind,
                openSeed = newSeed(),
                openResultId = null,
            )
        )
    }

    /** [shownAlly] = the ally in the odds the user saw. If another one stands there now, nothing is rolled. */
    suspend fun choose(
        choiceId: String,
        useSkill: Boolean,
        inputs: Map<String, String>,
        useAlly: Boolean = false,
        shownAlly: String? = null,
    ) = mutex.withLock {
        val state = dao.state() ?: return@withLock
        val scene = openScene(state) ?: return@withLock
        if (state.openResultId != null) return@withLock
        val choice = scene.choices.firstOrNull { it.id == choiceId } ?: return@withLock
        val hero = hero(state, readAll())
        if (!SagaEngine.meets(choice.requires, hero)) return@withLock

        var record = SagaChoiceEntity(sceneId = scene.id, choiceId = choice.id, at = core.physicalNow())
        var outcome = choice.result
        var skillStage = 0
        var allyStage = 0
        val roll = choice.roll
        if (roll != null) {
            val stage = book.stageOf(scene.id)
            if (useSkill && stage != null && skillReady(state)) skillStage = stage.number
            val (d1, d2) = SagaEngine.dice(state.openSeed)
            val ally = if (useAlly && stage != null) allyOf(state, dao.shades(), dao.strikes(), core.getAllTasksSync()) else null
            if (useAlly && shownAlly != null && ally != shownAlly) {
                lookAgain()
                return@withLock
            }
            if (ally != null && stage != null) allyStage = stage.number
            val bonus = virtueValue(hero, roll.virtue) + (if (skillStage != 0) SagaEngine.SKILL_BONUS else 0) +
                if (ally != null) SagaEngine.ALLY_BONUS else 0
            val tier = SagaEngine.tier(d1 + d2 + bonus, roll.target)
            outcome = outcomeOf(choice, tier)
            record = record.copy(
                tier = tier.id, die1 = d1, die2 = d2, bonus = bonus, target = roll.target, skillUsed = skillStage != 0,
                allyTitle = ally,
            )
        }

        val words = decodeMap(state.wordsJson).toMutableMap()
        for (input in scene.inputs) {
            val typed = inputs[input.key] ?: continue
            var word = typed.trim().take(input.maxLength.coerceAtLeast(0))
            if (word.isNotEmpty() && word.last().isHighSurrogate()) word = word.dropLast(1)
            words[input.key] = word.trim().ifEmpty { input.default }
        }

        db.withTransaction {
            val seq = dao.addChoice(record)
            outcome?.memories?.forEach { dao.addMemory(SagaMemoryEntity(memoryId = it)) }
            outcome?.items?.forEach { dao.addItem(SagaItemEntity(itemId = it)) }
            dao.putState(
                state.copy(
                    openResultId = seq,
                    wordsJson = encodeMap(words),
                    skillUsedStage = if (skillStage != 0) skillStage else state.skillUsedStage,
                    allyUsedStage = if (allyStage != 0) allyStage else state.allyUsedStage,
                )
            )
        }
    }

    /** "Continue" after a result. */
    suspend fun finishScene() = mutex.withLock {
        val state = dao.state() ?: return@withLock
        if (state.openSceneId == null || state.openResultId == null) return@withLock
        val closed = state.copy(openSceneId = null, openKind = null, openSeed = 0, openResultId = null)
        val after = when (state.openKind) {
            KIND_PROLOGUE -> closed.copy(prologueWalked = state.prologueWalked + 1)
            KIND_COMEBACK -> closed.copy(comebackPending = false)
            KIND_WELCOME -> closed.copy(welcomePending = false)
            else -> closed.copy(walked = state.walked + 1)
        }
        dao.putState(after)
        ensureShade(after, zone())
    }

    suspend fun chooseClass(classId: String) = mutex.withLock {
        val state = ensureState()
        if (state.classId != null || state.prologueWalked < book.prologue.size) return@withLock
        if (openScene(state) != null || book.classInfo(classId) == null) return@withLock
        // Character first: if this is cut short, the choice is simply asked again.
        core.editCharacter { it.copy(cls = classId) }
        dao.putState(state.copy(classId = classId))
    }

    suspend fun linkTag(tagId: String, virtueId: String?) = mutex.withLock {
        val state = ensureState()
        val links = decodeMap(state.tagLinksJson).toMutableMap()
        val virtue = Virtue.of(virtueId)
        if (virtue == null) links.remove(tagId) else links[tagId] = virtue.id
        dao.putState(state.copy(tagLinksJson = encodeMap(links)))
    }

    /** A task's own link wins over its tags. */
    suspend fun linkTask(taskId: String, virtueId: String?) = mutex.withLock {
        val state = ensureState()
        val links = decodeMap(state.taskLinksJson).toMutableMap()
        val virtue = Virtue.of(virtueId)
        if (virtue == null) links.remove(taskId) else links[taskId] = virtue.id
        dao.putState(state.copy(taskLinksJson = encodeMap(links)))
    }

    /** One vow per stage, while its Shade stands. A new one only when the chosen task can no longer strike. */
    suspend fun vow(taskId: String) = mutex.withLock {
        val shade = ensureShade(ensureState(), zone()) ?: return@withLock
        val tasks = core.getAllTasksSync()
        if (vowStands(shade, tasks) || shade.fellBy != null) return@withLock
        val task = tasks.firstOrNull { it.id == taskId && it.canStrike() } ?: return@withLock
        dao.putShade(shade.copy(vowTaskId = task.id, vowTitle = task.title))
    }

    private fun vowStands(shade: ShadeEntity, tasks: List<TaskEntity>) =
        shade.vowTaskId != null && tasks.any { it.id == shade.vowTaskId && it.canStrike() }

    // ------------------------------------------------------------ save file

    suspend fun exportSave(): String = mutex.withLock { saveText() }

    private suspend fun saveText(): String {
        ensureState()
        val all = db.withTransaction { readAll() }
        return saveJson.encodeToString(
            SaveFile.serializer(),
            SaveFile(
                format = SAVE_FORMAT,
                version = SAVE_VERSION,
                state = all.state!!,
                credits = all.credits,
                choices = all.choices,
                memories = all.memories,
                items = all.items,
                strikes = all.strikes,
                shades = all.shades,
                finds = all.finds,
            ),
        )
    }

    /**
     * False = not a valid save file, nothing changed. [keep] gets the present game as a save file
     * before it is replaced; when it throws, nothing changes either.
     */
    suspend fun importSave(json: String, keep: suspend (String) -> Unit = {}): Boolean = mutex.withLock {
        val save = try {
            saveJson.decodeFromString(SaveFile.serializer(), json).takeIf { isValid(it) }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            null
        } ?: return@withLock false
        keep(saveText())
        db.withTransaction {
            dao.clearState()
            dao.clearCredits()
            dao.clearChoices()
            dao.clearMemories()
            dao.clearItems()
            dao.clearStrikes()
            dao.clearShades()
            dao.clearFinds()
            dao.putState(save.state)
            dao.addCredits(save.credits)
            save.choices.forEach { dao.addChoice(it) }
            save.memories.forEach { dao.addMemory(it) }
            save.items.forEach { dao.addItem(it) }
            dao.addStrikes(save.strikes)
            save.shades.forEach { dao.putShade(it) }
            dao.addFinds(save.finds)
        }
        SagaWrites.noteReplaced()
        // The class belongs to the character row, which is not part of the save file.
        val cls = save.state.classId
        if (cls != null && core.character.first()?.cls != cls) core.editCharacter { it.copy(cls = cls) }
        true
    }

    private fun isValid(save: SaveFile): Boolean {
        fun unique(keys: List<Any>) = keys.size == keys.toSet().size
        fun isDay(stamp: Int) = try {
            SagaEngine.date(stamp)
            stamp > 0
        } catch (e: java.time.DateTimeException) {
            false
        }
        val s = save.state
        if (save.format != SAVE_FORMAT || save.version !in 1..SAVE_VERSION) return false
        if (s.id != 1 || !isDay(s.startDay)) return false
        if (s.embersSpent < 0 || s.prologueWalked < 0 || s.walked < 0 || s.skillUsedStage < 0) return false
        if ((s.pausedFrom != 0 && !isDay(s.pausedFrom)) || (s.pausedTo != 0 && !isDay(s.pausedTo))) return false
        if (s.classId != null && book.classInfo(s.classId) == null) return false
        decodeMap(s.wordsJson) // throws when not a map of strings
        if (decodeMap(s.tagLinksJson).values.any { Virtue.of(it) == null }) return false
        if (decodeMap(s.taskLinksJson).values.any { Virtue.of(it) == null }) return false
        if ((s.strikeDay != 0 && !isDay(s.strikeDay)) || s.allyUsedStage < 0) return false
        if (save.strikes.any { !isDay(it.localDay) || it.eventKey.isEmpty() || it.strikes !in 1..MAX_STRIKE || it.stage < 0 }) return false
        if (save.shades.any { it.stage <= 0 || it.health !in 1..MAX_HEALTH || it.carried !in 0..it.health }) return false
        if (save.finds.any { !isDay(it.localDay) }) return false
        if (!unique(save.strikes.map { it.eventKey }) || !unique(save.shades.map { it.stage }) || !unique(save.finds.map { it.localDay })) return false
        if (s.openSceneId == null) {
            if (s.openKind != null || s.openResultId != null) return false
        } else {
            if (s.openKind !in KINDS) return false
            // An open result must be one the book can show, or the scene could never be left.
            if (s.openResultId != null) {
                val made = save.choices.firstOrNull { it.seq == s.openResultId && it.sceneId == s.openSceneId } ?: return false
                val scene = openScene(s)
                if (scene != null) {
                    val choice = scene.choices.firstOrNull { it.id == made.choiceId } ?: return false
                    if (outcomeOf(choice, Tier.of(made.tier)) == null) return false
                }
            }
        }
        if (save.credits.any {
                !isDay(it.localDay) || it.taskId.isEmpty() || it.embers !in 0..SagaEngine.DAILY_CAP ||
                    (it.virtue != null && Virtue.of(it.virtue) == null)
            }
        ) return false
        if (!unique(save.credits.map { it.localDay to it.taskId }) || !unique(save.credits.map { it.eventKey })) return false
        if (save.choices.any {
                it.seq <= 0 || (it.tier != null && Tier.of(it.tier) == null) || it.die1 !in 0..6 || it.die2 !in 0..6
            }
        ) return false
        return unique(save.choices.map { it.seq }) &&
            save.memories.all { it.seq > 0 } && save.items.all { it.seq > 0 } &&
            unique(save.memories.map { it.seq }) && unique(save.memories.map { it.memoryId }) &&
            unique(save.items.map { it.seq }) && unique(save.items.map { it.itemId })
    }

    // ------------------------------------------------------------ reading

    private class Tables(
        val state: SagaStateEntity?,
        val credits: List<EmberCreditEntity>,
        val choices: List<SagaChoiceEntity>,
        val memories: List<SagaMemoryEntity>,
        val items: List<SagaItemEntity>,
        val strikes: List<StrikeEntity>,
        val shades: List<ShadeEntity>,
        val finds: List<FindEntity>,
    )

    private suspend fun readAll() = Tables(
        dao.state(), dao.credits(), dao.choices(), dao.memories(), dao.items(), dao.strikes(), dao.shades(), dao.finds(),
    )

    /** Without the story: no open scene, choices, memories, items or finds. */
    private suspend fun readStrip() = Tables(
        dao.state()?.copy(openSceneId = null), dao.credits(), emptyList(), emptyList(), emptyList(), dao.strikes(), dao.shades(), emptyList(),
    )

    private suspend fun ensureState(): SagaStateEntity = dao.state()
        ?: SagaStateEntity(startDay = SagaEngine.dayOf(core.physicalNow(), zone())).also { dao.putState(it) }

    private fun balance(state: SagaStateEntity?, credits: List<EmberCreditEntity>): Int =
        if (state == null) 0
        else (SagaEngine.GIFT_EMBERS + credits.sumOf { it.embers } - state.embersSpent).coerceAtLeast(0)

    private fun classChosen(state: SagaStateEntity) =
        state.classId != null && state.prologueWalked >= book.prologue.size

    private fun openScene(state: SagaStateEntity): Scene? = state.openSceneId?.let(book::scene)

    private fun hero(state: SagaStateEntity, all: Tables) = HeroFacts(
        cls = state.classId,
        virtues = SagaEngine.virtues(
            Virtue.of(book.classInfo(state.classId)?.virtue),
            all.credits.groupingBy { it.virtue }.eachCount(),
        ),
        memories = all.memories.mapTo(LinkedHashSet()) { it.memoryId },
        items = all.items.mapTo(LinkedHashSet()) { it.itemId },
    )

    private fun virtueValue(hero: HeroFacts, virtueId: String): Int =
        Virtue.of(virtueId)?.let { hero.virtues[it] } ?: 0

    private fun outcomeOf(choice: Choice, tier: Tier?): Outcome? = when (tier) {
        null -> choice.result
        Tier.TRIUMPH -> choice.triumph
        Tier.COST -> choice.cost
        Tier.SETBACK -> choice.setback
    }

    private fun skillReady(state: SagaStateEntity): Boolean {
        if (state.openKind != KIND_ROAD || state.classId == null) return false
        val stage = state.openSceneId?.let(book::stageOf) ?: return false
        return state.skillUsedStage != stage.number
    }

    private fun nextStep(state: SagaStateEntity, all: Tables): NextStep {
        book.prologue.getOrNull(state.prologueWalked)?.let { return NextStep.Prologue(it) }
        if (state.classId == null) {
            val leans = all.choices.filter { it.sceneId in book.prologue }.mapNotNull { c ->
                book.scene(c.sceneId)?.choices?.firstOrNull { it.id == c.choiceId }?.leans
            }
            return NextStep.ChooseClass(SagaEngine.suggestClass(leans))
        }
        if (state.comebackPending && book.scene(book.comeback) != null) return NextStep.Extra(book.comeback)
        if (state.welcomePending && book.scene(book.welcomeBack) != null) return NextStep.Extra(book.welcomeBack)
        val roadId = book.road.getOrNull(state.walked) ?: return NextStep.RoadGoesOn
        val scene = SagaEngine.resolve(book, roadId, hero(state, all)) ?: return NextStep.RoadGoesOn
        val stage = book.stageOf(roadId) ?: return NextStep.RoadGoesOn
        val guarded = roadId == stage.scenes.last() && all.shades.any { it.stage == stage.number && it.fellBy == null }
        return NextStep.Road(scene.id, stage, stage.scenes.indexOf(roadId) + 1, guarded)
    }

    private fun damage(shade: ShadeEntity, strikes: List<StrikeEntity>): Int =
        (shade.carried + strikes.filter { it.stage == shade.stage }.sumOf { it.strikes }).coerceAtMost(shade.health)

    /** Who can stand with the hero on a roll now: the vowed task if done today, or the longest streak. */
    private fun allyOf(
        state: SagaStateEntity,
        shades: List<ShadeEntity>,
        strikes: List<StrikeEntity>,
        tasks: List<TaskEntity>,
    ): String? {
        if (state.openKind != KIND_ROAD) return null
        val stage = state.openSceneId?.let(book::stageOf) ?: return null
        if (state.allyUsedStage == stage.number) return null
        val shade = shades.firstOrNull { it.stage == stage.number }
        val today = SagaEngine.dayOf(core.physicalNow(), zone())
        if (shade?.vowTaskId != null && strikes.any { it.localDay == today && it.taskId == shade.vowTaskId }) return shade.vowTitle
        return tasks.filter { it.type == "daily" && (it.streak ?: 0) >= SagaEngine.STREAK_DAYS }.maxByOrNull { it.streak ?: 0 }?.title
    }

    private fun shadeView(info: ShadeInfo, shade: ShadeEntity, all: Tables, tasks: List<TaskEntity>, words: Map<String, String>) = ShadeView(
        name = SagaContent.fill(info.name, words),
        picture = info.picture,
        pictureAlt = info.pictureAlt,
        text = shadeText(info, shade, words),
        health = shade.health,
        damage = if (shade.fellBy != null) shade.health else damage(shade, all.strikes),
        fallen = shade.fellBy != null,
        vow = shade.vowTitle.takeIf { vowStands(shade, tasks) },
        moreToCome = moreShades(shade),
    )

    // The task's title goes in last, so braces in it are left alone.
    private fun shadeText(info: ShadeInfo, shade: ShadeEntity, words: Map<String, String>): String =
        if (shade.fellBy == null) SagaContent.fill(info.arrives, words)
        else SagaContent.fill(info.falls, words).replace("{task}", "\u201c${shade.fellBy}\u201d")

    private fun todayView(all: Tables, tasks: List<TaskEntity>): TodayView {
        val z = zone()
        val today = SagaEngine.dayOf(core.physicalNow(), z)
        val credits = all.credits.filter { it.localDay == today }
        val strikes = all.strikes.filter { it.localDay == today }
        val find = all.finds.firstOrNull { it.localDay == today }
        val due = dueToday(tasks, z)
        return TodayView(
            strikes = strikes.groupBy { it.taskId }.values.map { list ->
                StrikeLine(list.first().title, list.sumOf { it.strikes }, list.flatMapTo(LinkedHashSet()) { it.toStrike().notes })
            },
            toNextEmber = SagaEngine.tasksToNextEmber(credits.size, credits.sumOf { it.embers }),
            toFind = if (find != null || book.finds.isEmpty()) null else (SagaEngine.FIND_AT - credits.size).coerceAtLeast(1),
            find = find?.let { f -> book.finds.firstOrNull { it.id == f.findId }?.text },
            dailiesLeft = if (due.isEmpty()) null else due.count { !it.done },
            fullLantern = strikes.any { it.eventKey == FULL_LANTERN + today },
        )
    }

    /** Which virtue a credit feeds: its own, or the class virtue. */
    private fun fedVirtue(c: EmberCreditEntity, state: SagaStateEntity): Virtue? =
        Virtue.of(c.virtue) ?: Virtue.of(book.classInfo(state.classId)?.virtue)

    /** Every declared word at its default, overlaid with what the user wrote. */
    private fun words(state: SagaStateEntity?): Map<String, String> {
        val words = LinkedHashMap<String, String>()
        book.scenes.forEach { s -> s.inputs.forEach { words.putIfAbsent(it.key, it.default) } }
        if (state != null) words.putAll(decodeMap(state.wordsJson))
        return words
    }

    private fun buildView(all: Tables, tasks: List<TaskEntity>): SagaView {
        // Before the first collectEmbers there is no state: show the start, with no embers.
        val state = all.state ?: SagaStateEntity(startDay = 0)
        val words = words(all.state)
        val hero = hero(state, all)
        fun fillText(text: String) = SagaContent.fill(text, words)
        fun fillOutcome(o: Outcome) = o.copy(text = fillText(o.text))
        fun fillChoice(c: Choice) = c.copy(
            text = fillText(c.text),
            lockedHint = c.lockedHint?.let(::fillText),
            result = c.result?.let(::fillOutcome),
            triumph = c.triumph?.let(::fillOutcome),
            cost = c.cost?.let(::fillOutcome),
            setback = c.setback?.let(::fillOutcome),
        )

        val open = openScene(state)?.let { raw ->
            val scene = raw.copy(title = fillText(raw.title), text = fillText(raw.text), choices = raw.choices.map(::fillChoice))
            val result = all.choices.firstOrNull { it.seq == state.openResultId }?.let { r ->
                val choice = scene.choices.firstOrNull { it.id == r.choiceId } ?: return@let null
                val tier = Tier.of(r.tier)
                val outcome = outcomeOf(choice, tier) ?: return@let null
                SceneResult(r.choiceId, choice.text, outcome, tier, r.die1, r.die2, r.bonus, r.target, r.skillUsed, r.allyTitle)
            }
            OpenScene(
                scene = scene,
                choices = scene.choices.map { c ->
                    val roll = c.roll
                    val bonus = if (roll == null) 0 else virtueValue(hero, roll.virtue)
                    ChoiceView(
                        choice = c,
                        locked = !SagaEngine.meets(c.requires, hero),
                        bonus = bonus,
                        odds = roll?.let { SagaEngine.odds(it.target, bonus) },
                        oddsWithSkill = roll?.let { SagaEngine.odds(it.target, bonus + SagaEngine.SKILL_BONUS) },
                    )
                },
                result = result,
                skillReady = result == null && skillReady(state),
                ally = if (result != null) null else allyOf(state, all.shades, all.strikes, tasks),
                stageTitle = if (state.openKind == KIND_ROAD) book.stageOf(raw.id)?.title else null,
            )
        }

        val chronicle = all.choices.mapNotNull { r ->
            val scene = book.scene(r.sceneId) ?: return@mapNotNull null
            val choice = scene.choices.firstOrNull { it.id == r.choiceId } ?: return@mapNotNull null
            val tier = Tier.of(r.tier)
            val outcome = outcomeOf(choice, tier) ?: return@mapNotNull null
            ChronicleEntry(scene.id, fillText(scene.title), fillText(choice.text), fillText(outcome.text), tier)
        }

        val titles = tasks.associate { it.id to it.title }
        val fed = all.credits.groupBy { fedVirtue(it, state) }
        val shownShade = book.road.getOrNull(state.walked)?.let(book::stageOf)?.let { stage ->
            val row = all.shades.firstOrNull { it.stage == stage.number }
            val info = book.shade(stage.number)
            if (row == null || info == null) null else shadeView(info, row, all, tasks, words)
        }

        return SagaView(
            ready = true,
            embers = balance(all.state, all.credits),
            classId = state.classId,
            virtues = hero.virtues,
            memories = all.memories.map { it.memoryId },
            items = all.items.map { it.itemId },
            words = words,
            scene = open,
            next = nextStep(state, all),
            chronicle = chronicle,
            tagLinks = decodeMap(state.tagLinksJson),
            walked = state.walked.coerceAtMost(book.road.size),
            roadLength = book.road.size,
            shade = shownShade,
            today = todayView(all, tasks),
            tasks = tasks.filter { it.type in VOW_TYPES }.map { TaskRef(it.id, it.title, it.type, it.canStrike()) },
            taskLinks = decodeMap(state.taskLinksJson),
            virtueProgress = Virtue.entries.associateWith { fed[it].orEmpty().size % SagaEngine.CREDITS_PER_VIRTUE_POINT },
            fedBy = Virtue.entries.associateWith { v ->
                fed[v].orEmpty().groupingBy { it.taskId }.eachCount().entries.sortedByDescending { it.value }
                    .mapNotNull { titles[it.key] }.take(FED_BY_SHOWN)
            },
            fallen = all.shades.filter { it.fellBy != null }.mapNotNull { row ->
                book.shade(row.stage)?.let { FallenShade(fillText(it.name), shadeText(it, row, words)) }
            },
            finds = all.finds.asReversed().map { it.findId }.distinct().mapNotNull { id -> book.finds.firstOrNull { it.id == id }?.text },
        )
    }

    private fun StrikeEntity.toStrike() = Strike(
        eventKey, localDay, taskId, title, strikes, at, todo, notes.split(',').mapNotNullTo(LinkedHashSet()) { StrikeNote.of(it) },
    )

    private fun Strike.toEntity(stage: Int) =
        StrikeEntity(eventKey, localDay, taskId, title, strikes, at, todo, notes.joinToString(",") { it.id }, stage)

    private fun EmberCreditEntity.toCredit() = Credit(localDay, taskId, eventKey, embers, virtue)

    @Serializable
    private data class SaveFile(
        val format: String,
        val version: Int,
        val state: SagaStateEntity,
        val credits: List<EmberCreditEntity>,
        val choices: List<SagaChoiceEntity>,
        val memories: List<SagaMemoryEntity>,
        val items: List<SagaItemEntity>,
        // Since version 2.
        val strikes: List<StrikeEntity> = emptyList(),
        val shades: List<ShadeEntity> = emptyList(),
        val finds: List<FindEntity> = emptyList(),
    )

    private companion object {
        const val SAVE_FORMAT = "lantern-road-save"
        const val SAVE_VERSION = 2
        const val FULL_LANTERN = "full:"
        const val FED_BY_SHOWN = 3
        const val MAX_STRIKE = 20
        const val MAX_HEALTH = 1_000
        val VOW_TYPES = setOf("habit", "daily")
        const val KIND_PROLOGUE = "prologue"
        const val KIND_COMEBACK = "comeback"
        const val KIND_WELCOME = "welcomeBack"
        const val KIND_ROAD = "road"
        val KINDS = setOf(KIND_PROLOGUE, KIND_COMEBACK, KIND_WELCOME, KIND_ROAD)

        val saveJson = Json { encodeDefaults = true }
        private val stringMap = MapSerializer(String.serializer(), String.serializer())

        fun encodeMap(map: Map<String, String>): String = Json.encodeToString(stringMap, map)

        fun decodeMap(text: String): Map<String, String> = Json.decodeFromString(stringMap, text)
    }
}
