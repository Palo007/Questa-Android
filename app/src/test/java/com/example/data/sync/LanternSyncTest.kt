package com.example.data.sync

import androidx.datastore.preferences.core.edit
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.boot.BootGate
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.local.dao.EventLogDao
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.EventLogEntity
import com.example.data.sync.merge.FakeStableMerger
import com.example.saga.FindInfo
import com.example.saga.OwnBook
import com.example.saga.PackBook
import com.example.saga.SagaBook
import com.example.saga.SagaEngine
import com.example.saga.SagaRepository
import com.example.saga.SagaWrites
import com.example.saga.ShadeInfo
import com.example.saga.Stage
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternChoice
import com.example.saga.shared.LanternClass
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternPack
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.LanternStory
import com.example.saga.shared.canon
import com.example.saga.shared.newGame
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.replaceGame
import com.example.saga.shared.same
import com.example.saga.shared.withPack
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.ZoneId

private const val GAME = LanternSync.GAME_PATH
private const val HOUR = 3_600_000L
private const val START = 1_797_753_600_000L // 2026-12-20 08:00 UTC
private const val TODAY = 20261220
private val UTC: ZoneId = ZoneId.of("UTC")

private val BOOK = SagaBook(
    stages = listOf(Stage(1, "", listOf("a1", "a2")), Stage(2, "", listOf("b1", "b2")), Stage(3, "", List(40) { "c$it" })),
    shades = (1..3).map { ShadeInfo(stage = it, name = "S$it", arrives = "", falls = "") },
    finds = listOf("f1", "f2", "f3").map { FindInfo(it, "") },
)

private val MOSS = PackBook(SagaBook(stages = listOf(Stage(1, "", listOf("m1", "m2"))), shades = listOf(ShadeInfo(1, "M", arrives = "", falls = ""))), 1)

private fun LanternGame.tale(pack: String = LANTERN_ROAD): LanternStory = pack(pack)!!.story!!

private fun LanternGame.withTale(pack: String = LANTERN_ROAD, fn: (LanternStory) -> LanternStory): LanternGame =
    withPack(pack(pack)!!.let { it.copy(story = fn(it.story!!)) })

