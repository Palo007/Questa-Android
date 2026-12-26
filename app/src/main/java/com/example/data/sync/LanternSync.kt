package com.example.data.sync

import com.example.data.boot.BootGate
import com.example.data.sync.auth.InterlockRefused
import com.example.saga.SagaRepository
import com.example.saga.SagaWrites
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.data.started
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternParse
import com.example.saga.shared.MergeMode
import com.example.saga.shared.canon
import com.example.saga.shared.hasRawControl
import com.example.saga.shared.merge
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.raise
import com.example.saga.shared.same
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

class LanternFile(val text: String, val rev: String)

/**
 * The mark "game link to clear". The write that changes or clears the login also stores it, so the
 * unlink is not lost when the app dies right after.
 */
interface LinkMarks {
    suspend fun unlinkMark(): String?

    /** Removes [mark]; a newer one stays. */
    suspend fun clearUnlinkMark(mark: String)
}

/** Does the unlink for every new mark, for as long as [marks] emits. A failing one is left to the next sync step. */
internal suspend fun collectUnlinks(marks: Flow<String>, unlink: suspend () -> Unit) = marks.collect {
    try {
        unlink()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("Questa.game", "unlink", e)
    }
}

/** The game's files in Dropbox. Every call throws when it fails. */
interface LanternFiles {
    /** Null = no such file. */
    suspend fun download(path: String): LanternFile?

    /** [rev] null = there must be no file yet. False = another device was faster. */
    suspend fun upload(path: String, text: String, rev: String?): Boolean

    suspend fun put(path: String, text: String)
}

class DropboxLanternFiles(private val token: String) : LanternFiles {
    override suspend fun download(path: String): LanternFile? = when (val r = DropboxService.downloadFile(token, path)) {
        is RawDownloadResult.Ok -> LanternFile(r.body, r.rev)
        RawDownloadResult.NotFound -> null
        is RawDownloadResult.Http -> error(SyncManager.httpErrorText("download failed", r.status, r.summary))
    }

    override suspend fun upload(path: String, text: String, rev: String?): Boolean =
        uploaded(DropboxService.uploadChecked(token, path, text, rev))

    override suspend fun put(path: String, text: String) {
        check(uploaded(DropboxService.uploadOverwrite(token, path, text))) { "upload failed: conflict" }
    }

    private fun uploaded(r: UploadOutcome): Boolean = when (r) {
        is UploadOutcome.Ok -> true
        UploadOutcome.Conflict -> false
        is UploadOutcome.Http -> error(SyncManager.httpErrorText("upload failed", r.status, r.summary))
    }
}

/**
 * Syncs The Lantern Road through one file. The web app does the same in lantern-store.js.
 *
 * The caller holds [SyncLock]. [SagaWrites.lock] is taken inside it, never during a request. No
 * function lets an exception out: errors go to the game's own `lastError`.
 */
