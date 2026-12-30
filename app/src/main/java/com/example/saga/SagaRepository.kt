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
import com.example.saga.packs.PackLang
import com.example.saga.packs.StrictJson
import com.example.saga.shared.CanPlay
import com.example.saga.shared.CountContext
import com.example.saga.shared.CountResult
import com.example.saga.shared.LANTERN_CONTENT
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternChoice
import com.example.saga.shared.LanternClass
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternGear
import com.example.saga.shared.LanternLegacy
import com.example.saga.shared.LanternLink
import com.example.saga.shared.LanternOpen
import com.example.saga.shared.LanternPack
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.LanternShade
import com.example.saga.shared.LanternStage
import com.example.saga.shared.LanternStory
import com.example.saga.shared.MergeMode
import com.example.saga.shared.activate
import com.example.saga.shared.activePack
import com.example.saga.shared.balance
import com.example.saga.shared.canPlay
import com.example.saga.shared.canon
import com.example.saga.shared.canonStory
import com.example.saga.shared.count
import com.example.saga.shared.damage
import com.example.saga.shared.embersOf
import com.example.saga.shared.forget
import com.example.saga.shared.install
import com.example.saga.shared.lanternZone
import com.example.saga.shared.merge as mergeGames
import com.example.saga.shared.newGame
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.rebirth as rebirthOf
import com.example.saga.shared.ref
import com.example.saga.shared.replaceGame
import com.example.saga.shared.restartStory as restarted
import com.example.saga.shared.sorted
import com.example.saga.shared.splitRef
import com.example.saga.shared.startOfDay
import com.example.saga.shared.strictJson
import com.example.saga.shared.uninstall
import com.example.saga.shared.virtueCounts
import com.example.saga.shared.virtueFor
import com.example.saga.shared.withPack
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.example.saga.data.StrikeNote as TodayNote

/** What every write to the game shares, whichever [SagaRepository] it comes from. */
object SagaWrites {
    internal val lock = Mutex()
    private val _replaced = MutableStateFlow(0)

    /** Goes up when the story on the screen was erased or another one took its place: what was typed for it is void. */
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

/** The active story with its book; made only when it can be played here. */
private class Play(
    val pack: LanternPack,
    val story: LanternStory,
    val book: SagaBook,
    val content: Long,
    private val show: () -> SagaBook,
) {
    /** Every declared word at its default, overlaid with what the user wrote. */
    val words: Map<String, String> by lazy { wordsOf(book, story) }

    /** [book] and [words] as the screens read them. */
    val shown: SagaBook by lazy { show() }
    val shownWords: Map<String, String> by lazy { shownWordsOf(book, shown, story) }
}

/** The books as they were when a step began, so that an install meanwhile can't change them half way. */
private class Shelf(val packs: Map<String, PackBook>, private val speak: Speak) {
    /** English, for every decision. */
    val books: Map<String, SagaBook> = packs.mapValues { it.value.book }

    /** For the screens only. */
    val shown: Map<String, SagaBook> by lazy { packs.mapValues { it.value.shown(lang(it.key)) } }

    /** The language of the screens, which a story need not have. */
    val wording: String get() = speak.of(PackLang.SCREENS)

    fun lang(pack: String): String = speak.of(packs[pack]?.languages ?: setOf(PackLang.EN))

    fun why(game: LanternGame): CanPlay {
        val pack = game.activePack() ?: return CanPlay.OFF
        return canPlay(game, pack.id, books[pack.id], packs[pack.id]?.content ?: 0)
    }