/** The same histories as the web app's tests/lantern-sync.test.js: devices over one fake Dropbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternSyncTest {
    private var now = START
    private val open = mutableListOf<Device>()
    private lateinit var savedClock: () -> Long
    private lateinit var savedZone: () -> ZoneId

    @Before fun setUp() {
        AppBootQuiesce.quiesce()
        savedClock = BootGate.clock
        savedZone = BootGate.zoneProvider
        BootGate.clock = { now }
        BootGate.zoneProvider = { UTC }
    }

    @After fun tearDown() {
        closeAll()
        BootGate.clock = savedClock
        BootGate.zoneProvider = savedZone
        AppBootQuiesce.quiesce()
    }

    private fun closeAll() {
        open.forEach { it.close() }
        open.clear()
    }

    private inner class World {
        val files = linkedMapOf<String, LanternFile>()
        val log = linkedMapOf<String, List<EventLogEntity>>()
        var uploads = 0
        var requests = 0
        private var rev = 0

        fun put(path: String, text: String) { files[path] = LanternFile(text, "r${++rev}") }
        fun wrapper() = Json.parseToJsonElement(files.getValue(GAME).text).jsonObject
        fun game() = (parseLantern(wrapper()["game"] ?: JsonNull) as LanternParse.Ok).game
        fun replace() = wrapper()["replace"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }
        fun copies() = files.keys.filter { it.startsWith("/lantern/bad-") }
        fun device(name: String) = Device(this, name).also { open += it }
    }

    private inner class Device(val w: World, val name: String) : LanternFiles, LinkMarks {
        var offline = false
        var loseAnswer = false
        var failText = false
        var failEvents = false
        var enabled = true
        var connected = true
        var beforeUpload: (suspend () -> Unit)? = null
        var afterDownload: (suspend () -> Unit)? = null
        /** Answers instead of the fake Dropbox. */
        var onUpload: (() -> Boolean)? = null
        val own = mutableListOf<EventLogEntity>()
        val kept = mutableListOf<String>()
        private val seen = HashSet<String>()

        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val coreDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        private val db = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).allowMainThreadQueries().build()
        private val logDao = object : EventLogDao by coreDb.eventLogDao() {
            override suspend fun getCountableLogsSync(from: Long, to: Long): List<EventLogEntity> {
                if (failEvents) throw IOException("no events")
                return coreDb.eventLogDao().getCountableLogsSync(from, to)
            }
        }
        val core = RpgRepository(
            coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), logDao,
            coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
            coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
            SyncDataStore(context), database = coreDb, hlc = DefaultHlcClock(1_000L) { }
        )
        private val store = LanternStore(db)
        val shelf = OwnBook(BOOK)
        val saga = SagaRepository(db, core, shelf, { UTC }, { 7L }, { name }) { connected }
        var mark: String? = null
        val lantern = LanternSync(store, this, { this }, { name }, { saga.takeIf { enabled } }, { text, damaged -> kept += if (damaged) "raw: $text" else text }, { connected })

        override suspend fun unlinkMark() = mark
        override suspend fun clearUnlinkMark(mark: String) { if (this.mark == mark) this.mark = null }

        init {
            runBlocking { core.insertCharacter(CharacterEntity(lvl = 2, xp = 10, gold = 5.0, mp = 25, updatedAt = 0L)) }
        }

        private fun request() {
            w.requests++
            if (offline) throw IOException("offline")
        }

        override suspend fun download(path: String): LanternFile? {
            request()
            return w.files[path].also { afterDownload?.invoke() }
        }

        override suspend fun upload(path: String, text: String, rev: String?): Boolean {
            request()
            beforeUpload?.let { beforeUpload = null; it() }
            onUpload?.let { return it() }
            if (w.files[path]?.rev != rev) return false
            w.put(path, text)
            w.uploads++
            if (loseAnswer) { loseAnswer = false; throw IOException("answer lost") }
            return true
        }

        override suspend fun put(path: String, text: String) {
            request()
            if (failText) throw IOException("no space")
            w.put(path, text)
        }

        suspend fun read(): Stored = store.read()
        suspend fun game(): LanternGame = read().game!!
        suspend fun story(pack: String = LANTERN_ROAD): LanternStory = game().tale(pack)
        suspend fun moss(): LanternPack = game().pack("moss")!!
        suspend fun local() = read().local

        suspend fun change(fn: (Stored) -> Stored) = SagaWrites.lock.withLock {
            val held = store.read()
            store.write(held, fn(held))
        }

        suspend fun events() {
            if (offline) return
            w.log[name] = own.toList()
            w.log.values.flatten().filter { seen.add(it.uid!!) }.forEach { core.insertImportedLog(it) }
        }

        suspend fun sync() {
            if (!connected) return
            events()
            lantern.step("token")
        }

        suspend fun create() = change { it.copy(game = newGame(START, "UTC", name, "own-$name")) }

        suspend fun start() {
            create()
            act { it.copy(prologueWalked = 1) }
        }

        suspend fun act(pack: String = LANTERN_ROAD, fn: (LanternStory) -> LanternStory) {
            now += 1000
            change { held ->
                val game = held.game ?: return@change held
                val next = game.withTale(pack) { fn(it).copy(at = maxOf(now, it.at + 1), dev = name) }
                held.copy(game = next, local = held.local.copy(playSeq = held.local.playSeq + 1))
            }
        }

        suspend fun walk(pack: String = LANTERN_ROAD) = act(pack) {
            val walked = it.walked + 1
            it.copy(walked = walked, choices = it.choices + LanternChoice("s$walked", name + now, now))
        }

        suspend fun tap(task: String) {
            now += 1000
            val e = EventLogEntity(timestamp = now, kind = "habitTap", taskId = task, uid = name + now, dev = name, direction = 1)
            own += e
            seen += e.uid!!
            core.insertImportedLog(e)
            count()
        }

        suspend fun count() = saga.collectEmbers()

        suspend fun disconnect() {
            connected = false
            mark = "disconnected"
            lantern.unlinkIfMarked()
        }

        suspend fun replace(copy: LanternGame) {
            now += 1000
            change { held ->
                val pending = if (connected || held.local.known != null) "p$now$name" else held.local.pending
                held.copy(game = replaceGame(held.game, copy, now, "new", UTC), local = held.local.copy(pending = pending))
            }
        }

        suspend fun import(copy: LanternGame) = assertTrue(saga.importSave(saga.saveText(copy)))

        fun breakGame() = db.openHelper.writableDatabase.execSQL("UPDATE game_head SET text = 'broken'")

        fun close() {
            db.close()
            coreDb.close()
        }
    }

    private fun taps(game: LanternGame, day: Int, task: String) =
        game.strikes.filter { it.day == day && it.task == task }.sumOf { it.hits.size.toLong() }

    private fun strikes(game: LanternGame, day: Int, task: String) =
        game.strikes.filter { it.day == day && it.task == task }.sumOf { row -> row.hits.sumOf { it.strikes } }

    private suspend fun equal(vararg devices: Device): Boolean {
        val games = devices.map { it.game() }
        return games.all { same(it, games[0]) }
    }

    private fun fresh() = newGame(START, "UTC", "a", "copy").withTale { it.copy(prologueWalked = 1) }

    private fun changed(text: String, key: String, value: Int): String {
        val wrapper = Json.parseToJsonElement(text).jsonObject
        val game = JsonObject(wrapper["game"]!!.jsonObject + (key to JsonPrimitive(value)))
        return JsonObject(wrapper + ("game" to game)).toString()
    }

    /** Two devices that have met: same game, walked 0. */
    private fun pair(body: suspend (w: World, a: Device, b: Device) -> Unit) = runBlocking {
        val w = World()
        val a = w.device("a")
        val b = w.device("b")
        a.start(); a.sync(); b.sync()
        body(w, a, b)
    }

    private fun alone(body: suspend (w: World) -> Unit) = runBlocking { body(World()) }

    @Test fun `play here, then there`() = pair { w, a, b ->
        a.walk(); a.tap("t"); a.sync(); b.sync()
        assertEquals("b has the story of a", 1L, b.story().walked)
        b.walk(); b.tap("t"); b.sync(); a.sync()
        assertEquals("a goes on where b was", 2L, a.story().walked)
        assertTrue(equal(a, b))
        assertEquals("both taps count once", 2L, strikes(a.game(), TODAY, "t"))
        assertFalse("nothing was dropped", a.local().continued || b.local().continued)
        assertEquals("the agreed form", listOf("format", "savedAt", "deviceId", "replace", "game"), w.wrapper().keys.toList())
        assertEquals("lantern-road", w.wrapper()["format"]!!.jsonPrimitive.content)
        assertEquals("b", w.wrapper()["deviceId"]!!.jsonPrimitive.content)
        assertNull(w.replace())
        assertTrue("the canonical text", w.files.getValue(GAME).text.endsWith("\"game\":${canon(b.game())}}"))
    }

    @Test fun `both offline, then both sync`() = pair { _, a, b ->
        a.offline = true; b.offline = true
        a.walk(); a.walk(); a.tap("t"); b.walk(); b.tap("t"); b.tap("u")
        a.sync()
        assertNotNull("the error is noted", a.local().lastError)
        assertEquals("the story stays", 2L, a.story().walked)
        a.offline = false; b.offline = false
        a.sync(); b.sync(); a.sync(); b.sync()
        assertEquals("the further story wins", 2L, b.story().walked)
        assertTrue(equal(a, b))
        assertTrue("the dropped one is told", b.local().continued)
        assertFalse("only there", a.local().continued)
        assertEquals("all taps are there", 2L, taps(a.game(), TODAY, "t"))
        assertEquals(1L, taps(a.game(), TODAY, "u"))
        assertNull("the error is gone", a.local().lastError)
    }

    @Test fun `a dropped story is told once`() = pair { w, a, b ->
        a.walk(); a.walk(); a.sync()
        b.walk(); b.tap("t")
        b.onUpload = { throw IOException("offline") }
        b.sync()
        assertTrue("told though the upload failed", b.local().continued)
        assertNotNull(b.local().lastError)
        b.change { it.copy(local = it.local.copy(continued = false)) }
        a.replace(fresh()); a.sync()
        b.onUpload = null
        b.sync()
        assertEquals(0L, b.story().walked)
        assertFalse("the story of a replaced by a is no loss of b", b.local().continued)
        assertTrue(w.uploads > 0)
    }

    @Test fun `first contact of two games`() = alone { w ->
        val a = w.device("a")
        val b = w.device("b")
        a.start(); a.walk(); b.start(); b.walk(); b.walk()
        a.sync()
        val id = w.game().gameId
        assertNotEquals("the first upload gives a new game id", "own-a", id)
        assertEquals(id, a.local().known)
        assertEquals(id, a.game().gameId)
        b.sync(); a.sync()
        assertEquals("the further game wins", 2L, a.story().walked)
        assertEquals("the id of the file stays", id, w.game().gameId)
        assertTrue(equal(a, b))
        assertEquals("b knows it", id, b.local().known)
        assertFalse("nothing was dropped at b", b.local().continued)
        assertFalse("a had sent its story, so no message", a.local().continued)
    }

    @Test fun `not started and no game`() = alone { w ->
        val a = w.device("a")
        val b = w.device("b")
        a.create(); a.tap("t"); a.sync()
        assertTrue("not uploaded", w.files.isEmpty())
        assertEquals("but counted", 1L, taps(a.game(), TODAY, "t"))
        b.sync()
        assertNull("no game anywhere: nothing", b.read().game)
        assertTrue(w.files.isEmpty())
    }

    @Test fun `conflict while uploading`() = pair { w, a, b ->
        a.walk(); b.tap("t")
        a.beforeUpload = { b.sync() }
        a.sync(); b.sync()
        assertEquals("the conflict is merged", 1L, b.story().walked)
        assertEquals(1L, taps(a.game(), TODAY, "t"))
        assertTrue(equal(a, b))
        a.walk()
        val before = w.uploads
        var tries = 0
        a.onUpload = { tries++; false }
        a.sync()
        assertEquals("at most 3 rounds", 3, tries)
        assertNotNull("then an error", a.local().lastError)
        assertEquals(before, w.uploads)
        a.onUpload = null
        a.sync()
        assertEquals("the next step brings it", 2L, w.game().tale().walked)
        assertNull(a.local().lastError)
    }

    @Test fun `answer lost after the upload of a replace`() = pair { w, a, b ->
        a.walk(); a.sync(); b.sync()
        a.replace(fresh())
        val pending = a.local().pending
        a.loseAnswer = true
        a.sync()
        assertNotNull(pending)
        assertEquals("pending stays until the upload is confirmed", pending, a.local().pending)
        assertEquals(pending, w.replace())
        b.sync(); b.walk(); b.sync()
        val epoch = w.game().epoch
        a.sync()
        assertEquals("not repeated: what b played since stays", 1L, a.story().walked)
        assertEquals(epoch, w.game().epoch)
        assertNull(a.local().pending)
        assertTrue(equal(a, b))
    }

    @Test fun `replace wins once`() = pair { _, a, b ->
        repeat(3) { a.walk() }
        a.tap("t"); a.sync(); b.sync()
        a.replace(fresh()); a.sync(); b.sync()
        assertEquals("b has the replaced story", 0L, b.story().walked)
        assertTrue(equal(a, b))
        assertNull("pending is gone", a.local().pending)
        assertEquals("the taps from before are not counted again", 0L, strikes(b.game(), TODAY, "t"))
        b.walk(); b.sync(); a.sync(); b.sync()
        assertEquals("later play stays", 1L, a.story().walked)
        assertTrue(equal(a, b))
    }

    @Test fun `force push`() = pair { w, a, b ->
        b.walk(); b.walk(); b.sync()
        a.tap("t")
        a.lantern.forcePush("token")
        assertEquals("the story of a is in Dropbox though b was further", 0L, w.game().tale().walked)
        assertNull(a.local().pending)
        b.sync(); a.sync()
        assertEquals("b takes it", 0L, b.story().walked)
        assertTrue(equal(a, b))
        assertEquals("days stay", 1, b.game().days.size)
        a.offline = true
        a.lantern.forcePush("token")
        assertNotNull("offline: it waits", a.local().pending)
        a.offline = false
        b.walk(); b.sync(); a.sync()
        assertEquals("and is done by the next step", 0L, w.game().tale().walked)
        val c = w.device("c")
        c.start(); c.tap("t")
        val from = c.game().strikeFrom
        c.lantern.forcePush("token")
        assertEquals("first contact merges by progress", w.game().gameId, c.local().known)
        assertTrue(c.game().strikeFrom <= from)
    }

    @Test fun `force push does not count a tap of another device again`() = pair { w, a, b ->
        b.tap("t"); b.sync()
        a.disconnect()
        b.lantern.forcePush("token")
        a.connected = true
        a.sync(); b.sync(); a.sync()
        for (game in listOf(a.game(), b.game(), w.game())) {
            assertEquals(listOf(LanternRow(TODAY, "t", listOf(LanternHit(1, "1", 0)))), game.strikes)
        }
    }

    @Test fun `taps after a force push stay under the cap`() = alone { w ->
        val c = w.device("c")
        c.start(); c.sync()
        repeat(3) { c.tap("t") }
        c.lantern.forcePush("token")
        repeat(2) { c.tap("t") }
        c.sync()
        assertEquals(3L, c.game().strikes.filter { it.day == TODAY && it.task == "t" }.sumOf { row -> row.hits.sumOf { it.strikes } })
    }

    @Test fun `a step begun before a disconnect links nothing`() = pair { w, a, b ->
        b.walk(); b.sync()
        a.sync()
        val runs = listOf<Pair<String, suspend () -> Unit>>(
            "step" to { a.lantern.step("token") }, "force push" to { a.lantern.forcePush("token") },
            "force pull" to { a.lantern.forcePull("token") },
        )
        for ((what, run) in runs) {
            // The disconnect came after the token was taken; its mark is still to be handled.
            a.connected = false
            a.mark = what
            val requests = w.requests
            run()
            assertNull(what, a.mark)
            assertNull(what, a.local().known)
            assertNull(what, a.local().lastError)
            assertEquals(what, requests, w.requests)
        }
    }

    @Test fun `force push of a game that is not started`() = alone { w ->
        val f = w.device("f")
        f.create(); f.lantern.forcePush("token")
        assertTrue("only the normal step", w.files.isEmpty())
        assertNull(f.local().pending)
    }

    @Test fun `force pull`() = pair { w, a, b ->
        a.walk(); a.sync()
        b.walk(); b.walk()
        val own = canon(b.game())
        val uploads = w.uploads
        val replaced = SagaWrites.replaced.value
        b.events()
        b.lantern.forcePull("token")
        val r = b.read()
        assertEquals("own is what Dropbox has", 1L, r.game!!.tale().walked)
        assertEquals(canon(w.game()), canon(r.game!!))
        assertEquals("nothing is uploaded", uploads, w.uploads)
        assertTrue("a safety copy is kept", b.kept.single().endsWith("\"game\":$own}"))
        assertEquals("the screens hear of it", replaced + 1, SagaWrites.replaced.value)
        assertEquals("the story counts as sent", r.local.playSeq, r.local.sentSeq)
        assertNull(r.local.pending)
        assertFalse(r.local.continued)
        b.walk()
        for (text in listOf("{\"format\":\"lantern-road\"", "{\"format\":\"lantern-road\",\"game\":{\"v\":2}}", "{\"format\":\"lantern-road\",\"game\":{\"v\":3}}")) {
            w.put(GAME, text)
            b.lantern.forcePull("token")
            assertEquals("own stays", 2L, b.story().walked)
            assertEquals(text, w.files.getValue(GAME).text)
        }
        w.files.clear()
        b.lantern.forcePull("token")
        assertEquals("no file: own stays", 2L, b.story().walked)
        assertTrue(w.files.isEmpty())
        assertEquals(1, b.kept.size)
    }

    @Test fun `disconnect in the middle of the step`() = pair { _, a, b ->
        b.walk(); b.sync()
        val link = a.local().linkNo
        a.afterDownload = { a.disconnect() }
        a.sync()
        a.afterDownload = null
        assertEquals("nothing is written after the download", 0L, a.story().walked)
        assertNull(a.local().known)
        assertEquals(link + 1, a.local().linkNo)
        assertNull(a.local().lastError)
        a.connected = true
        a.walk(); a.walk()
        a.beforeUpload = { a.disconnect() }
        a.sync()
        assertNull("nor after the upload", a.local().known)
        assertTrue(a.local().sentSeq < a.local().playSeq)
        a.connected = true
        a.sync(); b.sync()
        assertTrue("connected again: both the same", equal(a, b))
        assertEquals(2L, b.story().walked)
    }

    @Test fun `damaged file`() = pair { w, a, b ->
        val damaged = "{\"format\":\"lantern-road\",\"game\":{\"v\":1}}"
        w.put(GAME, damaged)
        a.failText = true
        a.sync()
        assertNotNull("no copy, no replacing", a.local().lastError)
        assertTrue(w.copies().isEmpty())
        assertEquals(damaged, w.files.getValue(GAME).text)
        a.failText = false
        a.onUpload = { throw IOException("offline") }
        a.sync(); now += 5; a.sync()
        assertEquals("one copy for one rev", 1, w.copies().size)
        a.onUpload = null
        a.sync()
        w.game()
        assertEquals("then it is replaced", 1, w.copies().size)
        b.sync(); a.sync()
        assertTrue("b follows", equal(a, b))
        w.put(GAME, "nonsense")
        now += 5
        a.beforeUpload = { now += 5; w.put(GAME, "other nonsense") }
        a.sync()
        w.game()
        assertEquals("replaced only while it is the same", 3, w.copies().size)
    }

    @Test fun `newer file`() = pair { w, a, _ ->
        a.walk()
        val good = w.files.getValue(GAME).text
        for ((task, text) in listOf("t2" to changed(good, "v", 3), "t3" to changed(changed(good, "v", 1), "content", 99))) {
            w.put(GAME, text)
            val uploads = w.uploads
            a.tap("t"); a.sync()
            assertTrue("it is noted", a.local().newer)
            assertEquals("nothing is written", uploads, w.uploads)
            assertEquals(text, w.files.getValue(GAME).text)
            assertEquals(1, w.files.size)
            a.tap(task)
            assertTrue("own is not counted while newer", a.game().strikes.none { it.task == task })
            w.put(GAME, good)
            a.sync()
            assertFalse("a readable file ends it", a.local().newer)
            assertEquals(1L, a.story().walked)
            assertEquals("and it is counted then", 1L, taps(a.game(), TODAY, task))
        }
        w.put(GAME, changed(good, "v", 3))
        a.sync()
        assertTrue(a.local().newer)
        a.disconnect()
        assertFalse("a disconnect ends it too", a.local().newer)
    }

    @Test fun `no idle uploads`() = pair { w, a, b ->
        a.walk(); a.tap("t"); b.tap("u")
        repeat(3) { a.sync(); b.sync() }
        val uploads = w.uploads
        val before = listOf(a.read(), b.read())
        repeat(20) { now += 60_000; a.sync(); b.sync() }
        assertEquals("no local change either", before, listOf(a.read(), b.read()))
        repeat(20) { now += 3 * HOUR; a.sync(); b.sync() }
        assertEquals("same content: no upload in 80 steps, also over days", uploads, w.uploads)
    }

    @Test fun `off and no events`() = pair { w, a, _ ->
        a.walk()
        val requests = w.requests
        a.enabled = false
        a.sync(); a.lantern.forcePush("token"); a.lantern.forcePull("token")
        assertEquals("off: no request", requests, w.requests)
        a.enabled = true
        a.events()
        a.failEvents = true
        a.lantern.step("token")
        assertNotNull("no events: an error", a.local().lastError)
        assertEquals("and no upload", 0L, w.game().tale().walked)
    }

    @Test fun `the class goes to the character`() = pair { _, a, b ->
        a.change { it.copy(game = it.game!!.copy(heroClass = LanternClass("Mage", 0, 0))) }
        a.sync(); b.sync()
        val character = b.core.getCharacterSync()
        assertEquals("Mage", character.cls)
        b.sync()
        assertEquals("written once", character.updatedAt, b.core.getCharacterSync().updatedAt)
    }

    @Test fun `a waiting replace wins over a file that was made again`() = pair { w, a, b ->
        a.walk(); a.tap("t"); a.sync(); b.sync()
        a.replace(fresh())
        a.tap("t")
        val epoch = a.game().epoch
        w.files.clear()
        b.sync()
        val id = w.game().gameId
        assertNotEquals("the file has a new id", id, a.local().known)
        a.sync()
        assertEquals("the replace wins", 0L, w.game().tale().walked)
        assertTrue(w.game().epoch > epoch)
        assertEquals("the id of the file stays", id, w.game().gameId)
        assertEquals(id, a.local().known)
        assertNull(a.local().pending)
        assertEquals("only the tap after it strikes, once", 1L, strikes(a.game(), TODAY, "t"))
        b.sync(); a.sync()
        assertTrue(equal(a, b))
    }

    @Test fun `without a replace a file that was made again is merged as usual`() = pair { w, a, b ->
        a.walk(); a.sync()
        w.files.clear()
        b.walk(); b.walk(); b.walk(); b.sync()
        a.sync()
        assertEquals("the further game wins", 3L, a.story().walked)
        assertEquals(w.game().gameId, a.local().known)
    }

    @Test fun `an old replace never undoes a newer one`() = pair { w, a, b ->
        a.replace(fresh())
        val old = a.local().pending
        a.loseAnswer = true
        a.sync(); b.sync()
        b.walk()
        b.onUpload = { throw IOException("offline") }
        b.lantern.forcePush("token")
        val newer = b.local().pending
        b.onUpload = null
        b.sync()
        assertEquals("newest first", "$newer $old", w.replace())
        val epoch = w.game().epoch
        a.sync()
        assertNull(a.local().pending)
        assertEquals("the newer one stays", 1L, a.story().walked)
        assertEquals(epoch, w.game().epoch)
        b.walk(); b.sync()
        assertEquals("a normal upload keeps the marks", "$newer $old", w.replace())
    }

    @Test fun `the file keeps the last 10 marks`() = pair { w, a, _ ->
        val marks = List(12) {
            a.replace(fresh())
            a.local().pending!!.also { a.sync() }
        }
        assertEquals(marks.asReversed().take(10).joinToString(" "), w.replace())
    }

    @Test fun `force pull at the first contact is a normal step`() = pair { w, a, _ ->
        a.walk(); a.sync()
        val c = w.device("c")
        c.start(); c.walk(); c.walk()
        c.lantern.forcePull("token")
        assertEquals("the further game wins", 2L, w.game().tale().walked)
        assertEquals(w.game().gameId, c.local().known)
        assertTrue("nothing was replaced", c.kept.isEmpty())
    }

    @Test fun `force pull replaces an own game that can't be read`() = pair { w, a, _ ->
        a.breakGame()
        a.sync()
        assertNotNull("the normal step does not", a.local().lastError)
        assertTrue(a.read().broken)
        a.lantern.forcePull("token")
        assertTrue(same(w.game(), a.game()))
        assertEquals("its text is kept", listOf("raw: broken"), a.kept)
        assertNull(a.local().lastError)
    }

    @Test fun `force pull repairs an own game that can't be read before the first contact`() = pair { w, _, _ ->
        val c = w.device("c")
        c.create()
        c.breakGame()
        assertNull(c.local().known)
        c.lantern.forcePull("token")
        assertTrue(same(w.game(), c.game()))
        assertEquals("its text is kept", listOf("raw: broken"), c.kept)
        assertNull(c.local().lastError)
    }

    @Test fun `a wrapper that the web can't read is damaged`() = pair { w, a, _ ->
        val good = w.files.getValue(GAME).text
        val bad = listOf(
            "{\"x\":\"a\tb\"," to "a raw control character", "{\"x\":word," to "an unquoted word",
            "{\"x\":01," to "a number like 01", "{\"x\":+1," to "a plus", "{\"x\":.5," to "no leading digit",
            "{\"x\":1.," to "no decimal digit", "{\"x\":NaN," to "NaN", "{\"x\":[1,]," to "a trailing comma",
            "{x:1," to "an unquoted key", "{" + 11.toChar() to "another space",
        )
        for ((head, what) in bad) {
            now += 5
            val copies = w.copies().size
            w.put(GAME, head + good.drop(1))
            a.sync()
            assertEquals(what, copies + 1, w.copies().size)
        }
        now += 5
        val copies = w.copies().size
        w.put(GAME, "{\"x\":[-0.5e+3,true,false,null,\"\\t\"]," + good.drop(1))
        a.sync()
        assertEquals("plain JSON is fine", copies, w.copies().size)
    }

    @Test fun `a new replace during an upload stays`() = pair { w, a, _ ->
        a.walk(); a.sync()
        a.replace(fresh())
        val first = a.local().pending
        a.beforeUpload = { a.replace(fresh()) }
        a.sync()
        val second = a.local().pending
        assertNotNull("the newer one waits", second)
        assertNotEquals(first, second)
        assertEquals(first, w.replace())
        a.sync()
        assertNull(a.local().pending)
        assertEquals("$second $first", w.replace())
    }

    @Test fun `a lost unlink is done before anything else`() = pair { _, a, _ ->
        val runs = listOf<Pair<String, suspend () -> Unit>>(
            "step" to { a.lantern.step("token") }, "force push" to { a.lantern.forcePush("token") },
            "force pull" to { a.lantern.forcePull("token") }, "game off" to { a.enabled = false; a.lantern.step("token") },
        )
        for ((what, run) in runs) {
            val link = a.local().linkNo
            a.mark = what
            run()
            assertEquals(what, link + 1, a.local().linkNo)
            assertNull(what, a.mark)
        }
    }

    @Test fun `a disconnect frees a game that waited for the update, without a login`() = pair { w, a, _ ->
        a.walk(); a.sync()
        w.put(GAME, changed(w.files.getValue(GAME).text, "v", 99))
        a.sync()
        assertTrue(a.local().newer)
        a.lantern.unlinkIfMarked()
        assertTrue("nothing without a mark", a.local().newer)
        val requests = w.requests
        a.mark = "disconnected"
        a.lantern.unlinkIfMarked()
        assertFalse(a.local().newer)
        assertNull(a.local().known)
        assertNull(a.mark)
        assertEquals(requests, w.requests)
    }

    @Test fun `a mark set while a step runs stops its writes`() = pair { _, a, b ->
        b.walk(); b.sync()
        a.afterDownload = { a.mark = "other account" }
        a.sync()
        assertEquals(0L, a.story().walked)
        assertNull(a.local().lastError)
        assertEquals("the next step does the unlink", "other account", a.mark)
    }

    @Test fun `force push while the game is off is done later`() = pair { w, a, b ->
        b.walk(); b.sync()
        a.enabled = false
        val requests = w.requests
        a.lantern.forcePush("token")
        assertNotNull(a.local().pending)
        assertEquals("off: no request", requests, w.requests)
        a.enabled = true
        a.sync()
        assertEquals("the story of a wins", 0L, w.game().tale().walked)
        assertNull(a.local().pending)
    }

    @Test fun `an import waits for the sync`() = pair { w, a, _ ->
        a.walk(); a.sync()
        a.connected = false
        a.import(fresh())
        assertNotNull("not connected now, but the file is known", a.local().pending)
        a.connected = true
        a.sync()
        assertEquals(0L, w.game().tale().walked)
        val c = w.device("c")
        c.import(fresh())
        assertNotNull("connected", c.local().pending)
        val d = w.device("d")
        d.connected = false
        d.import(fresh())
        assertNull("neither", d.local().pending)
    }

    @Test fun `a good step without any game clears the error`() = alone { w ->
        val a = w.device("a")
        a.offline = true
        a.sync()
        assertNotNull(a.local().lastError)
        a.offline = false
        a.sync()
        assertNull(a.local().lastError)
        assertNull(a.read().game)
    }

    private fun v1(change: Map<String, JsonPrimitive> = emptyMap()): JsonObject {
        val file = javaClass.getResourceAsStream("/lantern/backup-with-game.json")!!.readBytes().toString(Charsets.UTF_8)
        val game = Json.parseToJsonElement(file).jsonObject.getValue("lantern").jsonObject
        assertEquals("1", game.getValue("v").jsonPrimitive.content)
        return JsonObject(game + ("story" to JsonObject(game.getValue("story").jsonObject + change)))
    }

    private fun wrapped(game: JsonObject) = "{\"format\":\"lantern-road\",\"savedAt\":1,\"deviceId\":\"old\",\"replace\":null,\"game\":$game}"

    private fun gameOf(v1: JsonObject) = (parseLantern(v1) as LanternParse.Ok).game

    @Test fun `a file of version 1 meets a game of version 2`() = alone { w ->
        val old = gameOf(v1())
        val a = w.device("a")
        w.put(GAME, wrapped(v1()))
        a.start(); a.tap("t"); a.sync()
        assertEquals("first contact: the further story of the file", old.tale().walked, a.story().walked)
        assertEquals("the file is version 2 now", "2", w.wrapper()["game"]!!.jsonObject["v"]!!.jsonPrimitive.content)
        assertTrue(same(w.game(), a.game()))
        assertEquals("the own tap stays", 1L, taps(a.game(), TODAY, "t"))
        // Somebody deleted the file and a device with 1.11 made it again, further on the road.
        w.put(GAME, wrapped(v1(mapOf("walked" to JsonPrimitive(old.tale().walked + 1)))))
        a.sync()
        assertEquals(old.tale().walked + 1, a.story().walked)
        assertEquals("days and strikes of both", 1L, taps(a.game(), TODAY, "t"))
        assertTrue(old.strikes.all { row -> a.game().strikes.any { it.day == row.day && it.task == row.task } })
    }

    @Test fun `a file of version 2 meets a game that was version 1`() = alone { w ->
        val a = w.device("a")
        val b = w.device("b")
        val old = gameOf(v1())
        // Both had the same game in 1.11; a was updated first and has played on.
        for (d in listOf(a, b)) d.change { it.copy(game = old, local = it.local.copy(known = old.gameId)) }
        a.saga.installPack("moss", 1, "Moss", "Ann", 1)
        a.walk(); a.tap("t"); a.sync()
        b.tap("u"); b.sync(); a.sync()
        assertTrue(equal(a, b))
        assertEquals(old.tale().walked + 1, b.story().walked)
        assertTrue(b.moss().on)
        assertEquals(1L, taps(a.game(), TODAY, "t"))
        assertEquals(1L, taps(a.game(), TODAY, "u"))
        assertFalse("nothing was dropped at b", b.local().continued)
    }

    /** a has the files of the package, b does not. */
    private fun mossPair(body: suspend (w: World, a: Device, b: Device) -> Unit) = pair { w, a, b ->
        a.shelf.books.value += "moss" to MOSS
        assertTrue(a.saga.installPack("moss", 1, "Moss", "Ann", 1))
        assertTrue(a.saga.activatePack("moss"))
        a.act("moss") { it.copy(prologueWalked = 1) }
        a.walk("moss"); a.sync(); b.sync()
        body(w, a, b)
    }

    @Test fun `a package on two devices`() = mossPair { _, a, b ->
        assertTrue(equal(a, b))
        assertEquals(1L, b.story("moss").walked)
        assertFalse("b only received", b.local().continued)
        b.tap("t"); b.sync(); a.sync()
        assertEquals("without the files it strikes too", 1L, taps(a.game(), TODAY, "t"))
        assertTrue(equal(a, b))
        a.offline = true; b.offline = true
        a.walk("moss"); b.walk("moss"); b.walk("moss")
        a.offline = false; b.offline = false
        b.sync(); a.sync(); b.sync()
        assertEquals("the further story of the package wins", 3L, a.story("moss").walked)
        assertTrue(equal(a, b))
        assertTrue("told where one was dropped", a.local().continued)
        assertFalse(b.local().continued)
        assertEquals("The Lantern Road is untouched", 0L, a.story().walked)
    }

    @Test fun `a story of any package that came by sync counts as sent`() = mossPair { _, a, b ->
        b.connected = false
        b.walk("moss")
        a.walk("moss"); a.walk("moss"); a.sync()
        b.connected = true
        b.onUpload = { throw IOException("offline") }
        b.sync()
        assertTrue("told once", b.local().continued)
        assertEquals(b.local().playSeq, b.local().sentSeq)
    }

    @Test fun `an uninstall arrives by sync`() = mossPair { _, a, b ->
        assertTrue(a.saga.uninstallPack("moss"))
        a.sync(); b.sync()
        assertFalse(b.moss().on)
        assertEquals("the memory stays", 1L, b.story("moss").walked)
        assertTrue(equal(a, b))
        a.saga.installPack("moss", 1, "Moss", "Ann", 1)
        a.sync(); b.sync()
        assertTrue(b.moss().on)
        assertEquals("installed again it goes on", 1L, b.story("moss").walked)
    }

    @Test fun `a forgotten story does not come back, a force push brings all packages`() = mossPair { w, a, b ->
        b.offline = true
        assertTrue(a.saga.forgetPack("moss") {})
        a.sync()
        w.files.clear() // b makes the file again, still with the story
        b.offline = false
        b.sync()
        assertNotNull(w.game().pack("moss")!!.story)
        a.sync(); b.sync()
        assertNull(a.moss().story)
        assertNull(b.moss().story)
        assertTrue(equal(a, b))
        b.saga.installPack("moss", 1, "Moss", "Ann", 1)
        b.sync(); a.sync()
        assertEquals("a new install starts at the beginning", 0L, a.story("moss").walked)
        b.lantern.forcePush("token")
        a.sync(); b.sync()
        assertTrue(a.moss().on)
        assertTrue(equal(a, b))
    }

    @Test fun `a waiting push wins over a side that forgot the story`() = mossPair { w, a, b ->
        a.saga.forgetPack("moss") {}
        a.sync()
        b.lantern.forcePush("token")
        assertEquals(1L, w.game().tale("moss").walked)
        a.sync(); b.sync()
        assertEquals(1L, a.story("moss").walked)
        assertTrue(equal(a, b))
    }

    /** The web test does 200 runs; here every device has two real databases, so it is slow. */
    @Test fun `random histories`() = runBlocking {
        var tapsDone = 0
        var uploads = 0
        for (run in 1..RUNS) {
            val w = World()
            tapsDone += randomRun(run, w)
            uploads += w.uploads
            closeAll()
        }
        assertTrue("the histories are not empty: $tapsDone taps, $uploads uploads", tapsDone > RUNS && uploads > RUNS)
    }

    /** Returns the number of taps that were checked. */
    private suspend fun randomRun(run: Int, w: World): Int {
        now = START
        var s = (run * 7919).toUInt()
        fun random(n: Int): Int {
            s = s * 1103515245u + 12345u
            return ((s.toULong() * n.toULong()) shr 32).toInt()
        }
        val all = listOf("a", "b", "c").map { w.device(it) }
        val online = run % 2 == 0
        var replaced = false
        for (d in all) { d.start(); d.connected = online }
        if (online) for (d in all) d.sync()
        repeat(12) {
            val d = all[random(3)]
            now += random(8) * HOUR
            when (random(9)) {
                0, 1, 2 -> d.tap("t${random(2)}")
                3 -> d.walk()
                4 -> { d.loseAnswer = d.connected && random(2) == 0; d.sync(); d.loseAnswer = false }
                5 -> {
                    val other = all[(all.indexOf(d) + 1) % 3]
                    d.beforeUpload = { other.sync() }
                    d.sync()
                    d.beforeUpload = null
                }
                6 -> if (!online && random(2) == 0) d.disconnect()
                7 -> if (run % 3 == 0 && random(2) == 0) {
                    replaced = true
                    d.events()
                    if (d.connected) d.lantern.forcePush("token") else d.replace(d.game())
                }
                else -> { d.connected = true; d.sync() }
            }
            if (online) repeat(2) { for (x in all) x.sync() }
        }
        val best = all.maxOf { it.story().walked }
        for (d in all) d.connected = true
        repeat(3) { for (d in all) d.sync() }
        val before = w.uploads
        for (d in all) d.sync()
        assertEquals("run $run: then nothing is uploaded any more", before, w.uploads)
        val game = all[0].game()
        assertTrue("run $run: all devices and the file end the same", equal(*all.toTypedArray()) && same(game, w.game()))
        if (replaced) return 0
        assertTrue("run $run: no progress is lost", game.tale().walked >= best)
        val events = all.flatMap { it.own }
        for ((key, group) in events.groupBy { SagaEngine.dayOf(it.timestamp, UTC) to it.taskId!! }) {
            val (day, task) = key
            val want = minOf(3L, group.size.toLong())
            assertEquals("run $run: no tap is lost", want, taps(game, day, task))
            if (online) assertEquals("run $run: every tap counts once", want, strikes(game, day, task))
            else assertTrue("run $run: no tap counts twice", strikes(game, day, task) <= want)
        }
        return events.size
    }

    private companion object {
        const val RUNS = 6
    }
}

