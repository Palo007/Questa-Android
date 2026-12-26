package com.example.saga

import android.content.Context
import com.example.data.RpgEngine
import com.example.data.RpgRepository
import com.example.data.local.entities.EventLogEntity
import com.example.data.local.entities.TaskEntity
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternLocal
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.CountContext
import com.example.saga.shared.CountResult
import com.example.saga.shared.LANTERN_CONTENT
import com.example.saga.shared.LanternChoice
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternGear
import com.example.saga.shared.LanternLegacy
import com.example.saga.shared.LanternLink
import com.example.saga.shared.LanternOpen
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.LanternShade
import com.example.saga.shared.LanternStage
import com.example.saga.shared.LanternStory
import com.example.saga.shared.MergeMode
import com.example.saga.shared.merge as mergeGames
import com.example.saga.shared.balance
import com.example.saga.shared.canon
import com.example.saga.shared.canonStory
import com.example.saga.shared.strictJson
import com.example.saga.shared.count
import com.example.saga.shared.embersOf
import com.example.saga.shared.lanternZone
import com.example.saga.shared.newGame
import com.example.saga.shared.parseLantern
import com.example.saga.shared.rebirth as rebirthOf
import com.example.saga.shared.replaceWith
import com.example.saga.shared.sorted
import com.example.saga.shared.startOfDay
import com.example.saga.shared.virtueCounts
import com.example.saga.shared.virtueFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.example.saga.data.StrikeNote as TodayNote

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

/** One repository for the screens and the sync, made on first use. */
class SharedSaga(private val make: suspend () -> SagaRepository) {
    private val lock = Mutex()
    private var made: SagaRepository? = null

    suspend fun get(): SagaRepository = lock.withLock {
        made ?: withContext(Dispatchers.IO) { make() }.also { made = it }
    }
}

/**
 * The game's state: embers counted from the app's event log, the open scene, choices and the save
 * file. From the app's own database it only reads, except for the class of the character and the
 * gold paid for gear.
 */
