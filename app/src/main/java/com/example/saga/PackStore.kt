package com.example.saga

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.packs.AndroidPictureDecoder
import com.example.saga.packs.PackCheck
import com.example.saga.packs.PackChecked
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackError
import com.example.saga.packs.PackInstalled
import com.example.saga.packs.PackKind
import com.example.saga.packs.PackLang
import com.example.saga.packs.PackZip
import com.example.saga.packs.PackZipWriter
import com.example.saga.packs.StrictJson
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternPack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** What [PackStore.check] found: a [PackChoice] or a [PackProblem]. */
sealed interface PackResult

/** Why it did not work. The words for the player come from elsewhere. */
sealed interface PackProblem : PackResult {
    /** The package is refused, or there is no space for it ([PackCode.E_SPACE]). */
    data class Refused(val code: PackCode, val path: String = "") : PackProblem

    /** The storage of this device does not work. */
    data object NoStorage : PackProblem

    /** The files were fine, but the game could not be saved. */
    data object NoGame : PackProblem
}

/** A good package, with what the question to the player needs. */
class PackChoice internal constructor(
    val manifest: PackLabel,
    /** REPAIR = the installed one once more. */
    val kind: PackKind,
    /** 0 = its files are not here. */
    val installedVersion: Int,
    /** The author the game knows, when it is not the one of this package: ask first. */
    val otherAuthor: String?,
    val cover: ByteArray,
    internal val data: ByteArray,
    private val texts: Map<String, Map<String, String>> = emptyMap(),
) : PackResult {
    val size: Int get() = data.size

    val languages: Set<String> get() = texts.keys + PackLang.EN

    /** The manifest's own, which is English, when the package has no other in [lang]. */
    fun title(lang: String): String = texts[lang]?.get("manifest/title") ?: manifest.title

    fun summary(lang: String): String = texts[lang]?.get("manifest/summary") ?: manifest.summary
}

@Serializable
class PackFile(val path: String, val size: Long, val sha256: String)

/** The manifest of a package that passed the check. */
@Serializable
class PackLabel(
    val id: String,
    val version: Int,
    val content: Int,
    val title: String,
    val summary: String,
    val author: String,
    val licence: String,
    val age: Int,
    val cover: String,
    val accent: String? = null,
    val words: Map<String, String> = emptyMap(),
    val files: List<PackFile>,
) {
    /** For an exported story. */
    val fileName: String get() = "$id-v$version.questapack"
}

/** [size] = bytes of all files. */
class PackInfo(
    val manifest: PackLabel,
    val hero: JsonObject?,
    val credits: String,
    val size: Long,
    private val texts: Map<String, Map<String, String>> = emptyMap(),
) {
    val languages: Set<String> get() = texts.keys + PackLang.EN

    /** As [PackChoice.title]. */
    fun title(lang: String): String = texts[lang]?.get("manifest/title") ?: manifest.title

    fun summary(lang: String): String = texts[lang]?.get("manifest/summary") ?: manifest.summary

    /** The number forms (one, few, other) of a word of the story in another language; null = not translated. */
    fun wordForms(word: String, lang: String): Map<String, String>? {
        val of = texts[lang] ?: return null
        return listOf("one", "few", "other").mapNotNull { form -> of["manifest/words/$word/$form"]?.let { form to it } }
            .toMap().takeIf { "one" in it && "other" in it }
    }
}

/**
 * The files of the story packages on this device (CONTRACT-PACKAGES.md 5), in `packs/<id>/<version>/`. The pointer,
 * `packs.json` beside it, says which of them count. Never synced. The Lantern Road has no files here.
 *
 * [saga] is never asked for while [lock] is held: to make the repository, somebody has to [load] first.
 */
