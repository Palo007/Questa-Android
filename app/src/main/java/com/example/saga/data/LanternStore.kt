package com.example.saga.data

import androidx.room.withTransaction
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.canon
import com.example.saga.shared.parseLantern
import com.example.saga.shared.sorted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Notes of this device only: never synced, never in backups. */
data class LanternLocal(
    /** gameId of the file last synced. */
    val known: String? = null,
    val pending: String? = null,
    val linkNo: Long = 0,
    val playSeq: Long = 0,
    val sentSeq: Long = 0,
    val continued: Boolean = false,
    val newer: Boolean = false,
    val lastError: String? = null,
    val badRev: String? = null,
    val deathNoted: Boolean = false,
    /** Seed of the open comeback scene and the time of its fall. */
    val comebackOpen: Pair<String, Long>? = null,
    /** `yyyymmdd`; 0 = none. */
    val pausedFrom: Int = 0,
    val pausedTo: Int = 0,
)

/** What "Today" shows of a task's strikes. */
data class StrikeNote(val day: Int, val task: String, val title: String, val names: List<String>)

/** [broken]: there is a game this app can't read (damaged, or [ofNewerApp]); [game] is null then. */
data class Stored(
    val game: LanternGame? = null,
    val local: LanternLocal = LanternLocal(),
    val notes: List<StrikeNote> = emptyList(),
    val broken: Boolean = false,
    val ofNewerApp: Boolean = false,
)

/** Only a started game is uploaded and exported. Gear can be bought before the story begins. */
val LanternGame.started: Boolean
    get() = story.prologueWalked > 0 || story.open != null || gear.isNotEmpty() || hero.isNotEmpty()

/** The game in the database. The caller holds the lock for writes. */
class LanternStore(private val db: LanternDatabase) {
    private val dao = db.dao()

    suspend fun read(): Stored = db.withTransaction {
        val head = dao.head()
        val game = head?.let { readGame(it.text) }
        Stored(
            game = game,
            local = dao.local()?.toLocal() ?: LanternLocal(),
            notes = dao.notes().map { it.toNote() },
            broken = head != null && game == null,
            ofNewerApp = head != null && game == null && parseLantern(head.text) == LanternParse.Newer,
        )
    }

    /**
     * The safety copy of a game that can't be read: the head text, then in a second line every
     * day, strike and find that can still be read. Null without a game.
     */
    suspend fun rawText(): String? = db.withTransaction {
        val head = dao.head() ?: return@withTransaction null
        val rows = linkedMapOf(
            "days" to readable { dao.days().map { listOf(it.day, if (it.back) 1 else 0) } },
            "tasks" to readable { dao.dayTasks().map { listOf(it.day, it.task, it.virtue) } },
            "strikes" to readable { dao.strikes().map { listOf(it.day, it.task, it.stage, it.strikes, it.taps) } },
            "finds" to readable { dao.finds().map { listOf(it.day, it.find) } },
        ).filterValues { it.isNotEmpty() }
        if (rows.isEmpty()) return@withTransaction head.text
        val json = JsonObject(rows.mapValues { (_, list) ->
            JsonArray(list.map { row -> JsonArray(row.map { if (it is Number) JsonPrimitive(it) else JsonPrimitive(it.toString()) }) })
        })
        head.text + "\n" + json
    }

    /** A table that can't be read is left out of the copy. */
    private suspend fun readable(rows: suspend () -> List<List<Any>>): List<List<Any>> =
        runCatching { rows() }.getOrDefault(emptyList())

    fun watch(): Flow<Stored> = db.invalidationTracker
        .createFlow("game_head", "game_day", "game_day_task", "game_strike", "game_find", "game_local", "strike_note")
        .conflate()
        .map { read() }

    /** Writes what differs between [old], as read before, and [new]. */
    suspend fun write(old: Stored, new: Stored, replaceBroken: Boolean = false) {
        require(!old.broken || replaceBroken || new.game == null) { "The stored game can't be read and must not be overwritten" }
        db.withTransaction {
            if (old.broken && replaceBroken) clearGame()
            if (!old.broken || replaceBroken) writeGame(old.game, new.game)
            if (old.local != new.local) dao.putLocal(new.local.toEntity())
            writeRows(
                old.notes.map { it.toEntity() }, new.notes.map { it.toEntity() },
                { it.day to it.task }, dao::deleteNotes, dao::putNotes,
            )
        }
    }

