package com.example.saga

import androidx.room.withTransaction
import com.example.data.RpgRepository
import com.example.data.local.entities.CharacterEntity
import com.example.saga.data.EmberCreditEntity
import com.example.saga.data.LanternDatabase
import com.example.saga.data.SagaChoiceEntity
import com.example.saga.data.SagaItemEntity
import com.example.saga.data.SagaMemoryEntity
import com.example.saga.data.SagaStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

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
    private val mutex = Mutex()

    /** Re-emits after every change of the saga tables or the tags. */
    val view: Flow<SagaView> = combine(
        combine(
            dao.observeState(),
            dao.observeCredits(),
            dao.observeChoices(),
            dao.observeMemories(),
            dao.observeItems(),
        ) { _, _, _, _, _ -> },
        core.allTags,
    ) { _, _ -> }
        // The flows only say that something changed; the tables are read together.
        .map { buildView(db.withTransaction { readAll() }) }

    /** The balance, for the header badge. */
    val emberCount: Flow<Int> = combine(dao.observeState(), dao.observeCredits()) { state, credits ->
        balance(state, credits)
    }.distinctUntilChanged()

    // ------------------------------------------------------------ embers

    /** Creates the state on the first run, then turns new log events into credits. Idempotent. */
    suspend fun collectEmbers() = mutex.withLock {
        val z = zone()
        val pause = core.readSyncPrefs()
        val pausedNow = pause?.paused == true
        val state = trackPause(ensureState(), pausedNow, pause?.pausedAt, z)
        val from = SagaEngine.date(state.startDay).atStartOfDay(z).toInstant().toEpochMilli()
        val events = core.getLogsInRangeSync(from, Long.MAX_VALUE).map {
            EmberEvent(it.uid ?: "id:${it.id}", it.timestamp, it.kind, it.taskId, it.direction)
        }
        val virtueByTask = virtueByTask(decodeMap(state.tagLinksJson))
        val result = SagaEngine.credit(
            events = events,
            existing = dao.credits().map { it.toCredit() },
            startDay = state.startDay,
            pausedDays = pause?.pausedDays.orEmpty().toSet() + pausedSpan(state, z),
            zone = z,
            pausedNow = pausedNow,
            virtueOf = { virtueByTask[it] },
        )
        if (result.added.isEmpty()) return@withLock
        db.withTransaction {
            dao.addCredits(result.added.map { EmberCreditEntity(it.localDay, it.taskId, it.eventKey, it.embers, it.virtue) })
            if (result.missedBefore >= SagaEngine.WELCOME_BACK_AFTER && classChosen(state)) {
                dao.putState(state.copy(welcomePending = true))
            }
        }
    }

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
        val all = readAll()
        val next = nextStep(state, all)
        val (sceneId, kind) = when (next) {
            is NextStep.Prologue -> next.sceneId to KIND_PROLOGUE
            is NextStep.Extra -> next.sceneId to if (state.comebackPending) KIND_COMEBACK else KIND_WELCOME
            is NextStep.Road -> next.sceneId to KIND_ROAD
            is NextStep.ChooseClass, NextStep.RoadGoesOn -> return@withLock
        }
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

    suspend fun choose(choiceId: String, useSkill: Boolean, inputs: Map<String, String>) = mutex.withLock {
        val state = dao.state() ?: return@withLock
        val scene = openScene(state) ?: return@withLock
        if (state.openResultId != null) return@withLock
        val choice = scene.choices.firstOrNull { it.id == choiceId } ?: return@withLock
        val hero = hero(state, readAll())
        if (!SagaEngine.meets(choice.requires, hero)) return@withLock

        var record = SagaChoiceEntity(sceneId = scene.id, choiceId = choice.id, at = core.physicalNow())
        var outcome = choice.result
        var skillStage = 0
        val roll = choice.roll
        if (roll != null) {
            val stage = book.stageOf(scene.id)
            if (useSkill && stage != null && skillReady(state)) skillStage = stage.number
            val (d1, d2) = SagaEngine.dice(state.openSeed)
            val bonus = virtueValue(hero, roll.virtue) + if (skillStage != 0) SagaEngine.SKILL_BONUS else 0
            val tier = SagaEngine.tier(d1 + d2 + bonus, roll.target)
            outcome = outcomeOf(choice, tier)
            record = record.copy(
                tier = tier.id, die1 = d1, die2 = d2, bonus = bonus, target = roll.target, skillUsed = skillStage != 0,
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
                )
            )
        }
    }

    /** "Continue" after a result. */
    suspend fun finishScene() = mutex.withLock {
        val state = dao.state() ?: return@withLock
        if (state.openSceneId == null || state.openResultId == null) return@withLock
        val closed = state.copy(openSceneId = null, openKind = null, openSeed = 0, openResultId = null)
        dao.putState(
            when (state.openKind) {
                KIND_PROLOGUE -> closed.copy(prologueWalked = state.prologueWalked + 1)
                KIND_COMEBACK -> closed.copy(comebackPending = false)
                KIND_WELCOME -> closed.copy(welcomePending = false)
                else -> closed.copy(walked = state.walked + 1)
            }
        )
    }

    suspend fun chooseClass(classId: String) = mutex.withLock {
        val state = ensureState()
        if (state.classId != null || state.prologueWalked < book.prologue.size) return@withLock
        if (openScene(state) != null || book.classInfo(classId) == null) return@withLock
        // Character first: if this is cut short, the choice is simply asked again.
        writeCharacter { it.copy(cls = classId) }
        dao.putState(state.copy(classId = classId))
    }

    suspend fun linkTag(tagId: String, virtueId: String?) = mutex.withLock {
        val state = ensureState()
        val links = decodeMap(state.tagLinksJson).toMutableMap()
        val virtue = Virtue.of(virtueId)
        if (virtue == null) links.remove(tagId) else links[tagId] = virtue.id
        dao.putState(state.copy(tagLinksJson = encodeMap(links)))
    }

    private suspend fun writeCharacter(change: (CharacterEntity) -> CharacterEntity) = core.inTransaction {
        core.insertCharacter(change(core.getCharacterSync()).copy(updatedAt = core.hlcClock.now()))
    }

    // ------------------------------------------------------------ save file

    suspend fun exportSave(): String = mutex.withLock {
        ensureState()
        val all = db.withTransaction { readAll() }
        saveJson.encodeToString(
            SaveFile.serializer(),
            SaveFile(
                format = SAVE_FORMAT,
                version = SAVE_VERSION,
                state = all.state!!,
                credits = all.credits,
                choices = all.choices,
                memories = all.memories,
                items = all.items,
            ),
        )
    }

    /** False = not a valid save file, nothing changed. */
    suspend fun importSave(json: String): Boolean = mutex.withLock {
        val save = try {
            saveJson.decodeFromString(SaveFile.serializer(), json).takeIf { isValid(it) }
        } catch (e: IllegalArgumentException) { // includes SerializationException
            null
        } ?: return@withLock false
        db.withTransaction {
            dao.clearState()
            dao.clearCredits()
            dao.clearChoices()
            dao.clearMemories()
            dao.clearItems()
            dao.putState(save.state)
            dao.addCredits(save.credits)
            save.choices.forEach { dao.addChoice(it) }
            save.memories.forEach { dao.addMemory(it) }
            save.items.forEach { dao.addItem(it) }
        }
        // The class belongs to the character row, which is not part of the save file.
        val cls = save.state.classId
        if (cls != null && core.character.first()?.cls != cls) writeCharacter { it.copy(cls = cls) }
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
        if (save.format != SAVE_FORMAT || save.version != SAVE_VERSION) return false
        if (s.id != 1 || !isDay(s.startDay)) return false
        if (s.embersSpent < 0 || s.prologueWalked < 0 || s.walked < 0 || s.skillUsedStage < 0) return false
        if ((s.pausedFrom != 0 && !isDay(s.pausedFrom)) || (s.pausedTo != 0 && !isDay(s.pausedTo))) return false
        if (s.classId != null && book.classInfo(s.classId) == null) return false
        decodeMap(s.wordsJson) // throws when not a map of strings
        if (decodeMap(s.tagLinksJson).values.any { Virtue.of(it) == null }) return false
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
    )

    private suspend fun readAll() = Tables(dao.state(), dao.credits(), dao.choices(), dao.memories(), dao.items())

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
        return NextStep.Road(scene.id, stage, stage.scenes.indexOf(roadId) + 1)
    }

    /** Every declared word at its default, overlaid with what the user wrote. */
    private fun words(state: SagaStateEntity?): Map<String, String> {
        val words = LinkedHashMap<String, String>()
        book.scenes.forEach { s -> s.inputs.forEach { words.putIfAbsent(it.key, it.default) } }
        if (state != null) words.putAll(decodeMap(state.wordsJson))
        return words
    }

    private fun buildView(all: Tables): SagaView {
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
                SceneResult(r.choiceId, choice.text, outcome, tier, r.die1, r.die2, r.bonus, r.target, r.skillUsed)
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
        )
    }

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
    )

    private companion object {
        const val SAVE_FORMAT = "lantern-road-save"
        const val SAVE_VERSION = 1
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