class PackStore internal constructor(
    private val context: Context,
    private val saga: suspend () -> SagaRepository,
    private val db: () -> LanternDatabase,
    private val decodes: (ByteArray) -> Boolean,
    private val write: (File, ByteArray) -> Unit,
) : PackBooks {
    constructor(context: Context, saga: suspend () -> SagaRepository) :
        this(context, saga, { LanternDatabase.getDatabase(context) }, AndroidPictureDecoder::decodes, ::writeSynced)

    @Serializable
    private data class Row(val version: Int, val manifestSha: String)

    /** An installed package. [raw] is null when a story file is damaged, [book] also when any other file is. */
    private class Kept(val row: Row, val info: PackInfo, val raw: JsonObject?, val book: PackBook?)

    private class Job(val got: PackChecked, val label: PackLabel, val kind: PackKind)

    private val root = File(context.noBackupFilesDir, "packs")
    private val pointerFile = File(context.noBackupFilesDir, "packs.json")
    private val road by lazy { SagaRepository.ownPack(context) }

    /** Everything that changes files runs alone. */
    private val lock = Mutex()

    /** Only whole packages; null before [load]. */
    @Volatile private var packs: Map<String, Kept>? = null

    private val _books = MutableStateFlow(emptyMap<String, PackBook>())

    /** Empty before [load], then always with The Lantern Road. */
    override val books: StateFlow<Map<String, PackBook>> = _books.asStateFlow()

    /** "Install here": the packs that are on in the game, but have no whole files on this device. */
    val missing: Flow<List<LanternPack>> = flow {
        load()
        emitAll(
            combine(LanternStore(db()).watch(), books) { stored, here ->
                stored.game?.packs.orEmpty().filter { it.on && it.id !in here }
            },
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun <T> alone(work: suspend () -> T): T = withContext(Dispatchers.IO) { lock.withLock { work() } }

    /** Reads the installed books on the first call. Never throws. */
    suspend fun load() {
        try {
            alone {
                if (packs == null) {
                    publish(try { pointer() } catch (e: IOException) { warn("pointer", e); emptyMap() })
                }
            }
        } catch (e: Exception) {
            warn("load", e)
        }
    }

    /** Manifest, hero, credits and size of a whole package. */
    fun info(id: String): PackInfo? = packs?.get(id)?.info

    /**
     * The bytes of a picture, [path] as in the package (`art/NAME.webp`). Null when it is gone or not the one of the
     * manifest: pictures are compared here, not at the start.
     */
    suspend fun picture(id: String, path: String): ByteArray? = withContext(Dispatchers.IO) {
        val pack = packs?.get(id) ?: return@withContext null
        val file = pack.info.manifest.files.firstOrNull { it.path == path && path.startsWith("art/") }
        file?.let { readFile(folder(id, pack.row.version), path, it.sha256) }
    }

    // ---------------------------------------------------------------- check a file

    suspend fun check(uri: Uri): PackResult = check { context.contentResolver.openInputStream(uri) }

    /** Checks the package that [open] gives; nothing is kept. */
    suspend fun check(open: () -> InputStream?): PackResult = try {
        val data = withContext(Dispatchers.IO) { readIn(open) }
        alone {
            val rows = pointer()
            val job = checkBytes(data, rows, decodes)
            val known = LanternStore(db()).read().game?.packs?.firstOrNull { it.id == job.label.id }?.name?.author.orEmpty()
            PackChoice(
                job.label, job.kind,
                installedVersion = rows[job.label.id]?.version ?: 0,
                otherAuthor = known.takeIf { it.isNotEmpty() && it != job.label.author },
                cover = job.got.files.getValue(job.label.cover),
                data = data,
                texts = job.got.langs,
            )
        }
    } catch (e: Throwable) {
        problemOf(e)
    }

    /** Through a temporary file: nobody knows the size before, and a growing buffer needs twice the memory. */
    private suspend fun readIn(open: () -> InputStream?): ByteArray {
        // The file can go away, and a provider may throw anything.
        fun <T> outside(read: () -> T): T = try { read() } catch (e: Exception) { warn("picked file", e); throw PackError(PackCode.E_ZIP) }
        var temp: File? = null
        try {
            (outside(open) ?: throw PackError(PackCode.E_ZIP)).use { input ->
                temp = File.createTempFile("package", null, context.cacheDir)
                FileOutputStream(temp!!).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = outside { input.read(buffer) }
                        if (count < 0) break
                        size += count
                        PackCheck.checkSize(size)
                        out.write(buffer, 0, count)
                    }
                }
            }
            return temp!!.readBytes()
        } catch (e: IOException) {
            warn("temporary file", e)
            throw PackError(PackCode.E_SPACE)
        } finally {
            temp?.delete()
        }
    }

    /** The check against the installed one. Its story files can be damaged: then only the versions are compared. */
    private fun checkBytes(data: ByteArray, rows: Map<String, Row>, decodes: (ByteArray) -> Boolean): Job {
        val id = try {
            val manifest = PackZip.read(data, only = MANIFEST)[MANIFEST]?.let(StrictJson::parse) as? JsonObject
            (manifest?.get("id") as? JsonPrimitive)?.content
        } catch (e: PackError) {
            null // the check says it
        }
        val row = rows[id]
        val old = row?.let { readPack(id!!, it) }
        val installed = old?.raw?.let { PackInstalled(id!!, row.version, old.info.manifest.content, row.manifestSha, it) }
        val got = PackCheck.check(data, ENGINE, installed, decodes)
        var kind = got.kind
        if (row != null && installed == null) {
            val version = got.manifest.version
            if (version < row.version) throw PackError(PackCode.E_OLDER)
            if (version == row.version && got.sha256 != row.manifestSha) throw PackError(PackCode.E_SAME)
            kind = if (version == row.version) PackKind.REPAIR else PackKind.UPDATE
        }
        return try {
            bookOf(got.files.filterKeys(::isStory).toSortedMap().values)
            Job(got, labelOf(got.files.getValue(MANIFEST)), kind)
        } catch (e: IllegalArgumentException) {
            warn("book", e) // the app could not read it later
            throw PackError(PackCode.E_SHAPE)
        }
    }

    private fun problemOf(e: Throwable): PackProblem = when (e) {
        is CancellationException -> throw e
        is PackError -> PackProblem.Refused(e.code, e.path)
        is OutOfMemoryError -> PackProblem.Refused(PackCode.E_TOO_BIG)
        is Exception -> { warn("storage", e); PackProblem.NoStorage }
        else -> throw e
    }

    // ---------------------------------------------------------------- install

    /** Null = installed. After a problem or a cancel everything is as before. */
    suspend fun install(choice: PackChoice): PackProblem? = try {
        val repository = saga()
        alone { installNow(choice, repository) }
    } catch (e: Throwable) {
        problemOf(e)
    }

    private suspend fun installNow(choice: PackChoice, repository: SagaRepository): PackProblem? {
        val rows = pointer()
        // Again, for the pointer may have changed since the question. The pictures are the same bytes as then.
        val job = checkBytes(choice.data, rows) { true }
        val fresh = File(root, ".tmp-" + UUID.randomUUID())
        try {
            try {
                writeFiles(fresh, job)
            } catch (e: IOException) {
                warn("files", e)
                return PackProblem.Refused(PackCode.E_SPACE)
            }
            return withContext(NonCancellable) { moveIn(fresh, job, rows, repository) }
        } finally {
            fresh.deleteRecursively()
        }
    }

    /** Writes every file, then reads each back and compares it. */
    private suspend fun writeFiles(to: File, job: Job) {
        for ((path, bytes) in job.got.files) {
            currentCoroutineContext().ensureActive()
            val file = File(to, path)
            file.parentFile!!.mkdirs()
            write(file, bytes)
        }
        val shas = job.label.files.associate { it.path to it.sha256 } + (MANIFEST to job.got.sha256)
        for ((path, sha) in shas) {
            currentCoroutineContext().ensureActive()
            readFile(to, path, sha) ?: throw IOException("$path is not as it was written")
        }
    }

    private suspend fun moveIn(fresh: File, job: Job, rows: Map<String, Row>, repository: SagaRepository): PackProblem? {
        val label = job.label
        val id = label.id
        val old = rows[id]
        val row = Row(label.version, job.got.sha256)
        val new = rows + (id to row)
        val target = folder(id, label.version)
        val repair = job.kind == PackKind.REPAIR

        val moved = if (repair) {
            // The folder is in use: one file after the other, each has the bytes it should have had.
            job.got.files.keys.all { path ->
                val file = File(target, path)
                file.parentFile!!.mkdirs()
                File(fresh, path).renameTo(file)
            }
        } else {
            target.deleteRecursively() // left by an install that was cut off
            target.parentFile!!.mkdirs()
            fresh.renameTo(target)
        }
        if (!moved || !savePointer(new)) {
            if (!repair && pointer()[id] != row) target.deleteRecursively()
            return PackProblem.Refused(PackCode.E_SPACE)
        }

        publish(new, again = id) // the book first: the game counts with it when it is saved
        val saved = saved { repository.installPack(id, label.version.toLong(), label.title, label.author, label.content.toLong()) }
        if (!saved) {
            // With the pointer still on the new files they stay.
            if (savePointer(rows)) {
                if (!repair) target.deleteRecursively()
                publish(rows)
            }
            return PackProblem.NoGame
        }
        if (old != null && !repair) folder(id, old.version).deleteRecursively()
        return null
    }

    private suspend fun saved(step: suspend () -> Boolean): Boolean = try {
        step()
    } catch (e: Exception) {
        warn("game", e)
        false
    }

    // ---------------------------------------------------------------- export

    /**
     * Writes an installed story as a package to what [open] gives. Null = done. E_HASH = a file of the story is
     * damaged: that is seen before [open] is called, so nothing half is written.
     */
    suspend fun export(id: String, open: () -> OutputStream?): PackProblem? = try {
        load()
        alone {
            val pack = packs?.get(id) ?: throw IOException("$id is not here")
            val dir = folder(id, pack.row.version)
            val files = listOf(MANIFEST to pack.row.manifestSha) + pack.info.manifest.files.map { it.path to it.sha256 }
            fun read(path: String, sha: String) = readFile(dir, path, sha) ?: throw PackError(PackCode.E_HASH, path)
            for ((path, sha) in files) read(path, sha)
            // One file after the other: a package may be big.
            (open() ?: throw IOException("The file could not be opened")).buffered().use { out ->
                val zip = PackZipWriter(out)
                for ((path, sha) in files) zip.add(path, read(path, sha))
                zip.finish()
            }
            null
        }
    } catch (e: Throwable) {
        problemOf(e)
    }

    // ---------------------------------------------------------------- uninstall, forget, clean-up

    /** The game remembers the story, the files go. False = the game could not be saved, everything stays. */
    suspend fun uninstall(id: String): Boolean = leave(id) { it.uninstallPack(id) }

    /** Story, gear, finds and files go for good. [keep] as in [SagaRepository.forgetPack]. */
    suspend fun forget(id: String, keep: suspend (String) -> Unit): Boolean = leave(id) { it.forgetPack(id, keep) }

    private suspend fun leave(id: String, step: suspend (SagaRepository) -> Boolean): Boolean {
        val repository = saga()
        return alone {
            withContext(NonCancellable) {
                val saved = saved { step(repository) }
                if (saved) {
                    try { drop { it != id } } catch (e: IOException) { warn("files", e) } // clean() does it later
                }
                saved
            }
        }
    }

    /**
     * Deletes the files nobody needs: at the start, after a sync and after an import, when a pack may be off or gone.
     * A game that is missing or can't be read deletes nothing, except [afterReset], when that is what the user wanted.
     * Never throws. Not to be called inside [SagaWrites.lock]: an install waits for that one.
     */
    suspend fun clean(afterReset: Boolean = false) {
        try {
            alone {
                val stored = LanternStore(db()).read()
                val game = stored.game
                if (stored.broken || stored.local.newer || (game == null && !afterReset)) return@alone
                val on = game?.packs.orEmpty().filter { it.on }.mapTo(HashSet()) { it.id }
                withContext(NonCancellable) { drop { it in on } }
            }
        } catch (e: Exception) {
            warn("clean-up", e)
        }
    }

    /** Pointer first, then the files, of every package that [keep] does not want; also files without a pointer. */
    private fun drop(keep: (String) -> Boolean) {
        val rows = pointer()
        val left = rows.filterKeys(keep)
        if (left != rows) {
            if (!savePointer(left)) return
            publish(left)
        }
        for (dir in root.listFiles().orEmpty()) {
            val version = left[dir.name]?.version
            if (version == null) {
                dir.deleteRecursively()
            } else {
                dir.listFiles().orEmpty().filter { it.name != version.toString() }.forEach { it.deleteRecursively() }
            }
        }
    }

    // ---------------------------------------------------------------- pointer, files, books

    /** Throws [IOException] when it can't be read. A damaged one is none: the packages are then "Install here". */
    private fun pointer(): Map<String, Row> {
        val text = try {
            AtomicFile(pointerFile).readFully().decodeToString()
        } catch (e: FileNotFoundException) {
            if (pointerFile.exists()) throw e
            return emptyMap()
        }
        return try {
            json.decodeFromString<Map<String, Row>>(text)
        } catch (e: IllegalArgumentException) {
            warn("pointer", e)
            emptyMap()
        }
    }

    private fun savePointer(rows: Map<String, Row>): Boolean = try {
        val file = AtomicFile(pointerFile)
        val out = file.startWrite()
        try {
            out.write(json.encodeToString(rows).toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
        pointer() == rows // finishWrite only logs when it fails
    } catch (e: IOException) {
        warn("pointer", e)
        false
    }

    /** Only with an id and a version that passed the check. */
    private fun folder(id: String, version: Int) = File(root, "$id/$version")

    /** Null when the file is gone or has other bytes. */
    private fun readFile(dir: File, path: String, sha256: String): ByteArray? = try {
        File(dir, path).readBytes().takeIf { sha256(it) == sha256 }
    } catch (e: IOException) {
        null
    }

    /** Null without a good manifest. Of the pictures only the size is compared, [picture] does the rest. */
    private fun readPack(id: String, row: Row): Kept? = try {
        val dir = folder(id, row.version)
        readFile(dir, MANIFEST, row.manifestSha)?.let { bytes ->
            val label = labelOf(bytes)
            val texts = label.files.filter { !it.path.startsWith("art/") }.associate { it.path to readFile(dir, it.path, it.sha256) }
            val story = texts.filterKeys(::isStory).toSortedMap().values.filterNotNull()
            val raw = if (story.size == texts.keys.count(::isStory)) joined(story) else null
            val whole = null !in texts.values && label.files.all { File(dir, it.path).length() == it.size }
            val langs = texts.entries.filter { PackLang.isFile(it.key) }
                .mapNotNull { (path, bytes) -> bytes?.let { path.take(2) to PackLang.read(it) } }.toMap()
            val info = PackInfo(
                label,
                hero = texts[HERO]?.let(StrictJson::parse) as JsonObject?,
                credits = texts[CREDITS]?.decodeToString().orEmpty(),
                size = bytes.size + label.files.sumOf { it.size },
                texts = langs,
            )
            Kept(row, info, raw, if (whole) PackBook(bookOf(story), label.content.toLong(), langs) else null)
        }
    } catch (e: Exception) {
        warn(id, e)
        null
    }

    /** The story files as one tree, as [PackCheck] gives it; it has seen them, so nothing is tested here. */
    private fun joined(story: List<ByteArray>): JsonObject {
        val book = LinkedHashMap<String, JsonElement>()
        for (part in story) {
            for ((key, value) in StrictJson.parse(part) as JsonObject) {
                val before = book[key]
                book[key] = if (before is JsonArray && value is JsonArray) JsonArray(before + value) else value
            }
        }
        return JsonObject(book)
    }

    /** Makes the packages of [rows] the loaded ones. Reads only what is new or was damaged, and [again]. */
    private fun publish(rows: Map<String, Row>, again: String? = null) {
        val next = LinkedHashMap<String, Kept>()
        for ((id, row) in rows) {
            val pack = packs?.get(id)?.takeIf { it.row == row && id != again } ?: readPack(id, row)
            if (pack?.book != null) next[id] = pack
        }
        packs = next
        _books.value = mapOf(LANTERN_ROAD to road) + next.mapValues { it.value.book!! }
    }

    private companion object {
        /** What packages may ask for. */
        const val ENGINE = 2
        const val MANIFEST = "manifest.json"
        const val HERO = "hero.json"
        const val CREDITS = "CREDITS.md"

        val json = Json { ignoreUnknownKeys = true }

        fun warn(what: String, e: Throwable) {
            if (e is CancellationException) throw e
            Log.w("PackStore", what, e)
        }

        fun isStory(path: String) = path.startsWith("en/")

        fun labelOf(manifest: ByteArray): PackLabel = json.decodeFromString(manifest.decodeToString())

        fun bookOf(story: Collection<ByteArray>): SagaBook = SagaContent.load(story.map { it.decodeToString() })

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

        fun writeSynced(file: File, bytes: ByteArray) =
            FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }
}