    suspend fun clear() = db.withTransaction {
        clearGame()
        dao.clearLocal()
        dao.clearNotes()
    }

    private suspend fun readGame(text: String): LanternGame? {
        val head = (parseLantern(text) as? LanternParse.Ok)?.game ?: return null
        val tasks = dao.dayTasks().groupBy { it.day }
        return head.copy(
            days = dao.days().map { d -> LanternDay(d.day, d.back, tasks[d.day].orEmpty().map { it.task to it.virtue }) },
            strikes = dao.strikes().map { LanternRow(it.day, it.task, it.stage, it.strikes, it.taps) },
            finds = dao.finds().map { it.day to it.find },
        ).sorted()
    }

    private suspend fun writeGame(old: LanternGame?, new: LanternGame?) {
        val head = new?.let { headText(it) }
        if (head != old?.let { headText(it) }) {
            if (head == null) dao.clearHead() else dao.putHead(GameHeadEntity(text = head))
        }
        writeRows(old.dayRows(), new.dayRows(), { it.day }, dao::deleteDays, dao::putDays)
        writeRows(old.dayTaskRows(), new.dayTaskRows(), { it.day to it.task }, dao::deleteDayTasks, dao::putDayTasks)
        writeRows(old.strikeRows(), new.strikeRows(), { Triple(it.day, it.task, it.stage) }, dao::deleteStrikes, dao::putStrikes)
        writeRows(old.findRows(), new.findRows(), { it.day }, dao::deleteFinds, dao::putFinds)
    }

    private suspend fun clearGame() {
        dao.clearHead()
        dao.clearDays()
        dao.clearDayTasks()
        dao.clearStrikes()
        dao.clearFinds()
    }

    private suspend fun <E, K> writeRows(
        old: List<E>,
        new: List<E>,
        key: (E) -> K,
        delete: suspend (List<E>) -> Unit,
        put: suspend (List<E>) -> Unit,
    ) {
        val before = old.associateBy(key)
        val kept = new.mapTo(HashSet()) { key(it) }
        val gone = old.filter { key(it) !in kept }
        val changed = new.filter { before[key(it)] != it }
        if (gone.isNotEmpty()) delete(gone)
        if (changed.isNotEmpty()) put(changed)
    }
}

// ------------------------------------------------------------ rows (also for the migration)

internal fun headText(game: LanternGame): String =
    canon(game.copy(days = emptyList(), strikes = emptyList(), finds = emptyList()))

internal fun LanternGame?.dayRows() = this?.days.orEmpty().map { GameDayEntity(it.day, it.back) }

internal fun LanternGame?.dayTaskRows() =
    this?.days.orEmpty().flatMap { d -> d.tasks.map { GameDayTaskEntity(d.day, it.first, it.second) } }

internal fun LanternGame?.strikeRows() =
    this?.strikes.orEmpty().map { GameStrikeEntity(it.day, it.task, it.stage, it.strikes, it.taps) }

internal fun LanternGame?.findRows() = this?.finds.orEmpty().map { GameFindEntity(it.first, it.second) }

internal fun LanternLocal.toEntity() = GameLocalEntity(
    known = known, pending = pending, linkNo = linkNo, playSeq = playSeq, sentSeq = sentSeq, continued = continued,
    newer = newer, lastError = lastError, badRev = badRev, deathNoted = deathNoted,
    comebackSeed = comebackOpen?.first, comebackAt = comebackOpen?.second ?: 0,
    pausedFrom = pausedFrom, pausedTo = pausedTo,
)

private fun GameLocalEntity.toLocal() = LanternLocal(
    known = known, pending = pending, linkNo = linkNo, playSeq = playSeq, sentSeq = sentSeq, continued = continued,
    newer = newer, lastError = lastError, badRev = badRev, deathNoted = deathNoted,
    comebackOpen = comebackSeed?.let { it to comebackAt },
    pausedFrom = pausedFrom, pausedTo = pausedTo,
)

internal fun StrikeNote.toEntity() = StrikeNoteEntity(day, task, title, Json.encodeToString(names))

private fun StrikeNoteEntity.toNote() =
    StrikeNote(day, task, title, runCatching { Json.decodeFromString<List<String>>(names) }.getOrDefault(emptyList()))