/** The sync code around the step: rounds, force actions, first connect and the link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternSyncGlueTest : Wp89TestBase() {
    @Test fun `a token of a login that is gone is not logged in`() = runBlocking {
        val d = device89()
        d.link()
        val token = d.manager.activeAccessTokenChecked()!!
        assertTrue(SyncManager.stillLoggedIn(token, d.syncDataStore))
        d.syncDataStore.markLinked("two")
        assertFalse("another account", SyncManager.stillLoggedIn(token, d.syncDataStore))
        d.syncDataStore.clearForDisconnect()
        assertFalse("disconnected", SyncManager.stillLoggedIn(token, d.syncDataStore))
    }

    @Test fun `a new unlink mark is collected and a failing unlink does not end it`() = runBlocking {
        val ds = device89().syncDataStore
        ds.markLinked("one")
        val seen = Channel<String>(Channel.UNLIMITED)
        val collecting = launch {
            collectUnlinks(ds.unlinkMarks) {
                val mark = ds.unlinkMark()!!
                seen.send(mark)
                throw IOException("no space")
            }
        }
        try {
            val first = withTimeout(5_000) { seen.receive() }
            ds.clearForDisconnect()
            assertNotEquals("the new mark after a failed unlink", first, withTimeout(5_000) { seen.receive() })
            assertTrue(collecting.isActive)
        } finally {
            collecting.cancel()
        }
    }

    private val calls = mutableListOf<String>()

    private fun force(d: Wp89Device) = ForceOpsEngine(
        internals = d.manager,
        syncDataStore = d.syncDataStore,
        localSubset = { d.manager.buildLocalSnapshot() },
        isConfigured = { true },
        gameForcePush = { calls += "push" },
        gameForcePull = { calls += "pull"; error("no") },
    )

    private fun connect(d: Wp89Device, empty: Boolean = false) =
        FirstConnect(d.manager, force(d), { d.manager.buildLocalSnapshot() }, { empty }, { calls += "step" })

    @Test fun `force push and pull reach the game`() = runBlocking {
        val d = device89()
        d.link()
        seedRemote(state())
        assertEquals(SyncResult.Ok, force(d).forcePush())
        assertEquals("a failure of the game is not one of the tasks", SyncResult.Ok, force(d).forcePull())
        assertEquals(listOf("push", "pull"), calls)
        assertNull(d.syncDataStore.lastSyncError.first())
    }

    @Test fun `not when the task part failed`() = runBlocking {
        val d = device89()
        d.link()
        assertTrue("nothing to pull", force(d).forcePull() is SyncResult.Error)
        seedRemote(state(task("r", "Remote", 5)))
        val refused = connect(d, empty = true).resolveFirstConnect(FirstConnectChoice.PushThisDevice)
        assertTrue("an empty device", FirstConnect.isEmptyLocalRefusal(refused))
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `first connect takes the normal step for both choices`() = runBlocking {
        val d = device89()
        d.link()
        seedRemote(state(task("r", "Remote", 5)))
        assertEquals(SyncResult.Ok, connect(d).resolveFirstConnect(FirstConnectChoice.PullFromDropbox))
        assertEquals(SyncResult.Ok, connect(d).resolveFirstConnect(FirstConnectChoice.PushThisDevice))
        assertEquals(listOf("step", "step"), calls)
    }

    @Test fun `disconnect and another account leave the unlink mark, the same account does not`() = runBlocking {
        val ds = device89().syncDataStore
        ds.markLinked("one")
        ds.clearUnlinkMark(ds.unlinkMark()!!)
        ds.markLinked("one")
        assertNull("the same account: the link stays", ds.unlinkMark())
        ds.markLinked("two")
        val another = ds.unlinkMark()
        assertNotNull("another account", another)
        assertEquals("two", ds.getAccountId())
        ds.clearForDisconnect()
        assertNotEquals("a disconnect", another, ds.unlinkMark())
        assertNull(ds.getAccountId())
        ds.clearUnlinkMark(another!!)
        assertNotNull("a newer mark stays", ds.unlinkMark())
    }

    @Test fun `the game's files go up as they are, checked`() = runBlocking {
        val d = device89()
        d.link()
        val files = DropboxLanternFiles("access-dev-a")
        assertNull(files.download(GAME))
        assertTrue(files.upload(GAME, "{\"game\":1}", null))
        assertFalse("there is a file already", files.upload(GAME, "{}", null))
        val file = files.download(GAME)!!
        assertEquals("{\"game\":1}", file.text)
        assertTrue(files.upload(GAME, "{}", file.rev))
        assertFalse("no longer the same", files.upload(GAME, "{}", file.rev))
        files.put("/lantern/bad-1.json", "x")
        assertEquals("x", fake.lanternFiles.getValue("/lantern/bad-1.json").content)
    }

    @Test fun `a round syncs the game, its error stays with the game`() = runBlocking {
        val d = device89()
        d.link()
        val db = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = LanternStore(db)
            val game = newGame(START, "UTC", "dev-a", "own")
            store.write(Stored(), Stored(game.withTale { it.copy(prologueWalked = 1) }))
            val saga = SagaRepository(db, d.repository, OwnBook(BOOK), { UTC }, { 7L }, { "dev-a" }) { true }
            val lantern = LanternSync(store, d.syncDataStore, { DropboxLanternFiles(it) }, { "dev-a" }, { saga }, { _, _ -> }, { true })
            val manager = SyncManager(
                context, d.repository, d.syncDataStore, d.tokens,
                merger = FakeStableMerger(), hlcClock = d.hlc, roundSteps = listOf(LanternStep(lantern)), sleeper = {},
            )
            assertEquals(SyncResult.Ok, manager.sync())
            assertTrue(fake.lanternFiles.containsKey(GAME))
            assertNull(store.read().local.lastError)
            fake.scriptNext("/2/files/download", 400, "{}")
            lantern.step("access-dev-a")
            assertNotNull(store.read().local.lastError)
            assertNull(d.syncDataStore.lastSyncError.first())
        } finally {
            db.close()
        }
    }
}

/** The other writes that clear the login: each leaves the unlink mark too. */
class GameUnlinkMarkTest : com.example.startup.StartupTestBase() {
    @Test fun `another app key leaves the mark`() = runBlocking {
        h.prefs.edit { it[SyncKeys.APP_KEY_OF_DATA] = "the-old-key" }
        assertNull(h.ds.unlinkMark())
        assertTrue(h.appKeyMigration().runIfNeeded())
        assertNotNull(h.ds.unlinkMark())
    }

    @Test fun `a copy restored on a new phone leaves the mark`() = runBlocking {
        h.prefs.edit {
            it[SyncKeys.APP_KEY_OF_DATA] = com.example.data.sync.auth.DropboxConfigRule.TEST_APP_KEY
            it[SyncDataStore.DEVICE_ID] = "dev-oldphone"
        }
        assertNull(h.ds.unlinkMark())
        assertTrue(h.launch(dbExisted = true, dsHadKeys = true))
        assertNotNull(h.ds.unlinkMark())
    }
}