class SagaRepository(
    private val db: LanternDatabase,
    private val core: RpgRepository,
    val book: SagaBook,
    private val zone: () -> java.time.ZoneId = { com.example.data.boot.BootGate.zoneProvider() },
    private val newSeed: () -> Long = { java.security.SecureRandom().nextLong() },
    /** This device's id in the event log and the game. */
    private val deviceIdNow: suspend () -> String = { "" },
    /** Whether the game is synced; then only this device's events are counted here. */
    private val connected: () -> Boolean = { false },
) {
    private val store = LanternStore(db)

    /** Read again before each use that writes: a copy restored on a new phone gets a new id during the start. */
    @Volatile private var deviceId = ""

    /** Every write goes through this, so a double tap cannot pay or play twice. */
    private val mutex = SagaWrites.lock

    /** Counted up to read the view again when only the day has changed. */
    private val refresh = MutableStateFlow(0)

    private val gold: Flow<Double> = core.character.map { it?.gold ?: 0.0 }.distinctUntilChanged()

    /** Re-emits after every change of the game, the tags, the tasks or the gold. */
    val view: Flow<SagaView> = combine(store.watch(), core.allTags, core.allTasks, refresh, gold) { stored, _, tasks, _, gold ->
        Triple(stored, tasks, gold)
    }
        .map { (stored, tasks, gold) -> buildView(stored, tasks, gold) }
        .flowOn(Dispatchers.Default)

    /** Only embers, road and Shade of [view]; the task screen always has it on, so the story is not shown. */
    val strip: Flow<SagaView> = store.watch()
        .map { buildView(it.withoutStory(), emptyList(), gold = 0.0) }
        .flowOn(Dispatchers.Default)

    /** The balance, for the header badge. */
    val emberCount: Flow<Int> = store.watch()
        .map { stored -> stored.game?.let { balance(it).toInt() } ?: 0 }
        .distinctUntilChanged()

    private fun Stored.withoutStory(): Stored {
        val game = game ?: return this
        val story = game.story.copy(open = null, choices = emptyList(), memories = emptyList(), items = emptyList())
        return copy(game = game.copy(story = story, finds = emptyList(), gear = emptyList(), hero = emptyList()))
    }

    // ------------------------------------------------------------ embers and strikes

    private fun newId() = java.util.UUID.randomUUID().toString()

    /** The stored game, made and written on the first use. Null when it can't be read. */
    private suspend fun load(): Stored? {
        deviceId = deviceIdNow()
        val stored = store.read()
        if (stored.broken) return null
        if (stored.game != null) return stored
        // Dropbox holds the game of a newer app: none is begun before the update.
        if (stored.local.newer) return null
        val made = stored.copy(game = newGame(core.physicalNow(), zone().id, deviceId, newId()))
        store.write(stored, made)
        return made
    }

    /** The game as far as it can be played: not while a newer app's game waits for the update. */
    private suspend fun playable(): Stored? = load()?.takeUnless { it.local.newer }

    /** Creates the game on the first run, then counts the log into it. Idempotent. */
    suspend fun collectEmbers(): Collected = mutex.withLock {
        val old = playable() ?: return@withLock Collected()
        // Connected: what other devices did is counted in the sync step, after the merge.
        val (new, result) = counted(old, ownOnly = connected(), fitShade = old.local.known == null)
        store.write(old, new)
        // A class that could not be written at the load. Connected, the sync step does it.
        if (!connected()) tryClass(new.game!!.story)
        collected(old.game!!, result)
    }

    /** The count of the sync step: events of all devices. The caller holds the lock and writes the result. */
    internal suspend fun countAll(stored: Stored, fitShade: Boolean): Stored = counted(stored, ownOnly = false, fitShade).first

    private suspend fun counted(old: Stored, ownOnly: Boolean, fitShade: Boolean): Pair<Stored, CountResult> {
        val game = reborn(old.game!!)
        if (ownOnly) deviceId = deviceIdNow()
        val pause = core.readSyncPrefs()
        val pausedNow = pause?.paused == true
        val local = trackPause(old.local, pausedNow, pause?.pausedAt, game)
        val from = startOfDay(game.startDay, lanternZone(game.zone, zone()))
        val tasks = core.getAllTasksSync()
        val tallies = tallies(tasks)
        val events = core.getCountableLogsSync(from, Long.MAX_VALUE)
            .filter { !ownOnly || it.dev.isNullOrEmpty() || it.dev == deviceId }
            .map { it.toEvent(tallies) }
        val pausedDays = pause?.pausedDays.orEmpty().toSet() + pausedSpan(local, game)
        val result = count(game, context(game, fitShade, tasks, events, pausedDays, pausedNow, fullLantern(events, tasks)))
        val notes = strikeNotes(old.notes, game, result.game, events)
        return old.copy(game = result.game, local = local, notes = notes) to result
    }

    /** With the class of the character's last rebirth: that may have been on another device. */
    private suspend fun reborn(game: LanternGame): LanternGame =
        RpgEngine.rebornAs(core.getCharacterSync())?.let { (at, cls) -> rebirthOf(game, cls, at) } ?: game

    private fun collected(before: LanternGame, result: CountResult): Collected {
        val report = result.report
        val nothing = report.embers == 0 && report.strikes == 0L && !report.fell && !report.find && !report.fullLantern
        if (nothing && report.newestAt == 0L) return Collected()
        val shade = shadeOf(result.game)
        val fellBefore = before.story.shades.any { it.stage == shade?.stage && it.fellBy != null }
        // With no Shade left to come, strikes after the last fall help nothing and are not announced.
        val forNext = fellBefore && shade != null && moreShades(shade)
        return Collected(
            embers = report.embers,
            strikes = if (shade == null || (fellBefore && !forNext)) 0 else report.strikes.toInt(),
            shadeName = shade?.let { book.shade(it.stage.toInt()) }?.let { SagaContent.fill(it.name, words(result.game.story)) },
            damage = shade?.let { damage(it, result.game) } ?: 0,
            health = shade?.health?.toInt() ?: 0,
            fell = report.fell,
            forNext = forNext,
            fullLantern = report.fullLantern,
            find = report.find,
            newestAt = report.newestAt,
        )
    }

    /** The game with the Shade of its stage in place, as before a step of the story. */
    private suspend fun settled(stored: Stored): LanternGame {
        val game = stored.game!!
        val tasks = core.getAllTasksSync()
        return count(game, context(game, stored.local.known == null, tasks, emptyList(), emptySet(), false, null)).game
    }

    private suspend fun context(
        game: LanternGame,
        fitShade: Boolean,
        tasks: List<TaskEntity>,
        events: List<EmberEvent>,
        pausedDays: Set<Int>,
        pausedNow: Boolean,
        fullLantern: Long?,
    ): CountContext {
        // A task may still hold a tag NAME instead of its id (see RpgRepository.bulkUpdateTags).
        val idByName = core.getAllTagsSync().associate { it.name to it.id }
        val tags = core.allTasks.first().associate { task -> task.id to task.tags.map { idByName[it] ?: it } }
        return CountContext(
            events = events,
            history = history(game, tallies(tasks)),
            now = core.physicalNow(),
            zone = zone(),
            pausedDays = pausedDays,
            pausedNow = pausedNow,
            virtueOf = { virtueFor(game, it, tags[it].orEmpty()) },
            stages = book.stages.map { LanternStage(it.number.toLong(), it.scenes, book.shade(it.number) != null) },
            finds = book.finds.map { it.id },
            random = newSeed,
            fullLantern = fullLantern,
            fitShade = fitShade,
        )
    }

    /** Events of the days before today. */
    private suspend fun history(game: LanternGame, tallies: Set<String>): List<EmberEvent> {
        val z = lanternZone(game.zone, zone())
        val today = SagaEngine.date(today(game))
        fun millis(d: java.time.LocalDate) = d.atStartOfDay(z).toInstant().toEpochMilli()
        val first = today.minusDays(SagaEngine.PACE_DAYS.toLong())
        return core.getCountableLogsSync(millis(first), millis(today) - 1).map { it.toEvent(tallies) }
    }

    /** Ids of tally-only habits. Their bulk reps carry no mark of their own in the log. */
    private fun tallies(tasks: List<TaskEntity>): Set<String> = tasks.filter { it.isTally() }.mapTo(HashSet()) { it.id }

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
        late = kind == "complete" && payloadJson?.contains("\"late\":true") == true,
    )

    /** Whether a later stage has a Shade, which left over strikes can help against. */
    private fun moreShades(shade: LanternShade) = book.stages.any { it.number > shade.stage && book.shade(it.number) != null }

    /** Time of the last tick once every daily due today is done today, or null. */
    private fun fullLantern(events: List<EmberEvent>, tasks: List<TaskEntity>): Long? {
        val z = zone()
        val today = SagaEngine.dayOf(core.physicalNow(), z)
        // "done" alone may still be yesterday's tick, before the new day has started in the app.
        val ticked = events.filter { it.kind == "complete" && !it.late && SagaEngine.dayOf(it.timestamp, z) == today }
            .groupBy { it.taskId }.mapValues { (_, list) -> list.maxOf { it.timestamp } }
        val due = dueToday(tasks, z)
        if (due.isEmpty() || due.any { !it.done || it.id !in ticked }) return null
        return due.maxOf { ticked.getValue(it.id) }
    }

    private fun dueToday(tasks: List<TaskEntity>, z: java.time.ZoneId): List<TaskEntity> {
        val dow = java.time.Instant.ofEpochMilli(core.physicalNow()).atZone(z).dayOfWeek.value % 7
        return tasks.filter { it.type == "daily" && RpgEngine.isDailyDueOn(it, dow) }
    }

    // ------------------------------------------------------------ strike notes

    /** The older notes of today, plus what struck now. */
    private fun strikeNotes(notes: List<TodayNote>, before: LanternGame, after: LanternGame, events: List<EmberEvent>): List<TodayNote> {
        val today = today(after)
        val out = LinkedHashMap<Pair<Int, String>, TodayNote>()
        notes.filter { it.day >= today }.forEach { out[it.day to it.task] = it }
        for (row in after.strikes.filter { it.day == today }) {
            val old = before.strikes.firstOrNull { it.day == row.day && it.task == row.task && it.stage == row.stage }
            if (old?.strikes == row.strikes) continue
            val fresh = TodayNote(today, row.task, if (row.task.isEmpty()) FULL_LANTERN_TITLE else NO_TITLE, emptyList())
            val note = out[today to row.task] ?: fresh
            out[today to row.task] = if (row.task.isEmpty()) note else noted(note, row, before, after, events)
        }
        return out.values.toList()
    }

    /** [note] with the title and bonuses of the events that struck in [row] now. */
    private fun noted(note: TodayNote, row: LanternRow, before: LanternGame, after: LanternGame, events: List<EmberEvent>): TodayNote {
        val from = before.strikes.filter { it.day == row.day && it.task == row.task }.maxOfOrNull { it.taps }?.toInt() ?: 0
        val vow = after.story.shades.firstOrNull { it.stage == row.stage }?.vow?.first
        var title = note.title
        val names = LinkedHashSet(note.names)
        struckBy(events, after, row.day, row.task).drop(from).take((row.taps.toInt() - from).coerceAtLeast(0))
            .forEachIndexed { i, e ->
                e.title?.takeIf { it.isNotBlank() }?.let { title = it }
                names += bonusNames(e, from + i, vow)
            }
        return note.copy(title = title, names = names.toList())
    }

    /** The events that strike for a task on a day, chosen as the shared count does. */
    private fun struckBy(events: List<EmberEvent>, game: LanternGame, day: Int, task: String): List<EmberEvent> {
        val z = lanternZone(game.zone, zone())
        fun strikeDay(e: EmberEvent): Int {
            val date = SagaEngine.date(SagaEngine.dayOf(e.timestamp, z))
            return SagaEngine.dayStamp(if (e.late) date.minusDays(1) else date)
        }
        return events
            .filter {
                it.taskId == task && !it.logOnly && it.timestamp >= game.strikeFrom &&
                    (it.kind == "complete" || ((it.kind == "habitTap" || it.kind == "habitReps") && (it.direction ?: 0) > 0)) &&
                    strikeDay(it) == day
            }
            .sortedWith(compareBy<EmberEvent> { it.timestamp }.thenBy { it.kind }.thenBy { it.key })
            .distinctBy { listOf(it.timestamp, it.kind, Integer.signum(it.direction ?: 0)) }
    }

    private fun bonusNames(e: EmberEvent, index: Int, vow: String?): List<String> = listOfNotNull(
        StrikeNote.STREAK.takeIf { e.kind == "complete" && e.taskType != "todo" && (e.streak ?: 0) >= SagaEngine.STREAK_DAYS },
        StrikeNote.NEGLECTED.takeIf { index == 0 && (e.value ?: 0.0) < 0 },
        StrikeNote.VOW.takeIf { e.taskId == vow },
    ).map { it.id }

    /** Reads the view again, for a new day. */
    fun lookAgain() = refresh.update { it + 1 }

    /**
     * Remembers the last pause from its first to its last day. The app itself lists a paused day
     * only when it was opened on it, so a pause spent away would look like missed days.
     */
    private fun trackPause(local: LanternLocal, paused: Boolean, changedAt: Long?, game: LanternGame): LanternLocal {
        val now = core.physicalNow()
        val day = SagaEngine.dayOf((changedAt ?: now).coerceIn(0L, now), lanternZone(game.zone, zone()))
        val running = local.pausedFrom != 0 && local.pausedTo == 0
        return when {
            paused && !running -> local.copy(pausedFrom = day, pausedTo = 0)
            !paused && running -> local.copy(pausedTo = maxOf(day, local.pausedFrom))
            else -> local
        }
    }

    private fun pausedSpan(local: LanternLocal, game: LanternGame): Set<Int> {
        if (local.pausedFrom == 0) return emptySet()
        val end = SagaEngine.date(if (local.pausedTo != 0) local.pausedTo else today(game))
        return generateSequence(SagaEngine.date(local.pausedFrom)) { it.plusDays(1) }
            .takeWhile { !it.isAfter(end) }
            .mapTo(HashSet()) { SagaEngine.dayStamp(it) }
    }

    suspend fun noteDeathFlag(needsDeathAcknowledge: Boolean) = mutex.withLock {
        val old = playable() ?: return@withLock
        if (needsDeathAcknowledge == old.local.deathNoted) return@withLock
        var game = old.game!!
        if (needsDeathAcknowledge && game.story.classId != null) {
            val now = core.physicalNow()
            // Past the last fall and the last played one, so that a slow clock does not swallow it.
            val fall = maxOf(now, game.comeback.first + 1, game.comeback.second + 1)
            game = game.copy(comeback = fall to game.comeback.second, saved = now)
        }
        store.write(old, old.copy(game = game, local = old.local.copy(deathNoted = needsDeathAcknowledge)))
    }

    // ------------------------------------------------------------ play

    /** A step of the story by the user; it wins over an idle device's story. */
    private fun acted(game: LanternGame, story: LanternStory = game.story): LanternGame {
        val now = core.physicalNow()
        return game.copy(story = story.copy(at = maxOf(now, game.story.at + 1), dev = deviceId), saved = now)
    }

    private fun LanternLocal.played() = copy(playSeq = playSeq + 1)

    /** Opens what `view.next` says. A road scene costs 1 ember. */
    suspend fun openNext() = mutex.withLock {
        val old = playable() ?: return@withLock
        if (openScene(old.game!!.story) != null) return@withLock
        val new = old.copy(game = settled(old))
        store.write(old, opened(new) ?: new)
    }

    private fun opened(stored: Stored): Stored? {
        val game = stored.game!!
        val next = nextStep(game)
        val (sceneId, kind) = when (next) {
            is NextStep.Prologue -> next.sceneId to KIND_PROLOGUE
            is NextStep.Extra -> next.sceneId to if (comebackWaits(game)) KIND_COMEBACK else KIND_WELCOME
            is NextStep.Road -> next.sceneId to KIND_ROAD
            is NextStep.ChooseClass, NextStep.RoadGoesOn -> return null
        }
        if (next is NextStep.Road && next.guarded) return null
        val cost = if (kind == KIND_ROAD) 1 else 0
        if (balance(game) < cost) return null
        val seed = newSeed().toString()
        val story = game.story.copy(spent = game.story.spent + cost, open = LanternOpen(sceneId, kind, seed, false))
        var local = stored.local.played()
        if (kind == KIND_COMEBACK) local = local.copy(comebackOpen = seed to game.comeback.first)
        return stored.copy(game = acted(game, story).copy(content = maxOf(game.content, LANTERN_CONTENT)), local = local)
    }

    /** [shownAlly] = the ally in the odds the user saw. If another one stands there now, nothing is rolled. */
    suspend fun choose(
        choiceId: String,
        useSkill: Boolean,
        inputs: Map<String, String>,
        useAlly: Boolean = false,
        shownAlly: String? = null,
    ) = mutex.withLock {
        val old = store.read()
        if (old.local.newer) return@withLock
        val game = old.game ?: return@withLock
        val story = game.story
        val open = story.open ?: return@withLock
        val scene = openScene(story) ?: return@withLock
        if (open.answered) return@withLock
        val choice = scene.choices.firstOrNull { it.id == choiceId } ?: return@withLock
        val hero = hero(game)
        if (!SagaEngine.meets(choice.requires, hero)) return@withLock

        var record = LanternChoice(scene = scene.id, choice = choice.id, at = core.physicalNow())
        var outcome = choice.result
        var skillStage = 0
        var allyStage = 0
        val roll = choice.roll
        if (roll != null) {
            val stage = book.stageOf(scene.id)
            if (useSkill && stage != null && skillReady(story)) skillStage = stage.number
            val (d1, d2) = SagaEngine.dice(open.seed.toLong())
            val ally = if (useAlly && stage != null) allyOf(game, core.getAllTasksSync()) else null
            if (useAlly && shownAlly != null && ally != shownAlly) {
                lookAgain()
                return@withLock
            }
            if (ally != null && stage != null) allyStage = stage.number
            val bonus = virtueValue(hero, roll.virtue) + LanternGear.bonus(game, book, roll.virtue) +
                (if (skillStage != 0) SagaEngine.SKILL_BONUS else 0) + if (ally != null) SagaEngine.ALLY_BONUS else 0
            val tier = SagaEngine.tier(d1 + d2 + bonus, roll.target)
            outcome = outcomeOf(choice, tier)
            record = record.copy(
                tier = tier.id, dice = d1.toLong() to d2.toLong(), bonus = bonus.toLong(), target = roll.target.toLong(),
                skill = skillStage != 0, ally = ally,
            )
        }

        val words = LinkedHashMap(story.words.toMap())
        for (input in scene.inputs) {
            val typed = inputs[input.key] ?: continue
            var word = typed.trim().take(input.maxLength.coerceAtLeast(0))
            if (word.isNotEmpty() && word.last().isHighSurrogate()) word = word.dropLast(1)
            words[input.key] = word.trim().ifEmpty { input.default }
        }

        val after = story.copy(
            choices = story.choices + record,
            memories = (story.memories + outcome?.memories.orEmpty()).distinct(),
            items = (story.items + outcome?.items.orEmpty()).distinct(),
            open = open.copy(answered = true),
            words = words.toList(),
            skillUsedStage = if (skillStage != 0) skillStage.toLong() else story.skillUsedStage,
            allyUsedStage = if (allyStage != 0) allyStage.toLong() else story.allyUsedStage,
        )
        store.write(old, old.copy(game = acted(game, after).sorted(), local = old.local.played()))
    }

    /** "Continue" after a result. */
    suspend fun finishScene() = mutex.withLock {
        val old = store.read()
        if (old.local.newer) return@withLock
        val game = old.game ?: return@withLock
        val story = game.story
        val open = story.open?.takeIf { it.answered } ?: return@withLock
        val closed = story.copy(open = null)
        var comeback = game.comeback
        var local = old.local.played()
        val after = when (open.kind) {
            KIND_PROLOGUE -> closed.copy(prologueWalked = story.prologueWalked + 1)
            KIND_COMEBACK -> {
                val noted = local.comebackOpen?.takeIf { it.first == open.seed }?.second ?: comeback.first
                comeback = comeback.first to maxOf(comeback.second, noted)
                local = local.copy(comebackOpen = null)
                closed
            }
            KIND_WELCOME -> closed.copy(welcome = false)
            else -> closed.copy(walked = story.walked + 1)
        }
        val done = old.copy(game = acted(game, after).copy(comeback = comeback), local = local)
        store.write(old, done.copy(game = settled(done)))
    }

    suspend fun chooseClass(classId: String) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        val story = game.story
        if (story.classId != null || story.prologueWalked < book.prologue.size) return@withLock
        if (openScene(story) != null || book.classInfo(classId) == null) return@withLock
        // Character first: if this is cut short, the choice is simply asked again.
        core.editCharacter { it.copy(cls = classId) }
        store.write(old, old.copy(game = reborn(acted(game, story.copy(classId = classId))), local = old.local.played()))
    }

    /**
     * The Orb of Rebirth: the character starts again at level 1 as [classId], and the story, if it has a class
     * already, goes on with the new one. Works while the game is switched off too. Returns what to tell the user.
     */
    suspend fun rebirth(classId: String): String = mutex.withLock {
        deviceId = deviceIdNow()
        val (done, said) = core.rebirth(classId)
        // When this fails, the next count does it.
        if (done) logged("the class of the rebirth") {
            val old = store.read()
            val game = old.game?.takeUnless { old.broken || old.local.newer }
            val next = game?.let { reborn(it) }
            if (next != null && next !== game) store.write(old, old.copy(game = acted(next), local = old.local.played()))
        }
        said
    }

    suspend fun linkTag(tagId: String, virtueId: String?) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        if (nothingToUnlink(game.links, tagId, virtueId)) return@withLock
        val links = linked(game.links, tagId, virtueId)
        store.write(old, old.copy(game = game.copy(links = links, saved = core.physicalNow()).sorted()))
    }

    /** A task's own link wins over its tags. */
    suspend fun linkTask(taskId: String, virtueId: String?) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        if (nothingToUnlink(game.taskLinks, taskId, virtueId)) return@withLock
        val links = linked(game.taskLinks, taskId, virtueId)
        store.write(old, old.copy(game = game.copy(taskLinks = links, saved = core.physicalNow()).sorted()))
    }

    private fun nothingToUnlink(links: List<LanternLink>, key: String, virtueId: String?) =
        Virtue.of(virtueId) == null && links.none { it.key == key }

    /** Unlinked is kept as "" with its time, so it wins over an older link elsewhere. */
    private fun linked(links: List<LanternLink>, key: String, virtueId: String?): List<LanternLink> {
        val had = links.firstOrNull { it.key == key }
        val at = maxOf(core.physicalNow(), (had?.at ?: -1L) + 1)
        return links.filter { it.key != key } + LanternLink(key, Virtue.of(virtueId)?.id.orEmpty(), at)
    }

    // ------------------------------------------------------------ hero and gear

    /** Takes one of the items the Shade of [stage] left. Free. Nothing when another pick waits by now, as after a double tap. */
    suspend fun pickGear(stage: Long, itemId: String) = changeGear { game, now ->
        if (LanternGear.waiting(game, book)?.stage == stage) LanternGear.pick(game, book, itemId, now) else null
    }

    /** [itemId] null = take off what is worn there. */
    suspend fun wearGear(slot: String, itemId: String?) =
        changeGear { game, now -> LanternGear.wear(game, book, slot, itemId.orEmpty(), now) }

    /** [key] and [value] as in [LanternGear.LOOKS]. */
    suspend fun look(key: String, value: Int) =
        changeGear { game, now -> LanternGear.look(game, key, value.toString(), now) }

    /** Returns what to tell the user; null when there was nothing to buy, as after a double tap. */
    suspend fun buyGear(itemId: String): String? =
        payForGear(itemId, LanternGear.PRICE, "Gear for the Lantern Road", "Bought") { game, now ->
            LanternGear.buy(game, book, itemId, now)
        }

    /** The item helps [virtueId] from now on. Returns as [buyGear]. */
    suspend fun attuneGear(itemId: String, virtueId: String): String? {
        val effect = "Now for ${Virtue.of(virtueId)?.label ?: return null}"
        return payForGear(itemId, LanternGear.ATTUNE, effect, effect) { game, now ->
            LanternGear.attune(game, itemId, virtueId, now)
        }
    }

    /** From +1 to +2. Returns as [buyGear]. */
    suspend fun temperGear(itemId: String): String? =
        payForGear(itemId, LanternGear.TEMPER, "Tempered", "Tempered") { game, now ->
            LanternGear.temper(game, itemId, now)
        }

    /** Like a link, no step of the story. [change] gives null when it is not allowed. */
    private suspend fun changeGear(change: (LanternGame, Long) -> LanternGame?) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = change(old.game!!, core.physicalNow()) ?: return@withLock
        store.write(old, old.copy(game = game))
    }

    private suspend fun payForGear(
        itemId: String,
        cost: Int,
        effect: String,
        said: String,
        change: (LanternGame, Long) -> LanternGame?,
    ): String? = mutex.withLock {
        val old = playable() ?: return@withLock null
        val name = book.gearInfo(itemId)?.name ?: return@withLock null
        val game = change(old.game!!, core.physicalNow()) ?: return@withLock null
        // Gold and gear are in two databases: a cancel must not come between them.
        withContext(NonCancellable) {
            if (!core.spendGold(cost)) return@withContext "Not enough gold"
            try {
                store.write(old, old.copy(game = game))
            } catch (e: Exception) {
                runCatching { core.giveBackGold(cost) }.onFailure(e::addSuppressed)
                throw e
            }
            core.logPurchase(name, cost.toDouble(), effect)
            "$said: $name"
        }
    }

    /** One vow per stage, while its Shade stands. A new one only when the chosen task can no longer strike. */
    suspend fun vow(taskId: String) = mutex.withLock {
        val old = playable() ?: return@withLock
        val settled = old.copy(game = settled(old))
        store.write(old, vowed(settled, taskId, core.getAllTasksSync()))
    }

    private fun vowed(stored: Stored, taskId: String, tasks: List<TaskEntity>): Stored {
        val game = stored.game!!
        val shade = shadeOf(game) ?: return stored
        if (vowStands(shade, tasks) || shade.fellBy != null) return stored
        val task = tasks.firstOrNull { it.id == taskId && it.canStrike() } ?: return stored
        val shades = game.story.shades.map { if (it.stage == shade.stage) it.copy(vow = task.id to task.title) else it }
        return stored.copy(game = acted(game, game.story.copy(shades = shades)), local = stored.local.played())
    }

    private fun vowStands(shade: LanternShade, tasks: List<TaskEntity>): Boolean {
        val id = shade.vow?.first ?: return false
        return tasks.any { it.id == id && it.canStrike() }
    }

    // ------------------------------------------------------------ save file

    suspend fun exportSave(): String = mutex.withLock {
        saveText(checkNotNull(load()?.game) { "The stored game can't be read" })
    }

    /** What can still be read of a game that can't be: its safety copy. */
    internal suspend fun rawText(): String? = store.rawText()

    internal fun saveText(game: LanternGame) =
        "{\"format\":\"$SAVE_FORMAT\",\"version\":$SAVE_VERSION,\"game\":${canon(game)}}"

    /**
     * False = not a valid save file, nothing changed. With [merge] both games are united, else the
     * file's story replaces the present one. [keep] gets the present game as a save file before it
     * is replaced, [keepDamaged] the text of one that can't be read; when it throws, nothing changes
     * either.
     */
    suspend fun importSave(
        json: String,
        merge: Boolean = false,
        keepDamaged: (suspend (String) -> Unit)? = null,
        keep: suspend (String) -> Unit = {},
    ): Boolean = mutex.withLock {
        deviceId = deviceIdNow()
        val copy = readSave(json)?.takeIf { isValid(it) } ?: return@withLock false
        // Nothing is made first: without a game that can be read, the file's is taken as it is.
        val old = store.read()
        val own = old.game
        val united = own != null && merge
        if (old.broken) {
            (keepDamaged ?: keep)(checkNotNull(rawText()))
        } else if (own != null && !united) {
            keep(saveText(own))
        }
        val game = if (united) mergeGames(own!!, copy, MergeMode.IMPORT) else replaceWith(own, copy, core.physicalNow(), newId(), zone())
        // Only a replace must win over the game in Dropbox.
        val replaces = !merge && (connected() || old.local.known != null)
        val local = if (united) old.local else old.local.copy(comebackOpen = null, pending = if (replaces) newId() else old.local.pending)
        val new = old.copy(game = game, local = local)
        store.write(old, new, replaceBroken = old.broken)
        // A merge that kept the own story leaves what was typed for it.
        if (!united || canonStory(game.story) != canonStory(own!!.story)) SagaWrites.noteReplaced()
        // The class belongs to the character row, which is not part of the save file.
        tryClass(game.story)
        true
    }

    /**
     * The class of the game to the character. A new stamp only while connected: else this device's
     * old character would beat the newer one of the others at the next connect.
     */
    internal suspend fun giveClass(story: LanternStory) {
        story.classId?.let { core.changeClass(it, stamp = connected(), rebornAt = story.reborn?.first ?: 0L) }
    }

    /** For after the game is stored: a failure must not undo that, the next count tries again. */
    private suspend fun tryClass(story: LanternStory) = logged("the class") { giveClass(story) }

    private suspend fun logged(what: String, write: suspend () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LanternRoad", "writing $what failed", e)
        }
    }

    private fun readSave(text: String): LanternGame? {
        val file = strictJson(text) as? JsonObject ?: return null
        if ((file["format"] as? JsonPrimitive)?.content != SAVE_FORMAT) return null
        if ((file["version"] as? JsonPrimitive)?.content == SAVE_VERSION.toString()) {
            return file["game"]?.let { (parseLantern(it) as? LanternParse.Ok)?.game }
        }
        if (listOf("credits", "strikes").any { !uniqueKeys(file[it]) }) return null
        val rows = LanternLegacy.parse(text)?.takeIf { isValidRows(it) } ?: return null
        return runCatching { LanternLegacy.toGame(rows, zone().id, core.physicalNow(), deviceId, newId()) }.getOrNull()
    }

    /** The old files name the event of each row; no event counts twice. */
    private fun uniqueKeys(rows: JsonElement?): Boolean {
        val keys = (rows as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("eventKey") }
        return keys.size == keys.toSet().size
    }

    /** What the book must be able to show, or the game would be stuck. */
    private fun isValid(game: LanternGame): Boolean {
        val story = game.story
        if (story.classId != null && book.classInfo(story.classId) == null) return false
        val open = story.open ?: return true
        if (open.kind !in KINDS || open.seed.toLongOrNull() == null) return false
        if (!open.answered) return true
        val made = story.choices.lastOrNull()?.takeIf { it.scene == open.scene } ?: return false
        val scene = openScene(story) ?: return true
        val choice = scene.choices.firstOrNull { it.id == made.choice } ?: return false
        return outcomeOf(choice, Tier.of(made.tier)) != null
    }

    /** The checks of a save file of version 1 or 2. */
    private fun isValidRows(rows: LanternLegacy.Rows): Boolean {
        fun unique(keys: List<Any>) = keys.size == keys.toSet().size
        fun isDay(stamp: Int) = stamp > 0 && runCatching { SagaEngine.date(stamp) }.isSuccess
        val s = rows.state
        if (!isDay(s.startDay)) return false
        if (s.embersSpent < 0 || s.prologueWalked < 0 || s.walked < 0 || s.skillUsedStage < 0 || s.allyUsedStage < 0) return false
        if (s.strikeDay != 0 && !isDay(s.strikeDay)) return false
        if (s.openSceneId == null && (s.openKind != null || s.openResultId != null)) return false
        if (s.openResultId != null && rows.choices.none { it.seq == s.openResultId && it.sceneId == s.openSceneId }) return false
        if (rows.strikes.any { !isDay(it.localDay) || it.strikes !in 1..MAX_STRIKE || it.stage < 0 }) return false
        if (rows.shades.any { it.stage <= 0 || it.health !in 1..MAX_HEALTH || it.carried !in 0..it.health }) return false
        if (rows.finds.any { !isDay(it.localDay) }) return false
        if (!unique(rows.shades.map { it.stage }) || !unique(rows.finds.map { it.localDay })) return false
        if (rows.credits.any { !isDay(it.localDay) || it.taskId.isEmpty() || it.embers !in 0..SagaEngine.DAILY_CAP }) {
            return false
        }
        if (!unique(rows.credits.map { it.localDay to it.taskId })) return false
        if (rows.choices.any { it.seq <= 0 || (it.tier != null && Tier.of(it.tier) == null) }) return false
        return unique(rows.choices.map { it.seq }) &&
            unique(rows.memories.map { it.memoryId }) && unique(rows.items.map { it.itemId })
    }

    // ------------------------------------------------------------ reading

    private fun openScene(story: LanternStory): Scene? = story.open?.let { book.scene(it.scene) }

    private fun hero(game: LanternGame) = HeroFacts(
        cls = game.story.classId,
        virtues = SagaEngine.virtues(classVirtue(game.story), virtueCounts(game).mapKeys { it.key.ifEmpty { null } }),
        memories = game.story.memories.toCollection(LinkedHashSet()),
        items = game.story.items.toCollection(LinkedHashSet()),
    )

    private fun classVirtue(story: LanternStory) = Virtue.of(book.classInfo(story.classId)?.virtue)

    private fun virtueValue(hero: HeroFacts, virtueId: String): Int =
        Virtue.of(virtueId)?.let { hero.virtues[it] } ?: 0

    private fun outcomeOf(choice: Choice, tier: Tier?): Outcome? = when (tier) {
        null -> choice.result
        Tier.TRIUMPH -> choice.triumph
        Tier.COST -> choice.cost
        Tier.SETBACK -> choice.setback
    }

    private fun skillReady(story: LanternStory): Boolean {
        val open = story.open ?: return false
        if (open.kind != KIND_ROAD || story.classId == null) return false
        val stage = book.stageOf(open.scene) ?: return false
        return story.skillUsedStage != stage.number.toLong()
    }

    /** The scene of the road the hero stands before. */
    private fun roadId(story: LanternStory): String? = book.road.getOrNull(story.walked.toRoadIndex())

    private fun Long.toRoadIndex(): Int = coerceIn(0L, book.road.size.toLong()).toInt()

    private fun shadeOf(game: LanternGame): LanternShade? {
        val stage = roadId(game.story)?.let(book::stageOf) ?: return null
        return game.story.shades.firstOrNull { it.stage == stage.number.toLong() }
    }

    private fun comebackWaits(game: LanternGame) = game.comeback.first > game.comeback.second

    private fun nextStep(game: LanternGame): NextStep {
        val story = game.story
        book.prologue.getOrNull(story.prologueWalked.coerceIn(0L, book.prologue.size.toLong()).toInt())
            ?.let { return NextStep.Prologue(it) }
        if (story.classId == null) {
            val leans = story.choices.filter { it.scene in book.prologue }.mapNotNull { c ->
                book.scene(c.scene)?.choices?.firstOrNull { it.id == c.choice }?.leans
            }
            return NextStep.ChooseClass(SagaEngine.suggestClass(leans))
        }
        if (comebackWaits(game) && book.scene(book.comeback) != null) return NextStep.Extra(book.comeback)
        if (story.welcome && book.scene(book.welcomeBack) != null) return NextStep.Extra(book.welcomeBack)
        val roadId = roadId(story) ?: return NextStep.RoadGoesOn
        val scene = SagaEngine.resolve(book, roadId, hero(game)) ?: return NextStep.RoadGoesOn
        val stage = book.stageOf(roadId) ?: return NextStep.RoadGoesOn
        val guarded = roadId == stage.scenes.last() &&
            story.shades.any { it.stage == stage.number.toLong() && it.fellBy == null }
        return NextStep.Road(scene.id, stage, stage.scenes.indexOf(roadId) + 1, guarded)
    }

    private fun damage(shade: LanternShade, game: LanternGame): Int =
        (shade.carried + game.strikes.filter { it.stage == shade.stage }.sumOf { it.strikes })
            .coerceAtMost(shade.health).toInt()

    /** Who can stand with the hero on a roll now: the vowed task if done today, or the longest streak. */
    private fun allyOf(game: LanternGame, tasks: List<TaskEntity>): String? {
        val open = game.story.open ?: return null
        if (open.kind != KIND_ROAD) return null
        val stage = book.stageOf(open.scene) ?: return null
        if (game.story.allyUsedStage == stage.number.toLong()) return null
        val vow = game.story.shades.firstOrNull { it.stage == stage.number.toLong() }?.vow
        val today = today(game)
        if (vow != null && game.strikes.any { it.day == today && it.task == vow.first }) return vow.second
        return tasks.filter { it.type == "daily" && (it.streak ?: 0) >= SagaEngine.STREAK_DAYS }.maxByOrNull { it.streak ?: 0 }?.title
    }

    private fun shadeView(info: ShadeInfo, shade: LanternShade, game: LanternGame, tasks: List<TaskEntity>, words: Map<String, String>) = ShadeView(
        name = SagaContent.fill(info.name, words),
        picture = info.picture,
        pictureAlt = info.pictureAlt,
        text = shadeText(info, shade, words),
        health = shade.health.toInt(),
        damage = if (shade.fellBy != null) shade.health.toInt() else damage(shade, game),
        fallen = shade.fellBy != null,
        vow = shade.vow?.second.takeIf { vowStands(shade, tasks) },
        moreToCome = moreShades(shade),
    )

    // The task's title goes in last, so braces in it are left alone.
    private fun shadeText(info: ShadeInfo, shade: LanternShade, words: Map<String, String>): String {
        val fellBy = shade.fellBy ?: return SagaContent.fill(info.arrives, words)
        return SagaContent.fill(info.falls, words).replace("{task}", "“$fellBy”")
    }

    /** "Today" in the game's zone. */
    private fun today(game: LanternGame): Int = SagaEngine.dayOf(core.physicalNow(), lanternZone(game.zone, zone()))

    private fun todayView(game: LanternGame, notes: List<TodayNote>, tasks: List<TaskEntity>): TodayView {
        val today = today(game)
        val day = game.days.firstOrNull { it.day == today }
        val count = day?.tasks?.size ?: 0
        val rows = game.strikes.filter { it.day == today }
        val find = game.finds.firstOrNull { it.first == today }
        val due = dueToday(tasks, zone())
        return TodayView(
            strikes = rows.groupBy { it.task }.map { (task, list) -> strikeLine(today, task, list, notes, tasks) },
            toNextEmber = SagaEngine.tasksToNextEmber(count, day?.let { embersOf(it) } ?: 0),
            toFind = if (find != null || book.finds.isEmpty()) null else (SagaEngine.FIND_AT - count).coerceAtLeast(1),
            find = find?.let { f -> book.finds.firstOrNull { it.id == f.second }?.text },
            dailiesLeft = if (due.isEmpty()) null else due.count { !it.done },
            fullLantern = rows.any { it.task.isEmpty() },
        )
    }

    private fun strikeLine(day: Int, task: String, rows: List<LanternRow>, notes: List<TodayNote>, tasks: List<TaskEntity>): StrikeLine {
        val note = notes.firstOrNull { it.day == day && it.task == task }
        val title = note?.title
            ?: if (task.isEmpty()) FULL_LANTERN_TITLE else tasks.firstOrNull { it.id == task }?.title ?: NO_TITLE
        val names = note?.names.orEmpty().mapNotNullTo(LinkedHashSet()) { StrikeNote.of(it) }
        return StrikeLine(title, rows.sumOf { it.strikes }.toInt(), names)
    }

    /** Every declared word at its default, overlaid with what the user wrote. */
    private fun words(story: LanternStory?): Map<String, String> {
        val words = LinkedHashMap<String, String>()
        book.scenes.forEach { s -> s.inputs.forEach { words.putIfAbsent(it.key, it.default) } }
        if (story != null) words.putAll(story.words)
        return words
    }

    private fun linkMap(links: List<LanternLink>): Map<String, String> =
        links.filter { it.virtue.isNotEmpty() }.associate { it.key to it.virtue }

    private fun gearView(game: LanternGame, words: Map<String, String>, gold: Double): GearView {
        val worn = LanternGear.worn(game, book)
        val rows = game.gear.associateBy { it.item }
        return GearView(
            hero = HeroLook(game.story.classId, worn, LanternGear.looks(game)),
            bonus = Virtue.entries.associateWith { LanternGear.bonus(game, book, it.id) },
            waiting = LanternGear.waiting(game, book)?.let {
                val shade = book.shade(it.stage.toInt())?.name ?: NO_SHADE
                GearPick(it.stage, SagaContent.fill(shade, words), it.offer)
            },
            owned = LanternGear.SLOTS.associateWith { slot ->
                book.gear.filter { it.slot == slot }
                    .mapNotNull { info -> rows[info.id]?.let { OwnedGear(info, it, worn = worn[slot] == it) } }
            }.filterValues { it.isNotEmpty() },
            shop = LanternGear.shop(game, book),
            gold = gold,
        )
    }

    private fun buildView(stored: Stored, tasks: List<TaskEntity>, gold: Double): SagaView {
        if (stored.broken) return SagaView(ready = true, broken = true, newer = stored.ofNewerApp)
        // Before the first collectEmbers there is no game: show the start, with no embers.
        val game = stored.game ?: newGame(0, "UTC", deviceId, "")
        val story = game.story
        val words = words(story)
        val hero = hero(game)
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

        val open = openScene(story)?.let { raw ->
            val scene = raw.copy(title = fillText(raw.title), text = fillText(raw.text), choices = raw.choices.map(::fillChoice))
            val last = story.choices.lastOrNull()?.takeIf { story.open?.answered == true && it.scene == raw.id }
            val result = last?.let { r ->
                val choice = scene.choices.firstOrNull { it.id == r.choice } ?: return@let null
                val tier = Tier.of(r.tier)
                val outcome = outcomeOf(choice, tier) ?: return@let null
                SceneResult(
                    r.choice, choice.text, outcome, tier,
                    r.dice?.first?.toInt() ?: 0, r.dice?.second?.toInt() ?: 0, r.bonus.toInt(), r.target.toInt(), r.skill, r.ally,
                )
            }
            OpenScene(
                scene = scene,
                choices = scene.choices.map { c ->
                    val roll = c.roll
                    val gear = if (roll == null) 0 else LanternGear.bonus(game, book, roll.virtue)
                    val bonus = if (roll == null) 0 else virtueValue(hero, roll.virtue) + gear
                    ChoiceView(
                        choice = c,
                        locked = !SagaEngine.meets(c.requires, hero),
                        bonus = bonus,
                        gear = gear,
                        odds = roll?.let { SagaEngine.odds(it.target, bonus) },
                        oddsWithSkill = roll?.let { SagaEngine.odds(it.target, bonus + SagaEngine.SKILL_BONUS) },
                    )
                },
                result = result,
                skillReady = result == null && skillReady(story),
                ally = if (result != null) null else allyOf(game, tasks),
                stageTitle = if (story.open?.kind == KIND_ROAD) book.stageOf(raw.id)?.title else null,
            )
        }

        val chronicle = story.choices.mapNotNull { r ->
            val scene = book.scene(r.scene) ?: return@mapNotNull null
            val choice = scene.choices.firstOrNull { it.id == r.choice } ?: return@mapNotNull null
            val tier = Tier.of(r.tier)
            val outcome = outcomeOf(choice, tier) ?: return@mapNotNull null
            ChronicleEntry(scene.id, fillText(scene.title), fillText(choice.text), fillText(outcome.text), tier)
        }

        val titles = tasks.associate { it.id to it.title }
        val classVirtue = classVirtue(story)
        val fed = game.days.filter { it.day >= game.startDay }.flatMap { it.tasks }
            .groupBy { Virtue.of(it.second) ?: classVirtue }
        val shownShade = shadeOf(game)?.let { shade ->
            book.shade(shade.stage.toInt())?.let { shadeView(it, shade, game, tasks, words) }
        }

        return SagaView(
            ready = true,
            newer = stored.local.newer,
            embers = if (stored.game == null) 0 else balance(game).toInt(),
            classId = story.classId,
            virtues = hero.virtues,
            memories = story.memories,
            items = story.items,
            words = words,
            scene = open,
            next = nextStep(game),
            chronicle = chronicle,
            tagLinks = linkMap(game.links),
            walked = story.walked.toRoadIndex(),
            roadLength = book.road.size,
            shade = shownShade,
            today = todayView(game, stored.notes, tasks),
            tasks = tasks.filter { it.type in VOW_TYPES }.map { TaskRef(it.id, it.title, it.type, it.canStrike()) },
            taskLinks = linkMap(game.taskLinks),
            virtueProgress = Virtue.entries.associateWith { fed[it].orEmpty().size % SagaEngine.CREDITS_PER_VIRTUE_POINT },
            fedBy = Virtue.entries.associateWith { v ->
                fed[v].orEmpty().groupingBy { it.first }.eachCount().entries.sortedByDescending { it.value }
                    .mapNotNull { titles[it.key] }.take(FED_BY_SHOWN)
            },
            fallen = story.shades.filter { it.fellBy != null }.mapNotNull { row ->
                book.shade(row.stage.toInt())?.let { FallenShade(fillText(it.name), shadeText(it, row, words)) }
            },
            finds = game.finds.asReversed().map { it.second }.distinct()
                .mapNotNull { id -> book.finds.firstOrNull { it.id == id }?.text },
            gear = gearView(game, words, gold),
        )
    }

    companion object {
        /** Reads the story files and opens the game's database. Not on the main thread. */
        fun open(
            context: Context,
            core: RpgRepository,
            deviceId: suspend () -> String = { "" },
            connected: () -> Boolean = { false },
        ): SagaRepository {
            val assets = context.assets
            val names = assets.list(SagaContent.DIR).orEmpty().filter { it.endsWith(".json") }.sorted()
            check(names.isNotEmpty()) { "no story files in ${SagaContent.DIR}" }
            val book = SagaContent.load(
                names.map { name -> assets.open("${SagaContent.DIR}/$name").use { it.bufferedReader().readText() } },
            )
            return SagaRepository(LanternDatabase.getDatabase(context), core, book, deviceIdNow = deviceId, connected = connected)
        }

        private const val SAVE_FORMAT = "lantern-road-save"
        private const val SAVE_VERSION = 3
        private const val FULL_LANTERN_TITLE = "Every daily of the day"
        private const val NO_TITLE = "A task"
        private const val NO_SHADE = "A Shade"
        private const val FED_BY_SHOWN = 3
        private const val MAX_STRIKE = 20
        private const val MAX_HEALTH = 1_000
        private val VOW_TYPES = setOf("habit", "daily")
        private const val KIND_PROLOGUE = "prologue"
        private const val KIND_COMEBACK = "comeback"
        private const val KIND_WELCOME = "welcomeBack"
        private const val KIND_ROAD = "road"
        private val KINDS = setOf(KIND_PROLOGUE, KIND_COMEBACK, KIND_WELCOME, KIND_ROAD)
    }
}
