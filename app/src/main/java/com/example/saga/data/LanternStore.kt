package com.example.saga.data

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.withTransaction
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternGameV1
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.MAX_HITS
import com.example.saga.shared.canon
import com.example.saga.shared.canonValue
import com.example.saga.shared.parseLantern
import com.example.saga.shared.sorted
import com.example.saga.shared.started
import com.example.saga.shared.strictJson
import com.example.saga.shared.toJson
import com.example.saga.shared.up
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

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

/** Only a started game is uploaded and exported. */
val LanternGame.started: Boolean
    get() = started(this)

/** The game in the database. The caller holds the lock for writes. */
class LanternStore(private val db: LanternDatabase) {
    private val dao = db.dao()

    suspend fun read(): Stored = try {
        readNow()
    } catch (e: SQLiteDatabaseCorruptException) {
        // The damaged file is out of the way now, see DamagedFileFactory.
        readNow()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        // Damage found in the middle of a read: Room ends its transaction on the new database, which has none.
        readNow()
    }

    private suspend fun readNow(): Stored = db.withTransaction {
        val head = dao.head()
        val game = head?.let { gameOf(it.text, dao.days(), dao.dayTasks(), dao.strikes()) }
        Stored(
            game = game,
            local = dao.local()?.toLocal() ?: LanternLocal(),
            notes = dao.notes().map { it.toNote() },
            broken = head != null && game == null,
            ofNewerApp = head != null && game == null && isOfNewerApp(head.text),
        )
    }

    /**
     * The safety copy of a game that can't be read: the head text, then in a second line every
     * day and strike that can still be read. Null without a game.
     */
    suspend fun rawText(): String? = db.withTransaction {
        val head = dao.head() ?: return@withTransaction null
        rawOf(
            head.text,
            "days" to readable { dao.days().map { it.cells() } },
            "tasks" to readable { dao.dayTasks().map { it.cells() } },
            "strikes" to readable { dao.strikes().map { listOf(it.day, it.task, strictJson(it.hits) ?: it.hits) } },
        )
    }

    /** A table that can't be read is left out of the copy. */
    private suspend fun readable(rows: suspend () -> List<List<Any>>): List<List<Any>> =
        runCatching { rows() }.getOrDefault(emptyList())

    fun watch(): Flow<Stored> = db.invalidationTracker
        .createFlow("game_head", "game_day", "game_day_task", "game_strike", "game_local", "strike_note")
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

    private suspend fun writeGame(old: LanternGame?, new: LanternGame?) {
        val head = new?.let { headText(it) }
        if (head != old?.let { headText(it) }) {
            if (head == null) dao.clearHead() else dao.putHead(GameHeadEntity(text = head))
        }
        writeRows(old.dayRows(), new.dayRows(), { it.day }, dao::deleteDays, dao::putDays)
        writeRows(old.dayTaskRows(), new.dayTaskRows(), { it.day to it.task }, dao::deleteDayTasks, dao::putDayTasks)
        writeRows(old.strikeRows(), new.strikeRows(), { it.day to it.task }, dao::deleteStrikes, dao::putStrikes)
    }