class LanternSync(
    private val store: LanternStore,
    private val marks: LinkMarks,
    private val files: (token: String) -> LanternFiles,
    private val deviceId: suspend () -> String,
    /** Null while the game is off: then nothing happens. */
    private val game: suspend () -> SagaRepository?,
    /** Gets the own game before a force pull: a save file, or the raw text when it is damaged. When it throws, nothing is replaced. */
    private val keepCopy: suspend (text: String, damaged: Boolean) -> Unit,
    /** False once the login the token was issued for is gone. */
    private val loggedIn: suspend (token: String) -> Boolean,
    private val now: () -> Long = { BootGate.clock() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** One run. It writes nothing once the link it began with ([linkNo]) is gone or marked to be. */
    private class Job(val files: LanternFiles, val saga: SagaRepository, val linkNo: Long)

    private class LinkLost : Exception()

    private enum class Status { NONE, OK, NEWER, DAMAGED }

    private class Remote(
        val status: Status,
        val game: LanternGame? = null,
        val rev: String? = null,
        val text: String = "",
        val marks: String? = null,
    )

    private class Outgoing(val game: LanternGame, val pending: String?, val playSeq: Long)

    suspend fun step(token: String) = guarded(token) { rounds(it) }

    /**
     * The first contact and a game that is not started take only the normal step. While the game is
     * off, only the wish is noted.
     */
    suspend fun forcePush(token: String) = guarded(token, first = ::notePush) { rounds(it) }

    private suspend fun notePush(linkNo: Long) = change(linkNo) { held ->
        val own = held.game?.takeIf { it.started && held.local.known != null && !held.local.newer } ?: return@change held
        // The game stays as it is; the epoch, raised by the step, makes it win.
        held.copy(game = own.copy(saved = now()), local = held.local.copy(pending = newId()))
    }

    /** The own game becomes what Dropbox has. Without a readable file it stays; the first contact is a normal step. */
    suspend fun forcePull(token: String) = guarded(token) { job ->
        val own = store.read()
        // Never synced: only the normal step. A game that can't be read is still replaced.
        if (own.local.known == null && !own.broken) rounds(job) else pull(job)
    }

    private suspend fun pull(job: Job) {
        val remote = fetch(job)
        noteNewer(job, remote)
        val theirs = remote.game ?: return
        change(job.linkNo, replaceBroken = true) { held ->
            val text = if (held.broken) job.saga.rawText() else held.game?.let { job.saga.saveText(it) }
            text?.let { keepCopy(it, held.broken) }
            val local = held.local.copy(known = theirs.gameId, pending = null, sentSeq = held.local.playSeq, lastError = null)
            job.saga.countAll(held.copy(game = theirs, local = local), fitShade = false)
        }
        SagaWrites.noteReplaced()
    }

    /** Disconnect, another account or app key, reset: the next contact is a first one. */
    private suspend fun forget() {
        val held = store.read()
        val local = held.local.copy(linkNo = held.local.linkNo + 1, known = null, pending = null, newer = false)
        store.write(held, held.copy(local = local))
    }

    /**
     * Does the unlink that a disconnect or another login left to do; needs no login. The mark is read
     * inside the lock, so that a mark another caller just handled does not clear the next link.
     */
    suspend fun unlinkIfMarked() = SagaWrites.lock.withLock {
        marks.unlinkMark()?.let {
            forget()
            marks.clearUnlinkMark(it)
        }
    }

    /** [first] runs also while the game is off. */
    private suspend fun guarded(token: String, first: suspend (linkNo: Long) -> Unit = {}, work: suspend (Job) -> Unit) {
        var linkNo: Long? = null
        try {
            unlinkIfMarked()
            linkNo = store.read().local.linkNo
            // A disconnect may have been handled since the token was taken. A later one changes [linkNo].
            if (!loggedIn(token)) return
            first(linkNo)
            val saga = game() ?: return
            work(Job(files(token), saga, linkNo))
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkLost) {
        } catch (e: Exception) {
            linkNo?.let { noteError(it, e) }
        }
    }

    private suspend fun noteError(linkNo: Long, e: Exception) {
        val text = if (e is InterlockRefused) SyncManager.INTERLOCK_REFUSED_MESSAGE else e.message ?: e.toString()
        try {
            change(linkNo) { it.copy(local = it.local.copy(lastError = text)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun change(job: Job, fn: suspend (Stored) -> Stored) = change(job.linkNo, fn = fn)

    private suspend fun change(linkNo: Long, replaceBroken: Boolean = false, fn: suspend (Stored) -> Stored) =
        SagaWrites.lock.withLock {
            val held = store.read()
            if (held.local.linkNo != linkNo || marks.unlinkMark() != null) throw LinkLost()
            store.write(held, fn(held), replaceBroken)
        }

    private suspend fun rounds(job: Job) {
        repeat(ROUNDS) {
            val remote = fetch(job)
            noteNewer(job, remote)
            if (remote.status == Status.NEWER) return
            if (remote.status == Status.DAMAGED) keepDamaged(job, remote)
            val out = mergeAndCount(job, remote) ?: return
            if (send(job, out, remote)) return confirm(job, out)
        }
        error(BUSY)
    }

    private suspend fun fetch(job: Job): Remote {
        val file = job.files.download(GAME_PATH) ?: return Remote(Status.NONE)
        val wrapper = strictJson(file.text) as? JsonObject
        val parsed = if (textOf(wrapper, "format") == FORMAT) parseLantern(wrapper?.get("game") ?: JsonNull) else LanternParse.Damaged
        return when (parsed) {
            is LanternParse.Ok -> Remote(Status.OK, parsed.game, file.rev, file.text, textOf(wrapper, "replace"))
            LanternParse.Newer -> Remote(Status.NEWER)
            LanternParse.Damaged -> Remote(Status.DAMAGED, rev = file.rev, text = file.text)
        }
    }

    /**
     * Null where the web's JSON.parse fails. The parser here also takes raw control characters in
     * strings, unquoted words and numbers like 01.
     */
    private fun strictJson(text: String): JsonElement? {
        if (hasRawControl(text)) return null
        return runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { strict(it) }
    }

    private fun strict(e: JsonElement): Boolean = when (e) {
        JsonNull -> true
        is JsonObject -> e.values.all { strict(it) }
        is JsonArray -> e.all { strict(it) }
        is JsonPrimitive -> e.isString || e.content == "true" || e.content == "false" || NUMBER.matches(e.content)
    }

    private fun textOf(wrapper: JsonObject?, key: String): String? =
        (wrapper?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private suspend fun noteNewer(job: Job, remote: Remote) {
        if (remote.status == Status.DAMAGED) return
        change(job) { it.copy(local = it.local.copy(newer = remote.status == Status.NEWER)) }
    }

    /** A copy in Dropbox before a damaged file is replaced, once per rev. */
    private suspend fun keepDamaged(job: Job, remote: Remote) {
        if (store.read().local.badRev == remote.rev) return
        job.files.put("/lantern/bad-${now()}.json", remote.text)
        change(job) { it.copy(local = it.local.copy(badRev = remote.rev)) }
    }

    /** Merges, counts and stores in one write. Returns what to upload, or null. */
    private suspend fun mergeAndCount(job: Job, remote: Remote): Outgoing? {
        var out: Outgoing? = null
        change(job) { held ->
            check(!held.broken) { OWN_UNREADABLE }
            if (held.game == null && remote.game == null) return@change held.copy(local = held.local.copy(lastError = null))
            val fitShade = held.local.known == null && remote.status == Status.NONE
            val counted = job.saga.countAll(joined(held, remote), fitShade)
            val game = counted.game!!
            if (remote.game != null || game.started) out = Outgoing(game, counted.local.pending, counted.local.playSeq)
            counted
        }
        return out
    }

    private fun joined(held: Stored, remote: Remote): Stored {
        val own = held.game
        return when {
            remote.game != null -> join(held, remote.game, marksOf(remote))
            own != null && own.started -> {
                val id = newId()
                held.copy(game = own.copy(gameId = id), local = held.local.copy(known = id))
            }
            else -> held.copy(local = held.local.copy(lastError = null))
        }
    }

    private fun join(held: Stored, theirs: LanternGame, marks: List<String>): Stored {
        val known = held.local.known
        // Another id than the known one is only the file deleted and made again: a first contact
        // would bring a forgotten story back.
        val first = known == null
        // Its mark in the file: that upload had arrived, only its answer was lost.
        val pending = held.local.pending.takeIf { !first && it !in marks }
        val local = held.local.copy(known = theirs.gameId, pending = pending)
        val own = held.game ?: return held.copy(game = theirs, local = local)
        val sameId = if (first) own else own.copy(gameId = theirs.gameId)
        val mine = if (pending == null) sameId else raise(sameId, theirs)
        val merged = merge(mine, theirs, if (first) MergeMode.FIRST else MergeMode.SYNC)
        fun storyAfter(id: String) = merged.pack(id)?.story
        val kept = mine.packs.all { p ->
            val made = p.story?.choices.orEmpty()
            made == storyAfter(p.id)?.choices.orEmpty().take(made.size)
        }
        val dropped = local.playSeq > local.sentSeq && !kept
        val stories = mine.copy(packs = mine.packs.map { it.copy(story = storyAfter(it.id)) })
        val sentSeq = if (same(mine, stories)) local.sentSeq else local.playSeq
        return held.copy(game = merged, local = local.copy(continued = local.continued || dropped, sentSeq = sentSeq))
    }

    /** The last replaces that are in the file, newest first. */
    private fun marksOf(remote: Remote): List<String> = remote.marks.orEmpty().split(' ').filter { it.isNotEmpty() }

    private fun marksWith(pending: String, remote: Remote): String =
        (listOf(pending) + marksOf(remote)).distinct().take(MARKS).joinToString(" ")

    /** False when another device was faster. */
    private suspend fun send(job: Job, out: Outgoing, remote: Remote): Boolean =
        remote.game != null && same(out.game, remote.game) || job.files.upload(GAME_PATH, fileText(out, remote), remote.rev)

    private suspend fun fileText(out: Outgoing, remote: Remote): String {
        val head = buildJsonObject {
            put("format", JsonPrimitive(FORMAT))
            put("savedAt", JsonPrimitive(now()))
            put("deviceId", JsonPrimitive(deviceId()))
            put("replace", JsonPrimitive(out.pending?.let { marksWith(it, remote) } ?: remote.marks))
        }
        return head.toString().dropLast(1) + ",\"game\":" + canon(out.game) + "}"
    }

    private suspend fun confirm(job: Job, out: Outgoing) = change(job) { held ->
        held.game?.let { job.saga.giveClass(it) }
        val pending = held.local.pending.takeIf { it != out.pending }
        held.copy(local = held.local.copy(sentSeq = out.playSeq, pending = pending, lastError = null, newer = false))
    }

    companion object {
        const val GAME_PATH = "/lantern/game.json"
        const val FORMAT = "lantern-road"
        private const val ROUNDS = 3
        private const val MARKS = 10
        private val NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")
        private const val OWN_UNREADABLE = "The game on this device could not be read."
        private const val BUSY = "Another device was saving the game at the same time. The next sync tries again."
    }
}

/** The game after the events of the round: it is counted from them. */
class LanternStep(private val sync: LanternSync) : SyncRoundStep {
    override val slot = StepSlot.EVENTS
    override val order = 1

    override suspend fun run(r: RoundContext): StepResult {
        sync.step(r.accessToken)
        return StepResult.Continue
    }
}
