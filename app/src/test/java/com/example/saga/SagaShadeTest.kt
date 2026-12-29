package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.boot.BootGate
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.EventLogEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.SyncDataStore
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternOpen
import com.example.saga.shared.pack
import com.example.saga.shared.withPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SagaShadeTest {

    private val day = 86_400_000L
    private val start = 1_792_144_800_000L
    private var nowMs = start

    private lateinit var coreDb: AppDatabase
    private lateinit var sagaDb: LanternDatabase
    private lateinit var core: RpgRepository
    private lateinit var saga: SagaRepository
    private lateinit var savedClock: () -> Long
    private lateinit var savedZone: () -> ZoneId

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        savedClock = BootGate.clock
        savedZone = BootGate.zoneProvider
        BootGate.clock = { nowMs }
        BootGate.zoneProvider = { ZoneId.of("UTC") }
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Default executors: withTransaction deadlocks on a same-thread transaction executor.
        coreDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sagaDb = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).allowMainThreadQueries().build()
        core = RpgRepository(
            coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), coreDb.eventLogDao(),
            coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
            coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
            SyncDataStore(context), database = coreDb, hlc = DefaultHlcClock(1_000L) { }
        )
        runBlocking {
            core.insertCharacter(CharacterEntity(lvl = 2, xp = 10, gold = 5.0, mp = 25, updatedAt = 0L))
        }
        saga = repo(seed = 42L)
    }

    @After
    fun tearDown() {
        sagaDb.close()
        coreDb.close()
        BootGate.clock = savedClock
        BootGate.zoneProvider = savedZone
        AppBootQuiesce.quiesce()
    }

    private fun repo(seed: Long) = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { seed })

    private fun scene(id: String, choice: Choice = Choice(id = "on", text = "Go", result = Outcome("Done."))) =
        Scene(id = id, title = "T $id", text = "You.", choices = listOf(choice))

    private val leap = Choice(
        id = "leap", text = "Leap", roll = Roll("might", 9),
        triumph = Outcome("Over."), cost = Outcome("Wet."), setback = Outcome("Splash."),
    )

    private val book = SagaBook(
        title = "Tiny",
        prologue = listOf("p1"),
        stages = listOf(Stage(1, "One", listOf("r1", "r2")), Stage(2, "Two", listOf("r3", "r4"))),
        comeback = "cb", welcomeBack = "wb", roadGoesOn = "end",
        classes = listOf(
            ClassInfo("Warrior", "might", "l", "f", "s"), ClassInfo("Mage", "wit", "l", "f", "s"),
            ClassInfo("Ranger", "grit", "l", "f", "s"), ClassInfo("Bard", "heart", "l", "f", "s"),
        ),
        scenes = listOf(scene("p1"), scene("r1", leap), scene("r2"), scene("r3"), scene("r4"), scene("cb"), scene("wb"), scene("end")),
        shades = listOf(ShadeInfo(1, "Fog", arrives = "It comes.", falls = "{task} did it."), ShadeInfo(2, "Tangle", arrives = "a", falls = "f {task}")),
        finds = listOf(FindInfo("a", "Find a"), FindInfo("b", "Find b")),
    )

    private var n = 0
    private fun complete(task: String, type: String = "todo", at: Long = nowMs, streak: Int? = null) = runBlocking {
        core.insertImportedLog(
            EventLogEntity(timestamp = at, kind = "complete", taskType = type, taskId = task, taskTitle = "Task $task", streak = streak, uid = "u${n++}", dev = "other"),
        )
    }

    private fun daily(id: String, done: Boolean, streak: Int = 0) = runBlocking {
        core.insertTask(TaskEntity(id = id, type = "daily", title = "Daily $id", done = done, streak = streak, createdAt = 0L, updatedAt = 0L))
    }

    private fun view() = runBlocking { saga.view.first() }

    private suspend fun play(choice: String = "on") {
        saga.openNext()
        saga.choose(choice, false, emptyMap())
        saga.finishScene()
    }

    private suspend fun toTheRoad() {
        saga.collectEmbers()
        play()
        saga.chooseClass("Warrior")
    }

    @Test
    fun `the book is playable`() = assertEquals(emptyList<String>(), SagaContent.validate(book))

    @Test
    fun `a shade stands from the start and tasks wear it down`() = runBlocking {
        saga.collectEmbers()
        assertEquals("Fog", view().shade!!.name)
        assertEquals(15, view().shade!!.health)
        complete("a")
        val c = saga.collectEmbers()
        assertEquals(3, c.strikes)
        assertEquals(3, c.damage)
        assertEquals(nowMs, c.newestAt)
        assertEquals(1, c.embers)
        assertEquals("the same log again", Collected(), saga.collectEmbers())
        assertEquals(listOf("Task a"), view().today.strikes.map { it.title })
    }

    @Test
    fun `the last scene of a stage stays shut until the shade falls`() = runBlocking {
        toTheRoad()
        play("leap")
        complete("a")
        saga.collectEmbers()
        assertTrue((view().next as NextStep.Road).guarded)
        saga.openNext()
        assertNull(view().scene)
        assertEquals("no ember is taken", 1, view().embers)

        ("bcde").forEach { complete(it.toString()) }
        val c = saga.collectEmbers()
        assertTrue(c.fell)
        assertTrue(view().shade!!.fallen)
        assertEquals("\u201cTask e\u201d did it.", view().shade!!.text)
        assertFalse((view().next as NextStep.Road).guarded)
        play()
        assertEquals("Tangle", view().shade!!.name)
        assertEquals(1, view().fallen.size)
    }

    @Test
    fun `left over strikes help against the next shade up to half`() = runBlocking {
        toTheRoad()
        play("leap")
        ("abcdefghijkl").forEach { complete(it.toString()) }
        saga.collectEmbers()
        assertTrue(view().shade!!.fallen)
        play()
        assertEquals("Tangle", view().shade!!.name)
        assertEquals(view().shade!!.health / 2, view().shade!!.damage)
        assertFalse(view().shade!!.fallen)
    }

    @Test
    fun `an untouched shade fits itself to history that arrives later`() = runBlocking {
        saga.collectEmbers()
        ("abcd").forEach { complete(it.toString(), at = nowMs - day) }
        saga.collectEmbers()
        assertEquals(36, view().shade!!.health)
        assertEquals("history does not strike", 0, view().shade!!.damage)
        complete("e")
        saga.collectEmbers()
        ("fghijklmn").forEach { complete(it.toString(), at = nowMs - 2 * day) }
        saga.collectEmbers()
        assertEquals("once struck it keeps its size", 36, view().shade!!.health)
    }

    @Test
    fun `all dailies due today give one bonus, yesterdays ticks give none`() = runBlocking {
        daily("d1", done = true)
        daily("d2", done = true)
        complete("d1", "daily", at = nowMs - day)
        complete("d2", "daily", at = nowMs - day)
        assertFalse("ticks of yesterday, before the new day began", saga.collectEmbers().fullLantern)
        complete("d1", "daily")
        assertFalse(saga.collectEmbers().fullLantern)
        complete("d2", "daily")
        val c = saga.collectEmbers()
        assertTrue(c.fullLantern)
        assertEquals(2 + 3, c.strikes)
        assertFalse(saga.collectEmbers().fullLantern)
        assertTrue(view().today.fullLantern)
    }

    @Test
    fun `the third task of a day brings one find and none repeats before all are found`() = runBlocking {
        saga.collectEmbers()
        val found = mutableListOf<String>()
        repeat(2) { d ->
            ("abc").forEach { complete("$it$d") }
            assertTrue(saga.collectEmbers().find)
            found += view().today.find!!.text
            complete("x$d")
            assertFalse(saga.collectEmbers().find)
            nowMs += day
        }
        assertEquals(setOf("Find a", "Find b"), found.toSet())
        assertEquals(2, view().finds.size)
    }

    @Test
    fun `one vow per stage, it strikes double and stands with the hero`() = runBlocking {
        toTheRoad()
        daily("d1", done = false)
        daily("d2", done = false)
        saga.vow("d1")
        saga.vow("d2")
        assertEquals("Daily d1", view().shade!!.vow)
        saga.openNext()
        assertNull("not done today", view().scene!!.ally)
        complete("d1", "daily")
        assertEquals(4, saga.collectEmbers().strikes)
        assertEquals("Daily d1", view().scene!!.ally)
        val plain = view().scene!!.choices[0].bonus
        saga.choose("leap", false, emptyMap(), useAlly = true)
        val result = view().scene!!.result!!
        assertEquals("Daily d1", result.ally)
        assertEquals(plain + SagaEngine.ALLY_BONUS, result.bonus)
    }

    @Test
    fun `a long streak stands by once a stage`() = runBlocking {
        toTheRoad()
        daily("d1", done = false, streak = 7)
        saga.openNext()
        assertEquals("Daily d1", view().scene!!.ally)
        saga.choose("leap", false, emptyMap(), useAlly = true)
        saga.finishScene()
        ("abcde").forEach { complete(it.toString()) }
        saga.collectEmbers()
        saga.openNext()
        assertEquals("r2", view().scene!!.scene.id)
        assertNull("already helped in this stage", view().scene!!.ally)
    }

    @Test
    fun `a task link wins and feeds its virtue`() = runBlocking {
        toTheRoad()
        daily("d1", done = false)
        saga.linkTask("d1", "heart")
        complete("d1", "daily")
        saga.collectEmbers()
        assertEquals(1, view().virtueProgress[Virtue.HEART])
        assertEquals(listOf("Daily d1"), view().fedBy[Virtue.HEART])
    }

    @Test
    fun `save file keeps the shade, and a file of version 1 still loads`() = runBlocking {
        toTheRoad()
        ("abc").forEach { complete(it.toString()) }
        saga.collectEmbers()
        val saved = view()
        val file = saga.exportSave()
        complete("d")
        saga.collectEmbers()
        assertTrue(saga.importSave(file))
        // Days are united, so the fourth task stays counted; the story and the strikes are the file's.
        assertEquals(saved.shade, view().shade)
        assertEquals(saved.chronicle, view().chronicle)
        assertEquals(saved.walked, view().walked)

        val old = """{"format":"lantern-road-save","version":1,""" +
            """"state":{"startDay":${SagaEngine.dayOf(nowMs, ZoneId.of("UTC"))},"classId":"Warrior","prologueWalked":1},""" +
            """"credits":[],"choices":[],"memories":[],"items":[]}"""
        assertTrue(saga.importSave(old))
        assertEquals("Warrior", view().classId)
        saga.collectEmbers()
        assertEquals("Fog", view().shade!!.name)
        assertEquals("today's tasks strike again", 12, view().shade!!.damage)
    }

    @Test
    fun `confirming yesterday's daily does not use up today's strike or light the lantern`() = runBlocking {
        saga.collectEmbers()
        nowMs += day
        daily("d1", done = true)
        core.insertImportedLog(
            EventLogEntity(
                timestamp = nowMs, kind = "complete", taskType = "daily", taskId = "d1", taskTitle = "Daily d1",
                payloadJson = """{"late":true}""", uid = "late", dev = "other",
            ),
        )
        val morning = saga.collectEmbers()
        assertEquals(2, morning.strikes)
        assertFalse(morning.fullLantern)
        // The same kind of event of one task in the same millisecond is one event.
        nowMs += 1_000
        complete("d1", "daily")
        val c = saga.collectEmbers()
        assertEquals("today's own strike and the lantern", 2 + 3, c.strikes)
    }

    @Test
    fun `tally habits never strike and cannot be the chosen task`() = runBlocking {
        saga.collectEmbers()
        core.insertTask(TaskEntity(id = "l", type = "habit", title = "Water", difficulty = "log", createdAt = 0L, updatedAt = 0L))
        core.insertTask(TaskEntity(id = "m", type = "habit", title = "Snack", up = false, down = true, createdAt = 0L, updatedAt = 0L))
        core.insertImportedLog(
            EventLogEntity(timestamp = nowMs, kind = "habitReps", taskType = "habit", taskId = "l", direction = 1, reps = 20, uid = "r", dev = "other"),
        )
        assertEquals(0, saga.collectEmbers().strikes)
        saga.vow("l")
        saga.vow("m")
        assertNull(view().shade!!.vow)
        assertEquals(listOf(false, false), view().tasks.map { it.canStrike })
    }

    @Test
    fun `a game older than the shades with the last scene open gets no shade there`() = runBlocking {
        toTheRoad()
        play("leap")
        complete("a")
        saga.collectEmbers()
        val store = LanternStore(sagaDb)
        val old = store.read()
        val pack = old.game!!.pack(LANTERN_ROAD)!!
        val story = pack.story!!.copy(shades = emptyList(), open = LanternOpen("r2", "road", "1", false))
        store.write(old, old.copy(game = old.game!!.withPack(pack.copy(story = story))))
        saga.collectEmbers()
        assertNull(view().shade)
        saga.choose("on", false, emptyMap())
        saga.finishScene()
        assertEquals("Tangle", view().shade!!.name)
    }

    @Test
    fun `bad strikes, shades and finds in a save are rejected`() = runBlocking {
        toTheRoad()
        ("abc").forEach { complete(it.toString()) }
        saga.collectEmbers()
        val before = saga.exportSave()
        val today = SagaEngine.dayOf(nowMs, ZoneId.of("UTC"))
        fun strike(key: String) =
            """{"eventKey":"$key","localDay":$today,"taskId":"$key","strikes":3,"at":$nowMs,"stage":1}"""
        val file = """{"format":"lantern-road-save","version":2,"state":{"startDay":$today},""" +
            """"strikes":[${strike("u0")},${strike("u1")}],""" +
            """"shades":[{"stage":1,"health":15,"carried":0}],"finds":[{"localDay":$today,"findId":"f"}]}"""
        fun change(from: String, to: String): String = file.replace(from, to).also { assertTrue(from, it != file) }
        listOf(
            change("\"strikes\":3", "\"strikes\":999"),
            change("\"health\":15", "\"health\":0"),
            change("\"carried\":0", "\"carried\":-1"),
            change("\"eventKey\":\"u1\"", "\"eventKey\":\"u0\""),
            file.replace(Regex("\"localDay\":\\d+,\"findId\""), "\"localDay\":7,\"findId\"").also { assertTrue(it != file) },
        ).forEach { assertFalse(it, saga.importSave(it)) }
        assertEquals(before, saga.exportSave())
        assertTrue("the file itself is good", saga.importSave(file))
    }

    @Test
    fun `strikes after the last shade fell are not promised to a next one`() = runBlocking {
        toTheRoad()
        play("leap")
        ("abcde").forEach { complete(it.toString()) }
        assertTrue(saga.collectEmbers().fell)
        complete("f")
        val between = saga.collectEmbers()
        assertTrue(between.forNext)
        assertEquals(3, between.strikes)
        assertTrue(view().shade!!.moreToCome)

        play()
        assertEquals("Tangle", view().shade!!.name)
        ("ghijk").forEach { complete(it.toString()) }
        assertTrue(saga.collectEmbers().fell)
        assertFalse(view().shade!!.moreToCome)
        complete("l")
        val after = saga.collectEmbers()
        assertFalse(after.forNext)
        assertEquals(0, after.strikes)
    }

    @Test
    fun `a chosen task that is gone or cannot strike any more can be replaced`() = runBlocking {
        toTheRoad()
        ("123").forEach { daily("d$it", done = false) }
        saga.vow("d1")
        core.deleteTaskById("d1")
        assertNull(view().shade!!.vow)
        saga.vow("d2")
        assertEquals("Daily d2", view().shade!!.vow)
        saga.vow("d3")
        assertEquals("still one for the stage", "Daily d2", view().shade!!.vow)

        core.insertTask(TaskEntity(id = "d2", type = "habit", title = "Daily d2", difficulty = "log", createdAt = 0L, updatedAt = 0L))
        assertNull(view().shade!!.vow)
        saga.vow("d3")
        assertEquals("Daily d3", view().shade!!.vow)
        complete("d3", "daily")
        assertEquals("the new one strikes double", 4, saga.collectEmbers().strikes)
    }

    @Test
    fun `an ally who left at midnight is not left out of the roll in silence`() = runBlocking {
        toTheRoad()
        daily("d1", done = false)
        saga.vow("d1")
        complete("d1", "daily")
        saga.collectEmbers()
        saga.openNext()
        assertEquals("Daily d1", view().scene!!.ally)
        nowMs += day
        saga.choose("leap", false, emptyMap(), useAlly = true, shownAlly = "Daily d1")
        assertNull("the odds were others, nothing is rolled", view().scene!!.result)
        assertNull(view().scene!!.ally)
        saga.choose("leap", false, emptyMap())
        assertTrue(view().scene!!.result != null)
    }

    @Test
    fun `the strip is the same as the view, without the story`() = runBlocking {
        toTheRoad()
        complete("a")
        saga.collectEmbers()
        saga.openNext()
        val full = view()
        val strip = saga.strip.first()
        assertTrue(full.scene != null && full.chronicle.isNotEmpty())
        assertEquals(
            listOf(full.ready, full.embers, full.walked, full.roadLength, full.shade),
            listOf(strip.ready, strip.embers, strip.walked, strip.roadLength, strip.shade),
        )
        assertNull(strip.scene)
        assertEquals(emptyList<ChronicleEntry>(), strip.chronicle)
    }

    @Test
    fun `erasing the game waits for a count that is under way`() = runBlocking {
        toTheRoad()
        ("abc").forEach { complete(it.toString()) }
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        // The seed is asked for the find, after the tables are read and before anything is written.
        val slow = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { reading.countDown(); goOn.await(10, TimeUnit.SECONDS); 1L })
        val count = launch(Dispatchers.IO) { slow.collectEmbers() }
        val wipe = try {
            assertTrue(withContext(Dispatchers.IO) { reading.await(10, TimeUnit.SECONDS) })
            launch(Dispatchers.IO) { SagaWrites.wipe(sagaDb) }.also { withTimeoutOrNull(500) { it.join() } }
        } finally {
            goOn.countDown()
        }
        count.join()
        wipe.join()
        assertEquals(Stored(), LanternStore(sagaDb).read())
    }
}
