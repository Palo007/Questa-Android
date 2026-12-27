package com.example.saga

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.sync.SyncDataStore
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.packs.PackCheck
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackCode.E_HASH
import com.example.saga.packs.PackCode.E_ID
import com.example.saga.packs.PackCode.E_OLDER
import com.example.saga.packs.PackCode.E_PICTURE
import com.example.saga.packs.PackCode.E_REMOVED
import com.example.saga.packs.PackCode.E_SAME
import com.example.saga.packs.PackCode.E_SPACE
import com.example.saga.packs.PackCode.E_TOO_BIG
import com.example.saga.packs.PackCode.E_ZIP
import com.example.saga.packs.PackKind
import com.example.saga.shared.GearRow
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternPack
import com.example.saga.shared.pack
import com.example.saga.shared.withPack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId

/** The files of story packages (CONTRACT-PACKAGES.md 5), with the sample packages of both apps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PackStoreTest {

    @get:Rule val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var coreDb: AppDatabase
    private lateinit var sagaDb: LanternDatabase
    private lateinit var core: RpgRepository
    private lateinit var store: PackStore
    private lateinit var shared: SharedSaga

    /** What happens at a write: null = the file is written. */
    private var onWrite: ((File) -> Unit)? = null
    private var decodes = true

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        val app = ApplicationProvider.getApplicationContext<Context>()
        // Own folders: the app itself may clean up in the real ones.
        val files = folder.newFolder("files")
        val cache = folder.newFolder("cache")
        context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = files
            override fun getCacheDir() = cache
        }
        coreDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        sagaDb = Room.inMemoryDatabaseBuilder(app, LanternDatabase::class.java).allowMainThreadQueries().build()
        core = RpgRepository(
            coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), coreDb.eventLogDao(),
            coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
            coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
            SyncDataStore(app), database = coreDb, hlc = DefaultHlcClock(1_000L) { },
        )
        restart()
    }

    @After
    fun tearDown() {
        sagaDb.close()
        coreDb.close()
        AppBootQuiesce.quiesce()
    }

    /** As after a new start of the app, connected as the app does it. */
    private fun restart() {
        lateinit var made: PackStore
        val saga = SharedSaga {
            made.load()
            SagaRepository(sagaDb, core, made, { ZoneId.of("UTC") }, { 42L })
        }
        made = PackStore(context, saga::get, { sagaDb }, { decodes }) { file, bytes ->
            file.writeBytes(bytes)
            onWrite?.invoke(file)
        }
        store = made
        shared = saga
        runBlocking { made.load() }
    }

    private fun test(work: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { work() } }

    private fun sample(name: String): ByteArray = javaClass.getResourceAsStream("/lantern/samples/$name.questapack")!!.readBytes()

    private suspend fun look(name: String): PackResult = store.check { ByteArrayInputStream(sample(name)) }

    private suspend fun pick(name: String): PackChoice = look(name).let { it as? PackChoice ?: throw AssertionError("$name: $it") }

    private suspend fun add(name: String) = assertNull(name, store.install(pick(name)))

    private fun refused(code: PackCode) = PackProblem.Refused(code)

    private val packsDir get() = File(context.noBackupFilesDir, "packs")
    private val pointerFile get() = File(context.noBackupFilesDir, "packs.json")

    private fun pointer() = if (pointerFile.exists()) pointerFile.readText() else ""

    /** The version folders, and whatever else is there. */
    private fun folders(): String = packsDir.listFiles().orEmpty()
        .flatMap { dir -> dir.list().orEmpty().map { "${dir.name}/$it" }.ifEmpty { listOfNotNull(dir.name.takeIf { it.startsWith(".") }) } }
        .sorted().joinToString()

    private fun books() = (store.books.value.keys - LANTERN_ROAD).sorted().joinToString()

    private suspend fun held() = LanternStore(sagaDb).read()

    private suspend fun packRow(id: String): LanternPack? = held().game?.pack(id)

    private suspend fun missing() = store.missing.first().joinToString { it.id + it.name.version }

    /** Changes the stored game without the repository, as a sync does. */
    private suspend fun edit(change: (Stored) -> Stored) = LanternStore(sagaDb).let { games ->
        val old = games.read()
        games.write(old, change(old))
    }

    private suspend fun turnOff(id: String) = edit { it.copy(game = it.game!!.withPack(it.game!!.pack(id)!!.copy(on = false))) }

    private fun sql(text: String) = sagaDb.openHelper.writableDatabase.execSQL(text)

    /** Every write of the game fails while [work] runs. */
    private suspend fun withoutSaving(work: suspend () -> Unit) {
        for (step in listOf("INSERT", "UPDATE")) sql("CREATE TRIGGER no_$step BEFORE $step ON game_head BEGIN SELECT RAISE(ABORT, 'no'); END")
        work()
        for (step in listOf("INSERT", "UPDATE")) sql("DROP TRIGGER no_$step")
    }

    // ---------------------------------------------------------------- new, info, pictures

    @Test
    fun `a new package gets its files, its pointer, its place in the game and its book`() = test {
        assertEquals(setOf(LANTERN_ROAD), store.books.value.keys)

        val choice = pick("good-moss")
        assertEquals(PackKind.NEW, choice.kind)
        assertEquals("moss", choice.manifest.id)
        assertEquals(0, choice.installedVersion)
        assertNull(choice.otherAuthor)
        assertEquals(sample("good-moss").size, choice.size)
        assertEquals("a check keeps nothing", "", folders() + pointer())
        assertEquals("nor its temporary file", 0, context.cacheDir.list()!!.size)

        assertNull(store.install(choice))
        assertEquals("moss/1", folders())
        assertEquals("moss", books())
        assertEquals("", missing())
        val row = packRow("moss")!!
        assertTrue(row.on)
        assertEquals(listOf(1L, choice.manifest.title, "Questa samples"), listOf(row.name.version, row.name.title, row.name.author))
        assertEquals(1L, row.story!!.content)

        val before = store.books.value.getValue("moss")
        restart()
        val after = store.books.value.getValue("moss")
        assertEquals(before.book, after.book)
        assertEquals(1L, after.content)
        assertTrue(LANTERN_ROAD in store.books.value)
    }

    @Test
    fun `info and pictures of a package`() = test {
        val choice = pick("good-moss")
        assertNull(store.install(choice))
        val checked = PackCheck.check(sample("good-moss"), 1, null) { true }

        val info = store.info("moss")!!
        assertEquals(checked.hero, info.hero)
        assertEquals(checked.files.getValue("CREDITS.md").decodeToString(), info.credits)
        assertEquals(checked.files.values.sumOf { it.size }.toLong(), info.size)
        assertEquals(checked.manifest.words, info.manifest.words)
        assertNull(store.info("constructor"))

        assertArrayEquals(choice.cover, store.picture("moss", "art/cover.webp"))
        assertNull(store.picture("moss", "art/none.webp"))
        assertNull("no picture", store.picture("moss", "hero.json"))
        assertNull(store.picture("moss", "art/../hero.json"))
        assertNull(store.picture("../moss", "art/cover.webp"))

        val file = File(packsDir, "moss/1/art/cover.webp")
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
        assertNull("other bytes are not shown", store.picture("moss", "art/cover.webp"))
    }

    // ---------------------------------------------------------------- export

    private suspend fun export(id: String): ByteArray {
        val out = ByteArrayOutputStream()
        assertNull(id, store.export(id) { out })
        return out.toByteArray()
    }

    @Test
    fun `an exported story is the package it came from, byte for byte`() = test {
        for (name in listOf("good-moss", "good-moss-v2", "good-gear-body", "good-html-text", "good-odd-ids")) {
            val choice = pick(name)
            assertNull(name, store.install(choice))
            assertArrayEquals(name, sample(name), export(choice.manifest.id))
        }
        add("good-moss-v3")
        restart()
        assertArrayEquals("after a new start", sample("good-moss-v3"), export("moss"))
        assertEquals("moss-v3.questapack", store.info("moss")!!.manifest.fileName)
    }

    @Test
    fun `a damaged story is not exported, and no file is begun`() = test {
        add("good-moss")
        val file = File(packsDir, "moss/1/art/cover.webp")
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
        assertEquals(PackProblem.Refused(PackCode.E_HASH, "art/cover.webp"), store.export("moss") { throw AssertionError("begun") })
        file.delete()
        assertEquals(PackProblem.Refused(PackCode.E_HASH, "art/cover.webp"), store.export("moss") { throw AssertionError("begun") })
        add("good-moss")
        assertArrayEquals("installed again", sample("good-moss"), export("moss"))
    }

    @Test
    fun `an export that can't be written or found says so`() = test {
        add("good-moss")
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("full")
        }
        assertEquals(PackProblem.NoStorage, store.export("moss") { full })
        assertEquals(PackProblem.NoStorage, store.export("moss") { null })
        assertEquals(PackProblem.NoStorage, store.export("moss") { throw SecurityException("no") })
        for (id in listOf("nobody", "../moss", LANTERN_ROAD)) {
            assertEquals(id, PackProblem.NoStorage, store.export(id) { throw AssertionError("begun") })
        }
        assertArrayEquals("the story is as before", sample("good-moss"), export("moss"))
    }

    // ---------------------------------------------------------------- refused

    @Test
    fun `a bad file is refused with its code and path`() = test {
        val bad = look("hash-byte") as PackProblem.Refused
        assertEquals(E_HASH, bad.code)
        assertTrue(bad.path != "")
        assertEquals(E_ID, (look("id-lantern-road") as PackProblem.Refused).code)
        decodes = false
        assertEquals(E_PICTURE, (look("good-moss") as PackProblem.Refused).code)

        assertEquals(refused(E_ZIP), store.check { null })
        assertEquals(refused(E_ZIP), store.check { throw SecurityException("not allowed any more") })
        assertEquals("", folders() + pointer())
    }

    @Test
    fun `a file without an end is read only up to the limit`() = test {
        var given = 0L
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { given += it }
        }
        assertEquals(refused(E_TOO_BIG), store.check { endless })
        assertTrue("$given", given <= 61L * 1024 * 1024)
        assertEquals(0, context.cacheDir.list()!!.size)
    }

    // ---------------------------------------------------------------- update, repair

    @Test
    fun `update, repair and what an installed package refuses`() = test {
        add("good-moss")
        assertEquals(PackKind.REPAIR, pick("good-moss").kind)
        assertEquals(refused(E_SAME), look("moss-v1-other-bytes"))

        val update = pick("good-moss-v2")
        assertEquals(PackKind.UPDATE, update.kind)
        assertEquals(1, update.installedVersion)
        assertNull(store.install(update))
        assertEquals("moss/2", folders())
        assertEquals(2, store.books.value.getValue("moss").book.stages.size)
        assertEquals(2L, packRow("moss")!!.name.version)

        assertEquals(refused(E_OLDER), look("good-moss"))
        assertEquals(E_REMOVED, (look("moss-v3-gear-gone") as PackProblem.Refused).code)

        val before = store.books.value
        add("good-moss-v2")
        assertEquals("moss/2", folders())
        assertTrue("a repair gives a new map too", before != store.books.value)
    }

    @Test
    fun `checked before another version was installed - checked again`() = test {
        add("good-moss")
        val two = pick("good-moss-v2")
        add("good-moss-v3")
        assertEquals(refused(E_OLDER), store.install(two))
        assertEquals("moss/3", folders())
    }

    @Test
    fun `installs and a clean-up at once run one after the other`() = test {
        add("good-moss")
        val choices = listOf(pick("good-moss-v3"), pick("good-odd-ids"), pick("good-odd-ids"))
        val all: List<Deferred<PackProblem?>> = choices.map { async(Dispatchers.Default) { store.install(it) } }
        val cleaning = launch(Dispatchers.Default) { repeat(5) { store.clean() } }
        assertEquals(listOf(null, null, null), all.awaitAll())
        cleaning.join()
        assertEquals("constructor/1, moss/3", folders())
        assertEquals("constructor, moss", books())
    }

    @Test
    fun `an install may be the first to ask for the game`() = test {
        val both = listOf(async(Dispatchers.Default) { shared.get() }, async(Dispatchers.Default) { add("good-moss") })
        both.awaitAll()
        assertEquals("moss", books())
    }

    // ---------------------------------------------------------------- failures

    @Test
    fun `a game that can not be saved leaves everything as it was`() = test {
        add("good-moss-v2")
        val pointer = pointer()
        val same = pick("good-moss-v2")
        val update = pick("good-moss-v3")
        val new = pick("good-odd-ids")
        suspend fun unchanged(what: String) {
            assertEquals(what, "moss/2", folders())
            assertEquals(what, pointer, pointer())
            assertEquals(what, "moss", books())
            assertEquals(what, 2, store.info("moss")!!.manifest.version)
        }
        withoutSaving {
            for (choice in listOf(update, new)) {
                assertEquals(PackProblem.NoGame, store.install(choice))
                unchanged(choice.manifest.id)
            }
            assertFalse(store.uninstall("moss"))
            unchanged("uninstall")
        }
        edit { it.copy(local = it.local.copy(newer = true)) }
        for (choice in listOf(same, update, new)) {
            assertEquals(PackProblem.NoGame, store.install(choice))
            unchanged("newer " + choice.manifest.id)
        }
        assertFalse(store.uninstall("moss"))
        unchanged("newer uninstall")
    }

    @Test
    fun `no space - nothing half stays`() = test {
        add("good-moss-v2")
        val pointer = pointer()
        suspend fun fails(name: String) {
            assertEquals(refused(E_SPACE), store.install(pick(name)))
            assertEquals("moss/2", folders())
            assertEquals(pointer, pointer())
            assertEquals("moss", books())
            assertNotNull(store.picture("moss", "art/cover.webp"))
        }
        onWrite = { if (it.name == "moss_king.webp") throw IOException("no space") }
        fails("good-moss-v3")
        fails("good-moss-v2")
        onWrite = { if (it.name == "gear.json") it.appendText(" ") } // other bytes when read back
        fails("good-moss-v3")
        fails("good-moss-v2")
        onWrite = null

        // AtomicFile can not make its new file, whichever name this Android gives it.
        val inTheWay = listOf("packs.json.new", "packs.json.bak").map { File(context.noBackupFilesDir, it) }
        File(inTheWay[0], "x").mkdirs()
        assertEquals(refused(E_SPACE), store.install(pick("good-moss-v3")))
        inTheWay[0].deleteRecursively()
        assertEquals("moss/2", folders())
        assertEquals(pointer, pointer())
    }

    @Test
    fun `leftovers of an install that was cut off are not mixed in`() = test {
        add("good-moss-v2")
        File(packsDir, "moss/3/art").mkdirs()
        File(packsDir, "moss/3/art/stray.webp").writeText("half")
        File(packsDir, ".tmp-old/en").mkdirs()
        add("good-moss-v3")
        assertEquals(setOf("CREDITS.md", "art", "en", "hero.json", "manifest.json"), File(packsDir, "moss/3").list()!!.toSet())
        assertEquals(3, File(packsDir, "moss/3/art").list()!!.size)
        store.clean()
        assertEquals("moss/3", folders())
    }

    @Test
    fun `a cancel leaves the old or the new state`() = test {
        add("good-moss")
        val pointer = pointer()
        val update = pick("good-moss-v2")

        val early = async(Dispatchers.Default, CoroutineStart.LAZY) { store.install(update) }
        onWrite = { early.cancel() }
        early.join()
        assertTrue(early.isCancelled)
        assertEquals("moss/1", folders())
        assertEquals(pointer, pointer())
        assertEquals(1L, packRow("moss")!!.name.version)
        onWrite = null

        val late = async(Dispatchers.Default, CoroutineStart.LAZY) { store.install(update) }
        val watch = launch(Dispatchers.Unconfined) {
            store.books.first { it.getValue("moss").content == 2L }
            late.cancel()
        }
        late.join()
        watch.join()
        assertTrue(late.isCancelled)
        assertEquals("moss/2", folders())
        assertEquals(2L, packRow("moss")!!.name.version)
        assertNull("the lock is free again", store.install(pick("good-moss-v3")))
    }

    // ---------------------------------------------------------------- damaged and lost files

    @Test
    fun `damaged and lost files are Install here, and the same package brings them back`() = test {
        add("good-moss-v3")
        add("good-odd-ids")
        val story = File(packsDir, "moss/3/en/gear.json")
        story.appendText(" ")
        restart()
        assertEquals("one does not stop the other", "constructor", books())
        assertEquals("moss3", missing())
        store.clean()
        assertEquals("constructor/1, moss/3", folders())
        assertEquals("only the versions can be compared", refused(E_OLDER), look("good-moss"))
        assertEquals(PackKind.REPAIR, pick("good-moss-v3").kind)

        val repair = pick("good-moss-v3")
        edit { it.copy(local = it.local.copy(newer = true)) }
        assertEquals(PackProblem.NoGame, store.install(repair))
        assertEquals("a failed repair deletes nothing", "constructor/1, moss/3", folders())
        edit { it.copy(local = it.local.copy(newer = false)) }
        add("good-moss-v3")
        assertEquals("constructor, moss", books())

        for (path in listOf("art/moss_king.webp", "hero.json", "manifest.json", "")) {
            assertTrue(File(packsDir, "moss/3/$path").deleteRecursively())
            restart()
            assertEquals(path, "constructor", books())
            assertEquals(path, "moss3", missing())
            add("good-moss-v3")
            assertEquals(path, "constructor, moss", books())
        }

        pointerFile.writeText("{ half")
        restart()
        assertEquals("", books())
        add("good-moss-v3")
        assertEquals("moss", books())
    }

    @Test
    fun `damaged story files - other bytes of the same version are refused, a newer one is an update`() = test {
        add("good-moss")
        File(packsDir, "moss/1/en/book.json").delete()
        restart()
        assertEquals(refused(E_SAME), look("moss-v1-other-bytes"))
        assertEquals(PackKind.UPDATE, pick("good-moss-v2").kind)
        add("good-moss-v2")
        assertEquals("moss/2", folders())
    }

    // ---------------------------------------------------------------- uninstall, forget, clean-up

    @Test
    fun `an uninstalled package is remembered, a forgotten one is not`() = test {
        add("good-moss")
        val item = store.books.value.getValue("moss").book.gear.first()
        val gear = listOf(GearRow(item.id, item.virtue, 1, 5, 1))
        edit { it.copy(game = it.game!!.withPack(it.game!!.pack("moss")!!.copy(gear = gear))) }

        assertTrue(store.uninstall("moss"))
        assertEquals("", folders())
        assertEquals("{}", pointer())
        assertEquals("", books())
        assertEquals("", missing())
        assertFalse(packRow("moss")!!.on)
        assertNotNull(packRow("moss")!!.story)

        edit { held ->
            val row = held.game!!.pack("moss")!!
            held.copy(game = held.game!!.withPack(row.copy(name = row.name.copy(author = "Somebody else"))))
        }
        assertEquals("Somebody else", pick("good-moss").otherAuthor)
        add("good-moss")
        assertTrue(packRow("moss")!!.on)
        assertEquals(gear, packRow("moss")!!.gear)

        assertFalse("no copy, no forgetting", store.forget("moss") { throw IOException("no space") })
        assertEquals("moss/1", folders())
        assertTrue(store.forget("moss") {})
        assertEquals(1L, packRow("moss")!!.gen)
        assertEquals(emptyList<GearRow>(), packRow("moss")!!.gear)
        assertEquals("", folders())
    }

    @Test
    fun `the package called constructor`() = test {
        add("good-moss")
        add("good-odd-ids")
        assertEquals("constructor, moss", books())
        assertTrue(store.uninstall("constructor"))
        assertEquals("moss/1", folders())
        assertEquals("moss", books())
    }

    @Test
    fun `The Lantern Road only leaves the game`() = test {
        add("good-moss")
        assertTrue(store.uninstall(LANTERN_ROAD))
        assertFalse(packRow(LANTERN_ROAD)!!.on)
        assertEquals("moss/1", folders())
        assertTrue(LANTERN_ROAD in store.books.value)
    }

    @Test
    fun `the clean-up after a sync deletes what is off or gone`() = test {
        add("good-moss")
        add("good-odd-ids")
        store.clean()
        assertEquals("constructor/1, moss/1", folders())

        turnOff("moss")
        store.clean()
        assertEquals("constructor/1", folders())
        assertEquals("constructor", books())
        assertFalse("moss" in pointer())

        edit { held -> held.copy(game = held.game!!.let { game -> game.copy(packs = game.packs.filter { it.id != "constructor" }) }) }
        store.clean()
        assertEquals("", folders())
        assertEquals("{}", pointer())
    }

    @Test
    fun `without a game that can be read nothing is deleted, after a reset everything`() = test {
        add("good-moss")
        File(packsDir, "stray/1").mkdirs()
        val head = sagaDb.dao().head()!!.text

        sql("UPDATE game_head SET text = 'broken'")
        store.clean()
        assertEquals("broken", "moss/1, stray/1", folders())
        sagaDb.dao().putHead(sagaDb.dao().head()!!.copy(text = head))

        edit { it.copy(local = it.local.copy(newer = true)) }
        store.clean()
        assertEquals("newer", "moss/1, stray/1", folders())
        edit { it.copy(local = it.local.copy(newer = false)) }

        store.clean()
        assertEquals("readable again: only the stray files go", "moss/1", folders())
        store.clean(afterReset = true)
        assertEquals("a game that is there keeps its packages", "moss/1", folders())

        SagaWrites.wipe(sagaDb)
        store.clean()
        assertEquals("missing", "moss/1", folders())
        store.clean(afterReset = true)
        assertEquals("", folders())
        assertEquals("", books())
        add("good-moss")
        assertEquals("moss", books())
    }

    @Test
    fun `storage that does not work`() = test {
        val choice = pick("good-moss")
        pointerFile.mkdirs() // can't be read
        restart()
        assertEquals(setOf(LANTERN_ROAD), store.books.value.keys)
        assertEquals(PackProblem.NoStorage, look("good-moss"))
        assertEquals(PackProblem.NoStorage, store.install(choice))
        store.clean()
    }

    // ---------------------------------------------------------------- other languages

    @Test
    fun `a package with a second language gives its texts, and the game keeps the English title`() = test {
        val choice = pick("good-moss-sk")
        assertEquals(setOf("en", "sk"), choice.languages)
        assertEquals("Machové schody", choice.title("sk"))
        assertEquals("The Moss Stair", choice.title("en"))
        assertEquals("A short climb up a mossy stair.", choice.summary("cs"))
        assertNull(store.install(choice))

        val moss = store.books.value.getValue("moss")
        assertEquals("A Damp Morning", moss.book.scene("p1")!!.title)
        assertEquals("Vlhké ráno", moss.shown("sk").scene("p1")!!.title)
        assertSame("laid once", moss.shown("sk"), moss.shown("sk"))
        assertSame(moss.book, moss.shown("cs"))
        assertEquals("The Moss Stair", packRow("moss")!!.name.title)
        assertEquals("Machové schody", store.info("moss")!!.title("sk"))
        assertArrayEquals(sample("good-moss-sk"), export("moss"))

        restart()
        assertEquals("Vlhké ráno", store.books.value.getValue("moss").shown("sk").scene("p1")!!.title)

        // The language file is a listed file like any other.
        File(packsDir, "moss/4/sk/text.json").appendText(" ")
        restart()
        assertEquals("", books())
        assertEquals("moss4", missing())
        add("good-moss-sk")
        assertEquals("moss", books())
    }
}