    private suspend fun clearGame() {
        dao.clearHead()
        dao.clearDays()
        dao.clearDayTasks()
        dao.clearStrikes()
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

internal fun headText(game: LanternGame): String = canon(game.copy(days = emptyList(), strikes = emptyList()))

/** Null when the head or one row of strikes can't be read: a game is never shown without a part of it. */
internal fun gameOf(
    head: String,
    days: List<GameDayEntity>,
    tasks: List<GameDayTaskEntity>,
    strikes: List<GameStrikeEntity>,
): LanternGame? {
    val game = (parseLantern(head) as? LanternParse.Ok)?.game ?: return null
    val tasksOf = tasks.groupBy { it.day }
    return game.copy(
        days = days.map { d -> LanternDay(d.day, d.back, tasksOf[d.day].orEmpty().map { it.task to it.virtue }) },
        strikes = strikes.map { LanternRow(it.day, it.task, hitsOf(it.hits) ?: return null) },
    ).sorted()
}

private fun hitsText(hits: List<LanternHit>): String = canonValue(
    JsonArray(hits.map { JsonArray(listOf(JsonPrimitive(it.strikes), JsonPrimitive(it.target), JsonPrimitive(it.run))) }),
)

private fun hitsOf(text: String): List<LanternHit>? {
    val list = (strictJson(text) as? JsonArray)?.takeIf { it.size <= MAX_HITS } ?: return null
    return list.map { e ->
        val hit = (e as? JsonArray)?.takeIf { it.size == 3 }?.map { it as? JsonPrimitive ?: return null } ?: return null
        val strikes = hit[0].takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 }
        val run = hit[2].takeIf { !it.isString }?.longOrNull?.takeIf { it >= -1 }
        if (strikes == null || run == null || !hit[1].isString) return null
        LanternHit(strikes, hit[1].content, run)
    }
}

/** The migration may have put the old rows in a second line, see [rawOf]. */
internal fun isOfNewerApp(head: String): Boolean =
    parseLantern(head) == LanternParse.Newer || parseLantern(head.substringBeforeLast('\n')) == LanternParse.Newer

/** [head], then in a second line the [tables] that have rows and are not in the head already. */
internal fun rawOf(head: String, vararg tables: Pair<String, List<List<Any>>>): String {
    val rows = tables.filter { it.second.isNotEmpty() }
        .associate { (name, list) -> name to table(list) }
        .filter { (name, list) -> "\"$name\":$list" !in head }
    return if (rows.isEmpty()) head else head + "\n" + JsonObject(rows)
}

private fun cell(value: Any): JsonElement = when (value) {
    is JsonElement -> value
    is Number -> JsonPrimitive(value)
    else -> JsonPrimitive(value.toString())
}

internal fun GameDayEntity.cells(): List<Any> = listOf(day, if (back) 1 else 0)

internal fun GameDayTaskEntity.cells(): List<Any> = listOf(day, task, virtue)

internal fun LanternGame?.dayRows() = this?.days.orEmpty().map { GameDayEntity(it.day, it.back) }

internal fun LanternGame?.dayTaskRows() =
    this?.days.orEmpty().flatMap { d -> d.tasks.map { GameDayTaskEntity(d.day, it.first, it.second) } }

internal fun LanternGame?.strikeRows() = this?.strikes.orEmpty().map { GameStrikeEntity(it.day, it.task, hitsText(it.hits)) }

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

// ------------------------------------------------------------ database version 3, only for the migrations

/** The tables that change. A strike = day, task, stage, strikes, taps; a find = day, id. */
internal class RowsV1(
    val days: List<GameDayEntity>,
    val tasks: List<GameDayTaskEntity>,
    val strikes: List<List<Any>>,
    val finds: List<List<Any>>,
)

/** What version 4 stores for the game of version 3. Days and their tasks stay as they are. */
internal class Upgraded(val head: String, val strikes: List<GameStrikeEntity>)

/** A game that can't be read, before or after, stays broken: its head then holds the old text and all rows. */
internal fun upgrade(head: String, rows: RowsV1): Upgraded {
    val game = gameOfV1(head, rows)
    if (game != null) {
        val new = Upgraded(headText(game), game.strikeRows())
        val back = gameOf(new.head, rows.days, rows.tasks, new.strikes)
        if (back != null && canon(back) == canon(game)) return new
    }
    val raw = rawOf(
        head,
        "days" to rows.days.map { it.cells() },
        "tasks" to rows.tasks.map { it.cells() },
        "strikes" to rows.strikes,
        "finds" to rows.finds,
    )
    return Upgraded(raw, emptyList())
}

/** Head and rows as one text of version 1, read as any other game of version 1. */
private fun gameOfV1(head: String, rows: RowsV1): LanternGame? {
    if (parseLantern(head) !is LanternParse.Ok) return null
    val text = strictJson(head) as? JsonObject ?: return null
    // Version 3 of the database held only games of version 1.
    if ((text["v"] as? JsonPrimitive)?.content?.toDoubleOrNull() != 1.0) return null
    val tasksOf = rows.tasks.groupBy { it.day }
    val days = rows.days.map { d -> d.cells().plusElement(table(tasksOf[d.day].orEmpty().map { listOf(it.task, it.virtue) })) }
    val whole = JsonObject(text + mapOf("days" to table(days), "strikes" to table(rows.strikes), "finds" to table(rows.finds)))
    return (parseLantern(whole) as? LanternParse.Ok)?.game
}

private fun table(rows: List<List<Any>>) = JsonArray(rows.map { row -> JsonArray(row.map(::cell)) })

/** The head text of version 3 for a game of the tables before it, which knew no gear, hero or rebirth. */
internal fun headTextV1(game: LanternGameV1): String {
    val v2 = toJson(up(game.copy(days = emptyList(), strikes = emptyList(), finds = emptyList())))
    val story = v2.getValue("packs").jsonArray[0].jsonArray[1].jsonObject.getValue("story").jsonObject
    val storyV1 = story - setOf("epoch", "run", "content", "burnt") + ("classId" to JsonPrimitive(game.story.classId))
    return canonValue(
        JsonObject(
            v2 - setOf("class", "active", "packs") + mapOf(
                "v" to JsonPrimitive(1),
                "content" to JsonPrimitive(game.content),
                "finds" to JsonArray(emptyList()),
                "story" to JsonObject(storyV1),
            ),
        ),
    )
}
