package com.example.data.sync

import com.example.QuestaApplication
import com.example.saga.SagaPrefs
import com.example.saga.SagaRepository
import com.example.saga.SagaWrites
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.started
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternLegacy
import com.example.saga.shared.LanternParse
import com.example.saga.shared.canon
import com.example.saga.shared.parseLantern
import com.example.saga.shared.progress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The own game as backups see it. */
sealed interface GameRead {
    data object None : GameRead
    class Ok(val game: LanternGame) : GameRead
    class Unreadable(val reason: String, val newer: Boolean = false) : GameRead
}

/** What backup, import and reset need of The Lantern Road. */
interface LanternBackup {
    /** Only a started game is [GameRead.Ok]. */
    suspend fun read(): GameRead

    /** Merge or Replace with a game from a file, then count it and give the class to the character. False = not stored. */
    suspend fun import(game: LanternGame, merge: Boolean): Boolean

    suspend fun wipe()

    /** "stage 2, 7 scenes"; without the story files only the scenes. */
    suspend fun where(game: LanternGame): String = scenes(game.story.walked)

    fun scenes(walked: Long): String = "$walked" + if (walked == 1L) " scene" else " scenes"
}

/** Where there is no game (tests, importers that never see one). */
object NoLanternBackup : LanternBackup {
    override suspend fun read(): GameRead = GameRead.None
    override suspend fun import(game: LanternGame, merge: Boolean) = false
    override suspend fun wipe() = Unit
}

fun gameTrouble(read: GameRead.Unreadable): String = "The Lantern Road could not be read: ${read.reason}."

/** The game of an import file: taken out of the data before anything else sees it. */
class LanternPart(val game: LanternGame? = null, val problem: String? = null)

internal fun skipped(newer: Boolean) = "The Lantern Road in this file " +
    (if (newer) "needs a newer Questa" else "is damaged") + " and was skipped."

fun lanternPart(value: JsonElement?): LanternPart {
    if (value == null || value is JsonNull) return LanternPart()
    return when (val parsed = parseLantern(value)) {
        is LanternParse.Ok -> LanternPart(parsed.game)
        LanternParse.Newer -> LanternPart(problem = skipped(newer = true))
        LanternParse.Damaged -> LanternPart(problem = skipped(newer = false))
    }
}

/** The import dialog's line about both games, and whether the game's box starts unticked. */
suspend fun LanternBackup.preview(game: LanternGame): Pair<String, Boolean> {
    val read = read()
    val own = (read as? GameRead.Ok)?.game
    val newer = (read as? GameRead.Unreadable)?.newer
    val here = when {
        newer != null -> "Here: " + (if (newer) "a game from a newer Questa" else "a damaged game") +
            ". It will be replaced; a safety copy is kept. "
        own != null -> "Here: ${where(own)}. "
        else -> ""
    }
    return (here + "In the file: ${where(game)}.") to (newer == true || (own != null && progress(own, game) > 0))
}

/** An old "lantern-road-save" file; null when [file] is none. */
fun oldSavePart(file: JsonObject, zone: String, now: Long, dev: String, gameId: String): LanternPart? {
    if ((file["format"] as? JsonPrimitive)?.content != "lantern-road-save") return null
    val version = (file["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
    if (version > 3) return LanternPart(problem = skipped(newer = true))
    if (version == 3) return lanternPart(file["game"]).takeIf { it.game != null || it.problem != null }
        ?: LanternPart(problem = skipped(newer = false))
    // The result goes through the parser once more: it refuses what a game may not hold.
    val game = runCatching { LanternLegacy.toGame(file.toString(), zone, now, dev, gameId) }.getOrNull()
    val checked = game?.let { (parseLantern(canon(it)) as? LanternParse.Ok)?.game }
    return if (checked != null) LanternPart(checked) else LanternPart(problem = skipped(newer = false))
}

/** [LanternBackup] on the game's database. */
class StoredLanternBackup(
    private val db: LanternDatabase,
    private val saga: suspend () -> SagaRepository,
    private val connected: suspend () -> Boolean,
    /** The switch in Settings: while off nothing is counted. */
    private val gameOn: () -> Boolean,
    /** Gets the own game before it is replaced: a save file, or the raw text when it is damaged. When it throws, nothing is replaced. */
    private val keepCopy: suspend (text: String, damaged: Boolean) -> Unit,
    /** Asks for a sync with the usual delay; called only while connected. */
    private val askSync: () -> Unit = {},
) : LanternBackup {
    private val store = LanternStore(db)

    override suspend fun read(): GameRead {
        val held = try {
            store.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return GameRead.Unreadable(e.message ?: e.toString())
        }
        if (held.broken) {
            val why = if (held.ofNewerApp) "it needs a newer Questa" else "the stored game is damaged"
            return GameRead.Unreadable(why, held.ofNewerApp)
        }
        return held.game?.takeIf { it.started }?.let { GameRead.Ok(it) } ?: GameRead.None
    }

    /** The same way as loading a save file: [SagaRepository.importSave] merges or replaces and gives the class. */
    override suspend fun import(game: LanternGame, merge: Boolean): Boolean {
        val repo = saga()
        val stored = repo.importSave(
            repo.saveText(game), merge,
            keepDamaged = { keepCopy(it, true) }, keep = { keepCopy(it, false) },
        )
        if (!stored) return false
        // The game is stored: a failure from here on is not a failed import.
        afterwards("counting the finished tasks") { if (gameOn()) repo.collectEmbers() }
        afterwards("asking for a sync") { if (connected()) askSync() }
        return true
    }

    private suspend fun afterwards(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LanternRoad", "$what after an import failed", e)
        }
    }

    override suspend fun wipe() {
        try {
            withContext(Dispatchers.IO) { SagaWrites.wipe(db) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("The Lantern Road could not be erased on this device. Restart the app and reset again.", e)
        }
    }

    override suspend fun where(game: LanternGame): String {
        val book = try {
            saga().book
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        var left = game.story.walked
        var stage: Int? = null
        for (s in book?.stages.orEmpty()) {
            stage = s.number
            if (left < s.scenes.size) break
            left -= s.scenes.size
        }
        return (stage?.let { "stage $it, " } ?: "") + scenes(game.story.walked)
    }

    companion object {
        fun forApp(app: QuestaApplication): StoredLanternBackup {
            return StoredLanternBackup(
                LanternDatabase.getDatabase(app),
                saga = { app.saga.get() },
                connected = { app.syncDataStore.isDropboxEnabled.first() },
                gameOn = { SagaPrefs.forApp(app).enabled.value },
                keepCopy = { text, damaged -> app.keepGameCopy(text, damaged) },
                askSync = { app.gamePlayed() },
            )
        }
    }
}