    fun play(game: LanternGame): Play? {
        if (why(game) != CanPlay.OK) return null
        val pack = game.activePack() ?: return null
        val mine = packs[pack.id] ?: return null
        return Play(pack, pack.story ?: return null, mine.book, mine.content) { mine.shown(lang(pack.id)) }
    }
}

private fun wordsOf(book: SagaBook, story: LanternStory?): Map<String, String> {
    val words = LinkedHashMap<String, String>()
    book.scenes.forEach { s -> s.inputs.forEach { words.putIfAbsent(it.key, it.default) } }
    if (story != null) words.putAll(story.words)
    return words
}

private fun shownWordsOf(book: SagaBook, shown: SagaBook, story: LanternStory?): Map<String, String> {
    val words = wordsOf(book, story)
    if (shown === book) return words
    // Two scenes may ask for the same word with other defaults: the one that was saved counts, else the first.
    val english = HashMap<String, String>()
    val other = HashMap<String, String>()
    book.scenes.zip(shown.scenes) { scene, said ->
        scene.inputs.zip(said.inputs) { input, saidInput ->
            val key = input.key
            if (key !in english || (english[key] != words[key] && input.default == words[key])) {
                english[key] = input.default
                other[key] = saidInput.default
            }
        }
    }
    return PackLang.words(words, english, other)
}

/** The same story is active in both and stands where it stood. */
private fun sameStory(a: LanternGame, b: LanternGame): Boolean {
    val (one, other) = a.activePack() to b.activePack()
    return one?.id == other?.id && one?.story?.let(::canonStory) == other?.story?.let(::canonStory)
}

/**
 * The steps of the story act on the active one, and change nothing when it can't be played here.
 *
 * The game's state: embers counted from the app's event log, the open scene, choices and the save
 * file. From the app's own database it only reads, except for the class of the character and the
 * gold paid for gear.
 */
class SagaRepository(
    private val db: LanternDatabase,
    private val core: RpgRepository,
    private val packs: PackBooks,
    private val zone: () -> java.time.ZoneId = { com.example.data.boot.BootGate.zoneProvider() },
    private val newSeed: () -> Long = { java.security.SecureRandom().nextLong() },
    /** This device's id in the event log and the game. */
    private val deviceIdNow: suspend () -> String = { "" },
    /** The language the player reads in; only what is shown depends on it. */
    private val speak: StateFlow<Speak> = MutableStateFlow(Speak()),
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

    private val shelves: Flow<Shelf> = combine(packs.books, refresh, speak) { books, _, speak -> Shelf(books, speak) }

    private fun shelf() = Shelf(packs.books.value, speak.value)

    /** The book of a pack whose files are on this device. */
    fun book(pack: String = LANTERN_ROAD): SagaBook? = packs.books.value[pack]?.book

    /** Titles; emits again after every change of the tags too. */
    private val rewards: Flow<List<String>> = combine(core.allTags, core.allRewards) { _, list -> list.map { it.title } }

    /** Re-emits after every change of the game, the books, the tags, the tasks, the rewards or the gold. */
    val view: Flow<SagaView> = combine(store.watch(), shelves, core.allTasks, rewards, gold) { stored, shelf, tasks, rewards, gold ->
        buildView(stored, shelf, tasks, gold, rewards)
    }
        .flowOn(Dispatchers.Default)

    /** Only embers, road and Shade of [view]; the task screen always has it on, so the story is not shown. */
    val strip: Flow<SagaView> = combine(store.watch(), packs.books, speak) { stored, books, speak ->
        val shelf = Shelf(books, speak)
        buildView(stored.withoutStory(shelf), shelf, emptyList(), gold = 0.0)
    }
        .flowOn(Dispatchers.Default)

    /** The balance, for the header badge. */
    val emberCount: Flow<Int> = store.watch()
        .map { stored -> stored.game?.let { balance(it).toInt() } ?: 0 }
        .distinctUntilChanged()

    /** The hero for the header of the app; null without a game. */
    val hero: Flow<HeroLook?> = combine(store.watch(), packs.books, speak) { stored, books, speak ->
        stored.game?.takeIf { !stored.broken }?.let { heroLook(it, Shelf(books, speak).shown) }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** A story that can't be played stays as it is, or it would no longer show why. */
    private fun Stored.withoutStory(shelf: Shelf): Stored {
        val game = game?.takeIf { shelf.play(it) != null } ?: return this
        val bare = game.packs.map { pack ->
            val story = pack.story?.copy(open = null, choices = emptyList(), memories = emptyList(), items = emptyList())
            pack.copy(gear = emptyList(), finds = emptyList(), story = story)
        }
        return copy(game = game.copy(packs = bare, hero = emptyList()))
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
        if (!connected()) tryClass(new.game!!)
        collected(old.game!!, result, shelf())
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
        val book = shelf().play(game)?.book
        val finds = book?.finds?.map { it.id }
        val result = count(game, context(game, book, finds, fitShade, tasks, events, pausedDays, pausedNow, fullLantern(events, tasks)))
        val notes = strikeNotes(old.notes, game, result.game, events)
        return old.copy(game = result.game, local = local, notes = notes) to result
    }

    /** With the class of the character's last rebirth: that may have been on another device. */
    private suspend fun reborn(game: LanternGame): LanternGame =
        RpgEngine.rebornAs(core.getCharacterSync())?.let { (at, cls) -> rebirthOf(game, cls, at) } ?: game

    private fun collected(before: LanternGame, result: CountResult, shelf: Shelf): Collected {
        val report = result.report
        val nothing = report.embers == 0 && report.strikes == 0L && !report.fell && !report.find && !report.fullLantern
        if (nothing && report.newestAt == 0L) return Collected()
        val play = shelf.play(result.game)
        val shade = play?.let(::shadeOf)
        val fellBefore = play != null && shade != null &&
            before.pack(play.pack.id)?.story?.shades.orEmpty().any { it.stage == shade.stage && it.fellBy != null }
        // With no Shade left to come, strikes after the last fall help nothing and are not announced.
        val forNext = play != null && shade != null && fellBefore && moreShades(play.book, shade)
        return Collected(
            embers = report.embers,
            strikes = if (shade == null || (fellBefore && !forNext)) 0 else report.strikes.toInt(),
            shadeName = shade?.let { play.shown.shade(it.stage.toInt()) }?.let { SagaContent.fill(it.name, play.shownWords) },
            damage = shade?.let { landed(result.game, play, it) } ?: 0,
            health = shade?.health?.toInt() ?: 0,
            fell = report.fell,
            forNext = forNext,
            fullLantern = report.fullLantern,
            find = report.find,
            newestAt = report.newestAt,
            pack = result.game.activePack()?.id.orEmpty(),
        )
    }

    /** The game with the Shade of its stage in place, as before a step of the story. Finds only come from a real count. */
    private suspend fun settled(stored: Stored, shelf: Shelf): LanternGame {
        val game = stored.game!!
        val book = shelf.play(game)?.book ?: return game
        val tasks = core.getAllTasksSync()
        return count(game, context(game, book, null, stored.local.known == null, tasks, emptyList(), emptySet(), false, null)).game
    }

    private suspend fun context(
        game: LanternGame,
        /** Of the active story; null when it can't be played. */
        book: SagaBook?,
        finds: List<String>?,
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
            stages = book?.stages?.map { LanternStage(it.number.toLong(), it.scenes, book.shade(it.number) != null) },
            finds = finds,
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
    private fun moreShades(book: SagaBook, shade: LanternShade) = book.stages.any { it.number > shade.stage && book.shade(it.number) != null }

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
            val old = before.strikes.firstOrNull { it.day == row.day && it.task == row.task }
            if (old?.hits == row.hits) continue
            val fresh = TodayNote(today, row.task, if (row.task.isEmpty()) FULL_LANTERN_TITLE else NO_TITLE, emptyList())
            val note = out[today to row.task] ?: fresh
            out[today to row.task] = if (row.task.isEmpty()) note else noted(note, row, old?.hits?.size ?: 0, after, events)
        }
        return out.values.toList()
    }

    /** [note] with the title and bonuses of the events that struck in [row] now, after its first [from] hits. */
    private fun noted(note: TodayNote, row: LanternRow, from: Int, after: LanternGame, events: List<EmberEvent>): TodayNote {
        // Everything counted now went to the active story.
        val vow = after.activePack()?.let { pack ->
            pack.story?.shades?.firstOrNull { ref(pack.id, it.stage) == row.hits.lastOrNull()?.target }?.vow?.first
        }
        var title = note.title
        val names = LinkedHashSet(note.names)
        struckBy(events, after, row.day, row.task).drop(from).take((row.hits.size - from).coerceAtLeast(0))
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
        if (needsDeathAcknowledge && game.heroClass.id.isNotEmpty()) {
            val now = core.physicalNow()
            // Past the last fall and the last played one, so that a slow clock does not swallow it.
            val fall = maxOf(now, game.comeback.first + 1, game.comeback.second + 1)
            game = game.copy(comeback = fall to game.comeback.second, saved = now)
        }
        store.write(old, old.copy(game = game, local = old.local.copy(deathNoted = needsDeathAcknowledge)))
    }

    // ------------------------------------------------------------ play

    /** A step of the story by the user; it wins over an idle device's story. [game] = the game [play] is from, else changed. */
    private fun acted(game: LanternGame, play: Play, story: LanternStory = play.story): LanternGame {
        val now = core.physicalNow()
        val stamped = story.copy(at = maxOf(now, play.story.at + 1), dev = deviceId)
        return game.withPack(play.pack.copy(story = stamped)).copy(saved = now)
    }

    private fun LanternLocal.played() = copy(playSeq = playSeq + 1)

    /** Opens what `view.next` says. A road scene costs 1 ember. */
    suspend fun openNext() = mutex.withLock { openNext(freeOnly = false) }

    /** Into the story, but never for an ember. True = a scene or the choice of a class is on the table. */
    suspend fun openFree(): Boolean = mutex.withLock {
        openNext(freeOnly = true)
        val game = playable()?.game ?: return@withLock false
        val play = shelf().play(game) ?: return@withLock false
        openScene(play) != null || nextStep(game, play) is NextStep.ChooseClass
    }

    /** The caller holds the lock. */
    private suspend fun openNext(freeOnly: Boolean) {
        val old = playable() ?: return
        val shelf = shelf()
        if (shelf.play(old.game!!)?.let(::openScene) != null) return
        val new = old.copy(game = settled(old, shelf))
        store.write(old, opened(new, shelf, freeOnly) ?: new)
    }

    private fun opened(stored: Stored, shelf: Shelf, freeOnly: Boolean): Stored? {
        val game = stored.game!!
        val play = shelf.play(game) ?: return null
        val next = nextStep(game, play)
        val (sceneId, kind) = when (next) {
            is NextStep.Prologue -> next.sceneId to KIND_PROLOGUE
            is NextStep.Extra -> next.sceneId to if (comebackWaits(game)) KIND_COMEBACK else KIND_WELCOME
            is NextStep.Road -> next.sceneId to KIND_ROAD
            is NextStep.ChooseClass, NextStep.RoadGoesOn, is NextStep.None -> return null
        }
        if (next is NextStep.Road && (freeOnly || next.guarded)) return null
        val cost = if (kind == KIND_ROAD) 1 else 0
        if (balance(game) < cost) return null
        val seed = newSeed().toString()
        val story = play.story.copy(
            content = maxOf(play.story.content, play.content),
            spent = play.story.spent + cost,
            open = LanternOpen(sceneId, kind, seed, false),
        )
        var local = stored.local.played()
        if (kind == KIND_COMEBACK) local = local.copy(comebackOpen = seed to game.comeback.first)
        return stored.copy(game = acted(game, play, story), local = local)
    }

    /** [shownAlly] = the ally in the odds the user saw. If another one stands there now, nothing is rolled. */
    suspend fun choose(
        choiceId: String,
        useSkill: Boolean,
        inputs: Map<String, String>,
        useAlly: Boolean = false,
        shownAlly: String? = null,
    ) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        val shelf = shelf()
        val play = shelf.play(game) ?: return@withLock
        val story = play.story
        val open = story.open ?: return@withLock
        val scene = openScene(play) ?: return@withLock
        if (open.answered) return@withLock
        val choice = scene.choices.firstOrNull { it.id == choiceId } ?: return@withLock
        val hero = hero(game, play)
        if (!SagaEngine.meets(choice.requires, hero)) return@withLock

        var record = LanternChoice(scene = scene.id, choice = choice.id, at = core.physicalNow())
        var outcome = choice.result
        var skillStage = 0
        var allyStage = 0
        val roll = choice.roll
        if (roll != null) {
            val stage = play.book.stageOf(scene.id)
            if (useSkill && stage != null && skillReady(game, play)) skillStage = stage.number
            val (d1, d2) = SagaEngine.dice(open.seed.toLong())
            val ally = if (useAlly && stage != null) allyOf(game, play, core.getAllTasksSync()) else null
            if (useAlly && shownAlly != null && ally != shownAlly) {
                lookAgain()
                return@withLock
            }
            if (ally != null && stage != null) allyStage = stage.number
            val bonus = virtueValue(hero, roll.virtue) + LanternGear.bonus(game, shelf.books, roll.virtue) +
                SagaRules.ward(play.book, scene.id, story.words.toMap()) +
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
            // A shown default is saved as the English one, so no translation gets into the game by itself.
            val shown = play.shown.scene(scene.id)?.inputs?.firstOrNull { it.key == input.key }?.default
            word = word.trim()
            val isDefault = word.isEmpty() || (shown != null && shown != input.default && word == shown.trim())
            words[input.key] = if (isDefault) input.default else word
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
        store.write(old, old.copy(game = acted(game, play, after).sorted(), local = old.local.played()))
    }

    /** "Continue" after a result. */
    suspend fun finishScene() = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        val shelf = shelf()
        val play = shelf.play(game) ?: return@withLock
        val story = play.story
        val open = story.open?.takeIf { it.answered } ?: return@withLock
        val closed = story.copy(open = null)
        var comeback = game.comeback
        var heroClass = game.heroClass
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
            else -> {
                heroClass = heroClass.copy(steps = heroClass.steps + 1)
                closed.copy(walked = story.walked + 1)
            }
        }
        val done = old.copy(game = acted(game, play, after).copy(comeback = comeback, heroClass = heroClass), local = local)
        store.write(old, done.copy(game = settled(done, shelf)))
    }

    /** The first class, for all stories. */
    suspend fun chooseClass(classId: String) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = old.game!!
        val play = shelf().play(game) ?: return@withLock
        if (game.heroClass.id.isNotEmpty() || play.story.prologueWalked < play.book.prologue.size) return@withLock
        if (play.story.open != null || play.book.classInfo(classId) == null) return@withLock
        // Character first: if this is cut short, the choice is simply asked again.
        core.editCharacter { it.copy(cls = classId) }
        val chosen = acted(game, play).copy(heroClass = LanternClass(classId))
        store.write(old, old.copy(game = reborn(chosen), local = old.local.played()))
    }

    /**
     * The Orb of Rebirth: the character starts again at level 1 as [classId], and all stories, if a class
     * is chosen already, go on with the new one. No step of a story. Works while the game is switched off too. Returns what to tell the user.
     */
    suspend fun rebirth(classId: String): String = mutex.withLock {
        deviceId = deviceIdNow()
        val (done, said) = core.rebirth(classId)
        // When this fails, the next count does it.
        if (done) logged("the class of the rebirth") {
            val old = store.read()
            val game = old.game?.takeUnless { old.broken || old.local.newer }
            val next = game?.let { reborn(it) }
            if (next != null && next !== game) store.write(old, old.copy(game = next))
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

    // ------------------------------------------------------------ story packages

    /**
     * Turns the pack on; the first one becomes the active story. Also for an update and for the files on a second device.
     * [content] is the manifest's. False = the game can't be changed now: the files have to go again.
     */
    suspend fun installPack(id: String, version: Long, title: String, author: String, content: Long): Boolean =
        changePacks { game, now -> install(game, id, version, title, author, content, now) }

    /** Hides the pack; its story, gear and finds stay for the next install. */
    suspend fun uninstallPack(id: String): Boolean = changePacks { game, now -> uninstall(game, id, now) }

    /** Makes it the active story; "" = none. */
    suspend fun activatePack(id: String): Boolean = changePacks { game, now -> activate(game, id, now) }

    /** Drops the story, gear and finds of the pack for good. [keep] as in [importSave]. */
    suspend fun forgetPack(id: String, keep: suspend (String) -> Unit): Boolean =
        changePacks(keep) { game, now -> forget(game, id, now) }

    /** The story from its beginning; gear, finds and class stay, the embers stay spent. */
    suspend fun restartStory(id: String): Boolean = changePacks { game, now -> restarted(game, id, now) }

    /** False = there is no game that can be changed. */
    private suspend fun changePacks(
        keep: suspend (String) -> Unit = {},
        change: (LanternGame, Long) -> LanternGame,
    ): Boolean = mutex.withLock {
        val old = playable() ?: return@withLock false
        val game = old.game!!
        val changed = change(game, core.physicalNow())
        if (changed === game) return@withLock true
        keep(saveText(game))
        store.write(old, old.copy(game = settled(old.copy(game = changed), shelf())))
        if (!sameStory(game, changed)) SagaWrites.noteReplaced()
        true
    }

    // ------------------------------------------------------------ hero and gear

    // An item in a pack goes by its own id; one the user has by its ref, see `LanternGear.Owned.ref`.

    /** Takes one of the items the Shade of [stage] in [pack] left. Free. Nothing when another pick waits by now, as after a double tap. */
    suspend fun pickGear(pack: String, stage: Long, itemId: String) = changeGear { game, books, now ->
        val waiting = LanternGear.waiting(game, books)
        if (waiting?.pack == pack && waiting.stage == stage) LanternGear.pick(game, books, itemId, now) else null
    }

    /** [ref] null = take off what is worn there. */
    suspend fun wearGear(slot: String, ref: String?) =
        changeGear { game, books, now -> LanternGear.wear(game, books, slot, ref.orEmpty(), now) }

    /** [key] and [value] as in [LanternGear.LOOKS]. */
    suspend fun look(key: String, value: Int) =
        changeGear { game, _, now -> LanternGear.look(game, key, value.toString(), now) }

    /** How a payment went; the screens word it. [Paid.item] is the name as it is shown, `virtue` an id. */
    sealed interface Paid {
        data class Bought(val item: String) : Paid
        data class Tempered(val item: String) : Paid
        data class Attuned(val item: String, val virtue: String) : Paid
        data object NoGold : Paid
    }

    /** Null when there was nothing to buy, as after a double tap. */
    suspend fun buyGear(pack: String, itemId: String): Paid? {
        val title = if (pack == LANTERN_ROAD) "the Lantern Road" else book(pack)?.title
        return payForGear(ref(pack, itemId), LanternGear.PRICE, "Gear for $title", Paid::Bought) { game, books, now ->
            LanternGear.buy(game, books, pack, itemId, now)
        }
    }

    /** The item helps [virtueId] from now on. Returns as [buyGear]. */
    suspend fun attuneGear(ref: String, virtueId: String): Paid? {
        val effect = "Now for ${Virtue.of(virtueId)?.label ?: return null}"
        return payForGear(ref, LanternGear.ATTUNE, effect, { Paid.Attuned(it, virtueId) }) { game, books, now ->
            LanternGear.attune(game, books, ref, virtueId, now)
        }
    }

    /** From +1 to +2. Returns as [buyGear]. */
    suspend fun temperGear(ref: String): Paid? =
        payForGear(ref, LanternGear.TEMPER, "Tempered", Paid::Tempered) { game, books, now ->
            LanternGear.temper(game, books, ref, now)
        }

    /** Like a link, no step of the story. [change] gives null when it is not allowed. */
    private suspend fun changeGear(change: (LanternGame, Map<String, SagaBook>, Long) -> LanternGame?) = mutex.withLock {
        val old = playable() ?: return@withLock
        val game = change(old.game!!, shelf().books, core.physicalNow()) ?: return@withLock
        store.write(old, old.copy(game = game))
    }

    private suspend fun payForGear(
        ref: String,
        cost: Int,
        effect: String,
        paid: (shownName: String) -> Paid,
        change: (LanternGame, Map<String, SagaBook>, Long) -> LanternGame?,
    ): Paid? = mutex.withLock {
        val old = playable() ?: return@withLock null
        val shelf = shelf()
        val books = shelf.books
        val (pack, itemId) = splitRef(ref)
        val name = books[pack]?.gearInfo(itemId)?.name ?: return@withLock null
        val shownName = shelf.shown[pack]?.gearInfo(itemId)?.name ?: name
        val game = change(old.game!!, books, core.physicalNow()) ?: return@withLock null
        // Gold and gear are in two databases: a cancel must not come between them.
        withContext(NonCancellable) {
            if (!core.spendGold(cost)) return@withContext Paid.NoGold
            try {
                store.write(old, old.copy(game = game))
            } catch (e: Exception) {
                runCatching { core.giveBackGold(cost) }.onFailure(e::addSuppressed)
                throw e
            }
            core.logPurchase(name, cost.toDouble(), effect)
            paid(shownName)
        }
    }

    /** One vow per stage, while its Shade stands. A new one only when the chosen task can no longer strike. */
    suspend fun vow(taskId: String) = mutex.withLock {
        val old = playable() ?: return@withLock
        val shelf = shelf()
        val settled = old.copy(game = settled(old, shelf))
        store.write(old, vowed(settled, shelf, taskId, core.getAllTasksSync()))
    }

    private fun vowed(stored: Stored, shelf: Shelf, taskId: String, tasks: List<TaskEntity>): Stored {
        val game = stored.game!!
        val play = shelf.play(game) ?: return stored
        val shade = shadeOf(play) ?: return stored
        if (vowStands(shade, tasks) || shade.fellBy != null) return stored
        val task = tasks.firstOrNull { it.id == taskId && it.canStrike() } ?: return stored
        val shades = play.story.shades.map { if (it.stage == shade.stage) it.copy(vow = task.id to task.title) else it }
        return stored.copy(game = acted(game, play, play.story.copy(shades = shades)), local = stored.local.played())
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
     * file's stories replace the present ones. [keep] gets the present game as a save file before it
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
        val game = if (united) mergeGames(own!!, copy, MergeMode.IMPORT) else replaceGame(own, copy, core.physicalNow(), newId(), zone())
        // Only a replace must win over the game in Dropbox.
        val replaces = !merge && (connected() || old.local.known != null)
        val local = if (united) old.local else old.local.copy(comebackOpen = null, pending = if (replaces) newId() else old.local.pending)
        val new = old.copy(game = game, local = local)
        store.write(old, new, replaceBroken = old.broken)
        // A merge that kept the own story leaves what was typed for it.
        if (!united || !sameStory(own!!, game)) SagaWrites.noteReplaced()
        // The class belongs to the character row, which is not part of the save file.
        tryClass(game)
        true
    }

    /**
     * The class of the game to the character. A new stamp only while connected: else this device's
     * old character would beat the newer one of the others at the next connect.
     */
    internal suspend fun giveClass(game: LanternGame) {
        val cls = game.heroClass
        if (cls.id.isNotEmpty()) core.changeClass(cls.id, stamp = connected(), rebornAt = cls.rebornAt)
    }

    /** For after the game is stored: a failure must not undo that, the next count tries again. */
    private suspend fun tryClass(game: LanternGame) = logged("the class") { giveClass(game) }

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
            return file["game"]?.let { (parseLantern(it, fromFile = true) as? LanternParse.Ok)?.game }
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

    /** What the books here must be able to show, or a story would be stuck. */
    private fun isValid(game: LanternGame): Boolean {
        val shelf = shelf()
        val cls = game.heroClass.id
        val known = cls.isEmpty() || SagaContent.classOf(null, cls) != null || shelf.books.values.any { it.classInfo(cls) != null }
        return known && game.packs.all { pack -> pack.story?.let { isValid(it, shelf.packs[pack.id]) } != false }
    }

    private fun isValid(story: LanternStory, mine: PackBook?): Boolean {
        val open = story.open ?: return true
        if (open.kind !in KINDS || open.seed.toLongOrNull() == null) return false
        if (!open.answered) return true
        val made = story.choices.lastOrNull()?.takeIf { it.scene == open.scene } ?: return false
        // An older package does not have to know the choice: the story then waits for the update.
        val scene = mine?.takeIf { it.content >= story.content }?.book?.scene(open.scene) ?: return true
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

    private fun openScene(play: Play): Scene? = play.story.open?.let { play.book.scene(it.scene) }

    /** [play] null = without a story. */
    private fun hero(game: LanternGame, play: Play?) = HeroFacts(
        cls = game.heroClass.id.ifEmpty { null },
        virtues = SagaEngine.virtues(classVirtue(game, play), virtueCounts(game).mapKeys { it.key.ifEmpty { null } }),
        memories = play?.story?.memories.orEmpty().toCollection(LinkedHashSet()),
        items = play?.story?.items.orEmpty().toCollection(LinkedHashSet()),
    )

    private fun classVirtue(game: LanternGame, play: Play?) = Virtue.of(SagaContent.classOf(play?.book, game.heroClass.id)?.virtue)

    private fun virtueValue(hero: HeroFacts, virtueId: String): Int =
        Virtue.of(virtueId)?.let { hero.virtues[it] } ?: 0

    private fun outcomeOf(choice: Choice, tier: Tier?): Outcome? = when (tier) {
        null -> choice.result
        Tier.TRIUMPH -> choice.triumph
        Tier.COST -> choice.cost
        Tier.SETBACK -> choice.setback
    }

    private fun skillReady(game: LanternGame, play: Play): Boolean {
        val open = play.story.open ?: return false
        if (open.kind != KIND_ROAD || game.heroClass.id.isEmpty()) return false
        val stage = play.book.stageOf(open.scene) ?: return false
        return play.story.skillUsedStage != stage.number.toLong()
    }

    /** The scene of the road the hero stands before. */
    private fun roadId(play: Play): String? = play.book.road.getOrNull(roadIndex(play))

    private fun roadIndex(play: Play): Int = play.story.walked.coerceIn(0L, play.book.road.size.toLong()).toInt()

    private fun shadeOf(play: Play): LanternShade? {
        val stage = roadId(play)?.let(play.book::stageOf) ?: return null
        return play.story.shades.firstOrNull { it.stage == stage.number.toLong() }
    }

    private fun comebackWaits(game: LanternGame) = game.comeback.first > game.comeback.second

    private fun nextStep(game: LanternGame, play: Play): NextStep {
        val story = play.story
        val book = play.book
        book.prologue.getOrNull(story.prologueWalked.coerceIn(0L, book.prologue.size.toLong()).toInt())
            ?.let { return NextStep.Prologue(it) }
        if (game.heroClass.id.isEmpty()) {
            val leans = story.choices.filter { it.scene in book.prologue }.mapNotNull { c ->
                book.scene(c.scene)?.choices?.firstOrNull { it.id == c.choice }?.leans
            }
            return NextStep.ChooseClass(SagaEngine.suggestClass(book, leans))
        }
        if (comebackWaits(game) && book.scene(book.comeback) != null) return NextStep.Extra(book.comeback)
        if (story.welcome && book.scene(book.welcomeBack) != null) return NextStep.Extra(book.welcomeBack)
        val roadId = roadId(play) ?: return NextStep.RoadGoesOn
        val scene = SagaEngine.resolve(book, roadId, hero(game, play)) ?: return NextStep.RoadGoesOn
        val stage = book.stageOf(roadId) ?: return NextStep.RoadGoesOn
        val guarded = roadId == stage.scenes.last() &&
            story.shades.any { it.stage == stage.number.toLong() && it.fellBy == null }
        return NextStep.Road(scene.id, stage, stage.scenes.indexOf(roadId) + 1, guarded)
    }

    /** What the bar shows: at most the health. */
    private fun landed(game: LanternGame, play: Play, shade: LanternShade): Int =
        damage(game, play.pack.id, shade.stage).coerceAtMost(shade.health).toInt()

    /** Who can stand with the hero on a roll now: the vowed task if done today, or the longest streak. */
    private fun allyOf(game: LanternGame, play: Play, tasks: List<TaskEntity>): String? {
        val open = play.story.open ?: return null
        if (open.kind != KIND_ROAD) return null
        val stage = play.book.stageOf(open.scene) ?: return null
        if (play.story.allyUsedStage == stage.number.toLong()) return null
        val vow = play.story.shades.firstOrNull { it.stage == stage.number.toLong() }?.vow
        val today = today(game)
        if (vow != null && game.strikes.any { it.day == today && it.task == vow.first }) return vow.second
        return tasks.filter { it.type == "daily" && (it.streak ?: 0) >= SagaEngine.STREAK_DAYS }.maxByOrNull { it.streak ?: 0 }?.title
    }

    private fun shadeView(
        info: ShadeInfo,
        shade: LanternShade,
        game: LanternGame,
        play: Play,
        tasks: List<TaskEntity>,
        lang: String,
    ) = ShadeView(
        name = SagaContent.fill(info.name, play.shownWords),
        picture = info.fallPicture?.takeIf { shade.fellBy != null } ?: info.picture,
        pictureAlt = if (shade.fellBy != null && info.fallPicture != null) info.fallPictureAlt else info.pictureAlt,
        text = shadeText(info, shade, play.shownWords, lang),
        health = shade.health.toInt(),
        damage = if (shade.fellBy != null) shade.health.toInt() else landed(game, play, shade),
        fallen = shade.fellBy != null,
        vow = shade.vow?.second.takeIf { vowStands(shade, tasks) },
        moreToCome = moreShades(play.book, shade),
    )

    // The task's title goes in last, so braces in it are left alone.
    private fun shadeText(info: ShadeInfo, shade: LanternShade, words: Map<String, String>, lang: String): String {
        val fellBy = shade.fellBy ?: return SagaContent.fill(info.arrives, words)
        return SagaContent.fill(info.falls, words).replace("{task}", PackLang.quoted(PackLang.taskTitle(fellBy, lang), lang))
    }

    /** "Today" in the game's zone. */
    private fun today(game: LanternGame): Int = SagaEngine.dayOf(core.physicalNow(), lanternZone(game.zone, zone()))

    private fun todayView(game: LanternGame, shelf: Shelf, notes: List<TodayNote>, tasks: List<TaskEntity>): TodayView {
        val today = today(game)
        val day = game.days.firstOrNull { it.day == today }
        val count = day?.tasks?.size ?: 0
        val rows = game.strikes.filter { it.day == today }
        // One find a day over all packs. Without its book it has no text here.
        val find = game.packs.firstNotNullOfOrNull { pack -> pack.finds.firstOrNull { it.first == today }?.let { pack.id to it.second } }
        val toFind = shelf.play(game)?.book?.finds.orEmpty()
        val due = dueToday(tasks, zone())
        return TodayView(
            strikes = rows.filter { row -> row.hits.any { it.run != DEAD_RUN } }.map { strikeLine(it, notes, tasks, shelf.wording) },
            toNextEmber = SagaEngine.tasksToNextEmber(count, day?.let { embersOf(it) } ?: 0),
            toFind = if (find != null || toFind.isEmpty()) null else (SagaEngine.FIND_AT - count).coerceAtLeast(1),
            find = find?.let { (pack, id) -> shelf.shown[pack]?.finds?.firstOrNull { it.id == id }?.view() },
            findPack = find?.first.orEmpty(),
            dailiesLeft = if (due.isEmpty()) null else due.count { !it.done },
            fullLantern = rows.any { it.task.isEmpty() },
        )
    }

    private fun FindInfo.view() = FindView(text, picture)

    /** [today] with the one who brings the finds of this story, if the hero has met him. */
    private fun withFinder(today: TodayView, play: Play): TodayView {
        val book = play.shown
        val stage = roadId(play)?.let(play.book::stageOf) ?: play.book.stages.lastOrNull() ?: return today
        val finder = book.finder ?: return today
        if (today.find == null || today.findPack != play.pack.id) return today
        if (!SagaRules.finder(play.book, play.story.memories, stage.number)) return today
        return today.copy(
            finder = finder.picture?.let { PictureView(it, finder.pictureAlt.orEmpty()) },
            finderLine = SagaContent.fill(finder.line, play.shownWords),
        )
    }

    /** For a story with a page for it. */
    private fun summary(game: LanternGame, play: Play): SagaSummary? {
        if (play.book.scenes.none { it.show == Scene.CHRONICLE }) return null
        val saved = play.story.words.map { it.first }.toSet()
        fun word(key: String) = play.shownWords[key]?.takeIf { key in saved && it.isNotBlank() }
        val played = SagaRules.played(game.strikes, play.pack.id, play.story.run)
        return SagaSummary(
            days = played.days,
            tasks = played.tasks,
            fallen = play.story.shades.count { it.fellBy != null },
            title = SagaRules.title(play.shown, play.story.choices.map { it.scene to it.choice }),
            kept = play.shown.kept.map { KeptRow(it.label, it.words.mapNotNull(::word)) }.filter { it.words.isNotEmpty() },
        )
    }

    /** The strikes for all stories; hits without a story are left out. */
    private fun strikeLine(row: LanternRow, notes: List<TodayNote>, tasks: List<TaskEntity>, lang: String): StrikeLine {
        val task = row.task
        val note = notes.firstOrNull { it.day == row.day && it.task == task }
        val typed = tasks.firstOrNull { it.id == task }?.title
        val title = note?.title ?: if (task.isEmpty()) FULL_LANTERN_TITLE else typed ?: NO_TITLE
        val names = note?.names.orEmpty().mapNotNullTo(LinkedHashSet()) { StrikeNote.of(it) }
        val shown = if (title == typed) title else PackLang.taskTitle(title, lang)
        return StrikeLine(shown, row.hits.filter { it.run != DEAD_RUN }.sumOf { it.strikes }.toInt(), names)
    }

    private fun linkMap(links: List<LanternLink>): Map<String, String> =
        links.filter { it.virtue.isNotEmpty() }.associate { it.key to it.virtue }

    private fun heroLook(game: LanternGame, books: Map<String, SagaBook>) =
        HeroLook(game.heroClass.id.ifEmpty { null }, LanternGear.worn(game, books), LanternGear.looks(game))

    /** [books] as shown, [english] for the words of a Shade's name. */
    private fun gearView(game: LanternGame, books: Map<String, SagaBook>, english: Map<String, SagaBook>, gold: Double): GearView {
        val worn = LanternGear.worn(game, books)
        val owned = LanternGear.owned(game, books)
            .map { OwnedGear(it.pack, it.info, it.row, worn = worn[it.info.slot]?.ref == it.ref) }
        return GearView(
            hero = heroLook(game, books),
            bonus = Virtue.entries.associateWith { LanternGear.bonus(game, books, it.id) },
            waiting = LanternGear.waiting(game, books)?.let {
                val book = books.getValue(it.pack)
                val shade = book.shade(it.stage.toInt())?.name ?: NO_SHADE
                val words = shownWordsOf(english.getValue(it.pack), book, game.pack(it.pack)?.story)
                GearPick(it.pack, it.stage, SagaContent.fill(shade, words), it.offer)
            },
            owned = LanternGear.SLOTS.associateWith { slot -> owned.filter { it.info.slot == slot } }.filterValues { it.isNotEmpty() },
            shop = game.packs.flatMap { pack -> LanternGear.shop(game, books, pack.id).map { ShopGear(pack.id, it) } },
            gold = gold,
        )
    }

    private fun buildView(
        stored: Stored,
        shelf: Shelf,
        tasks: List<TaskEntity>,
        gold: Double,
        rewards: List<String> = emptyList(),
    ): SagaView {
        if (stored.broken) return SagaView(ready = true, broken = true, newer = stored.ofNewerApp)
        // Before the first collectEmbers there is no game: show the start, with no embers.
        val game = stored.game ?: newGame(0, "UTC", deviceId, "")
        val play = shelf.play(game)
        val hero = hero(game, play)
        val titles = tasks.associate { it.id to it.title }
        val classVirtue = classVirtue(game, play)
        val fed = game.days.filter { it.day >= game.startDay }.flatMap { it.tasks }
            .groupBy { Virtue.of(it.second) ?: classVirtue }
        val frame = SagaView(
            ready = true,
            newer = stored.local.newer,
            pack = game.activePack()?.id.orEmpty(),
            title = game.activePack()?.name?.title.orEmpty(),
            embers = if (stored.game == null) 0 else balance(game).toInt(),
            classId = hero.cls,
            virtues = hero.virtues,
            next = NextStep.None(shelf.why(game)),
            tagLinks = linkMap(game.links),
            today = todayView(game, shelf, stored.notes, tasks),
            tasks = tasks.filter { it.type in VOW_TYPES }.map { TaskRef(it.id, it.title, it.type, it.canStrike()) },
            taskLinks = linkMap(game.taskLinks),
            virtueProgress = Virtue.entries.associateWith { fed[it].orEmpty().size % SagaEngine.CREDITS_PER_VIRTUE_POINT },
            fedBy = Virtue.entries.associateWith { v ->
                fed[v].orEmpty().groupingBy { it.first }.eachCount().entries.sortedByDescending { it.value }
                    .mapNotNull { titles[it.key] }.take(FED_BY_SHOWN)
            },
            gear = gearView(game, shelf.shown, shelf.books, gold),
            rewards = rewards,
            helpers = SagaRules.helpers(
                game.strikes.map { row -> row.task to row.hits.filter { it.run != DEAD_RUN }.sumOf { it.strikes } }, titles,
            ),
        )
        return if (play == null) frame else withStory(frame, game, play, shelf.books, hero, tasks, shelf.lang(play.pack.id))
    }

    /** [frame] with what belongs to the active story. */
    private fun withStory(
        frame: SagaView,
        game: LanternGame,
        play: Play,
        books: Map<String, SagaBook>,
        hero: HeroFacts,
        tasks: List<TaskEntity>,
        lang: String,
    ): SagaView {
        val story = play.story
        // Ids, order and numbers are those of the English book; only the texts differ.
        val book = play.shown
        val words = play.shownWords
        val done = SagaRules.played(game.strikes, play.pack.id, story.run).tasks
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

        val open = openScene(play)?.let { book.scene(it.id) }?.let { raw ->
            val scene = raw.copy(title = fillText(raw.title), text = fillText(raw.text), choices = raw.choices.map(::fillChoice))
            val result = if (story.open?.answered != true) null else {
                val r = story.choices.lastOrNull { it.scene == raw.id }
                val choice = scene.choices.firstOrNull { it.id == r?.choice }
                val tier = Tier.of(r?.tier)
                // Another version of the story may not have this result any more: an empty one, so the player can go on.
                val outcome = choice?.let { outcomeOf(it, tier) } ?: Outcome("")
                if (r == null) SceneResult("", "", outcome) else SceneResult(
                    r.choice, choice?.text.orEmpty(), outcome, tier,
                    r.dice?.first?.toInt() ?: 0, r.dice?.second?.toInt() ?: 0, r.bonus.toInt(), r.target.toInt(), r.skill, r.ally,
                )
            }
            val ward = SagaRules.ward(play.book, raw.id, story.words.toMap())
            OpenScene(
                scene = scene,
                also = SagaRules.also(raw, hero).map(::fillText),
                choices = scene.choices.map { c ->
                    val roll = c.roll
                    val gear = if (roll == null) 0 else LanternGear.bonus(game, books, roll.virtue)
                    val bonus = if (roll == null) 0 else virtueValue(hero, roll.virtue) + gear + ward
                    ChoiceView(
                        choice = c,
                        locked = !SagaEngine.meets(c.requires, hero),
                        bonus = bonus,
                        gear = gear,
                        ward = if (roll == null) 0 else ward,
                        odds = roll?.let { SagaEngine.odds(it.target, bonus) },
                        oddsWithSkill = roll?.let { SagaEngine.odds(it.target, bonus + SagaEngine.SKILL_BONUS) },
                    )
                },
                result = result,
                skillReady = result == null && skillReady(game, play),
                ally = if (result != null) null else allyOf(game, play, tasks),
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

        val next = nextStep(game, play)
        return frame.copy(
            lang = lang,
            book = book,
            memories = story.memories,
            items = story.items,
            words = words,
            scene = open,
            next = if (next !is NextStep.Road) next else
                next.copy(stage = book.stages.firstOrNull { it.number == next.stage.number } ?: next.stage),
            chronicle = chronicle,
            walked = roadIndex(play),
            roadLength = book.road.size,
            shade = shadeOf(play)?.let { shade ->
                book.shade(shade.stage.toInt())?.let { shadeView(it, shade, game, play, tasks, lang) }
            },
            fallen = story.shades.filter { it.fellBy != null }.mapNotNull { row ->
                book.shade(row.stage.toInt())?.let {
                    val picture = it.fallPicture?.let { name -> PictureView(name, it.fallPictureAlt.orEmpty()) }
                    FallenShade(fillText(it.name), shadeText(it, row, words, lang), picture)
                }
            },
            finds = play.pack.finds.asReversed().map { it.second }.distinct()
                .mapNotNull { id -> book.finds.firstOrNull { it.id == id }?.view() },
            today = withFinder(frame.today, play),
            doneTasks = done,
            village = book.progress.getOrNull(SagaRules.progress(play.book, done))?.let { PictureView(it.picture, it.pictureAlt) },
            summary = summary(game, play),
        )
    }

    companion object {
        /** The Lantern Road from the app's own files. Not on the main thread. */
        fun ownBook(context: Context): SagaBook {
            val assets = context.assets
            val names = assets.list(SagaContent.DIR).orEmpty().filter { it.endsWith(".json") }.sorted()
            check(names.isNotEmpty()) { "no story files in ${SagaContent.DIR}" }
            return SagaContent.load(
                names.map { name -> assets.open("${SagaContent.DIR}/$name").use { it.bufferedReader().readText() } },
            )
        }

        /** The other languages of The Lantern Road. A damaged or incomplete file is left out: English. */
        private fun ownTexts(context: Context, english: SagaBook): Map<String, Map<String, String>> {
            val assets = context.assets
            val others = assets.list(SagaContent.ROOT).orEmpty().filter { PackLang.isFile("$it/text.json") }
            return others.mapNotNull { lang ->
                val bytes = try {
                    assets.open("${SagaContent.ROOT}/$lang/text.json").use { it.readBytes() }
                } catch (e: java.io.FileNotFoundException) {
                    return@mapNotNull null
                }
                PackLang.checked(StrictJson.parse(bytes), english, null)?.let { lang to it }
            }.toMap()
        }

        /** The Lantern Road with its languages. Not on the main thread. */
        fun ownPack(context: Context): PackBook {
            val book = ownBook(context)
            return PackBook(book, LANTERN_CONTENT, ownTexts(context, book))
        }

        /** Opens the game's database. Not on the main thread. */
        fun open(
            context: Context,
            core: RpgRepository,
            deviceId: suspend () -> String = { "" },
            connected: () -> Boolean = { false },
            packs: PackBooks = ownBook(context).let { OwnBook(it, ownTexts(context, it)) },
        ): SagaRepository =
            SagaRepository(
                LanternDatabase.getDatabase(context), core, packs, deviceIdNow = deviceId,
                speak = SagaPrefs.forApp(context).language, connected = connected,
            )

        private const val SAVE_FORMAT = "lantern-road-save"
        private const val SAVE_VERSION = 3
        private const val FULL_LANTERN_TITLE = "Every daily of the day"
        private const val NO_TITLE = "A task"
        private const val NO_SHADE = "The Shade"
        private const val FED_BY_SHOWN = 3
        private const val MAX_STRIKE = 20
        /** The run of hits that struck for no story. */
        private const val DEAD_RUN = -1L
        private const val MAX_HEALTH = 1_000
        private val VOW_TYPES = setOf("habit", "daily")
        private const val KIND_PROLOGUE = "prologue"
        private const val KIND_COMEBACK = "comeback"
        private const val KIND_WELCOME = "welcomeBack"
        private const val KIND_ROAD = "road"
        private val KINDS = setOf(KIND_PROLOGUE, KIND_COMEBACK, KIND_WELCOME, KIND_ROAD)
    }
}
