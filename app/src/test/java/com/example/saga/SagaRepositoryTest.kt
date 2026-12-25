package com.example.saga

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
import com.example.data.local.entities.TaskEntity
import com.example.data.local.entities.TombstoneEntity
import com.example.data.sync.SyncDataStore
import com.example.saga.data.LanternDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SagaRepositoryTest {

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

    private fun repo(seed: Long) = SagaRepository(sagaDb, core, book, { ZoneId.of("UTC") }, { seed })

    private fun plain(id: String, leans: String? = null) =
        Choice(id = id, text = "Go $id", result = Outcome("Done."), leans = leans)

    private fun scene(id: String, vararg choices: Choice, requires: Condition? = null, otherwise: String? = null) =
        Scene(id = id, title = "T $id", text = "You, {nemesis}.", choices = choices.toList(), requires = requires, otherwise = otherwise)

    private val rollChoice = Choice(
        id = "leap", text = "Leap past {nemesis}", roll = Roll("might", 9),
        triumph = Outcome("Over.", memories = listOf("LEAPT"), items = listOf("rope")),
        cost = Outcome("Wet.", memories = listOf("LEAPT"), items = listOf("rope")),
        setback = Outcome("Splash.", memories = listOf("LEAPT"), items = listOf("rope")),
    )

    private val book = SagaBook(
        title = "Tiny",
        prologue = listOf("p1"),
        stages = listOf(Stage(1, "Start", listOf("r1", "r2"))),
        comeback = "cb",
        welcomeBack = "wb",
        roadGoesOn = "end",
        classes = listOf(
            ClassInfo("Warrior", "might", "l", "f", "s"), ClassInfo("Mage", "wit", "l", "f", "s"),
            ClassInfo("Ranger", "grit", "l", "f", "s"), ClassInfo("Bard", "heart", "l", "f", "s"),
        ),
        items = listOf(Item("rope", "Rope", "A rope.")),
        scenes = listOf(
            scene("p1", plain("a", "Mage"), plain("b", "Bard")).copy(
                inputs = listOf(NameInput("nemesis", "Name it", "Later", maxLength = 8))
            ),
            scene(
                "r1", rollChoice,
                Choice(id = "locked", text = "Sing", requires = Condition(cls = "Bard"), lockedHint = "A singer", result = Outcome("La.")),
            ),
            scene("r2", plain("on"), requires = Condition(memory = "FOX"), otherwise = "r2b"),
            scene("r2b", plain("on")),
            scene("cb", plain("up")),
            scene("wb", plain("hi")),
            scene("end", plain("ok")),
        ),
    )

    private fun log(uid: String, taskId: String, at: Long = nowMs, kind: String = "complete", dev: String = "other") =
        runBlocking {
            core.insertImportedLog(EventLogEntity(timestamp = at, kind = kind, taskId = taskId, uid = uid, dev = dev))
        }

    private fun view() = runBlocking { saga.view.first() }

    private fun embers() = runBlocking { saga.emberCount.first() }

    private fun character() = runBlocking { core.getCharacterSync() }

    private fun throughPrologue(classId: String = "Warrior") = runBlocking {
        saga.collectEmbers()
        saga.openNext()
        saga.choose("a", false, mapOf("nemesis" to "  Someday Maybe ", "other" to "x"))
        saga.finishScene()
        saga.chooseClass(classId)
    }

    @Test
    fun `book is playable`() = assertEquals(emptyList<String>(), SagaContent.validate(book))

    @Test
    fun `first run gives the gift and counts from today only`() = runBlocking {
        log("old", "t0", at = start - day)
        log("new", "t1")
        saga.collectEmbers()
        assertEquals(SagaEngine.GIFT_EMBERS + 1, embers())
        saga.collectEmbers()
        assertEquals(SagaEngine.GIFT_EMBERS + 1, embers())
    }

    @Test
    fun `events of other devices count once per task and day`() = runBlocking {
        saga.collectEmbers()
        log("a", "t1", dev = "phone")
        log("b", "t1", dev = "laptop")
        for (i in 2..4) log("c$i", "t$i", dev = "laptop")
        saga.collectEmbers()
        // 1st task +1, 4th +1
        assertEquals(SagaEngine.GIFT_EMBERS + 2, embers())
    }

    @Test
    fun `uncomplete and redo add nothing and take nothing`() = runBlocking {
        saga.collectEmbers()
        core.insertTask(TaskEntity(id = "d1", type = "daily", title = "D", repeat = List(7) { true }, createdAt = 1, updatedAt = 1))
        assertTrue(core.completeTask("d1"))
        saga.collectEmbers()
        val after = embers()
        assertEquals(SagaEngine.GIFT_EMBERS + 1, after)
        assertTrue(core.uncompleteTask("d1"))
        assertTrue(core.completeTask("d1"))
        val before = character()
        saga.collectEmbers()
        assertEquals(after, embers())
        assertEquals("collecting never writes the character", before, character())
    }

    @Test
    fun `a long gap opens the welcome back scene once the class is chosen`() = runBlocking {
        throughPrologue()
        log("a", "t1")
        saga.collectEmbers()
        nowMs = start + 5 * day
        log("b", "t1")
        saga.collectEmbers()
        assertEquals(NextStep.Extra("wb"), view().next)
        val balance = embers()
        saga.openNext()
        assertEquals("free", balance, embers())
        saga.choose("hi", false, emptyMap())
        saga.finishScene()
        assertTrue(view().next is NextStep.Road)
    }

    @Test
    fun `a pause spent away is not a gap`() = runBlocking {
        throughPrologue()
        log("a", "t1")
        saga.collectEmbers()
        core.setPause(true, hlcNow = nowMs)
        nowMs = start + 6 * day
        saga.collectEmbers()
        core.setPause(false, hlcNow = nowMs)
        val before = embers()
        log("b", "t1")
        saga.collectEmbers()
        assertEquals(before + 1, embers())
        assertTrue(view().next is NextStep.Road)
    }

    @Test
    fun `a late event of another device does not bring the welcome back again`() = runBlocking {
        throughPrologue()
        log("a", "t1")
        saga.collectEmbers()
        nowMs = start + 9 * day
        log("b", "t1")
        saga.collectEmbers()
        saga.openNext()
        saga.choose("hi", false, emptyMap())
        saga.finishScene()
        log("late", "t1", at = start + 5 * day)
        saga.collectEmbers()
        assertTrue(view().next is NextStep.Road)
    }

    @Test
    fun `a save whose open result the book cannot show is rejected`() = runBlocking {
        throughPrologue()
        saga.openNext()
        saga.choose("leap", false, emptyMap())
        val file = saga.exportSave()
        val bad = file.replace("\"choiceId\":\"leap\"", "\"choiceId\":\"gone\"")
        assertFalse(bad == file)
        assertFalse(saga.importSave(bad))
        assertTrue(saga.importSave(file))
    }

    @Test
    fun `prologue suggests the class and writes it to the character`() = runBlocking {
        saga.collectEmbers()
        assertEquals(NextStep.Prologue("p1"), view().next)
        saga.chooseClass("Mage")
        assertNull("not before the prologue is done", view().classId)
        saga.openNext()
        saga.choose("a", false, mapOf("nemesis" to "  Someday Maybe "))
        assertEquals("You, Someday.", view().scene!!.scene.text)
        saga.finishScene()
        assertEquals(NextStep.ChooseClass("Mage"), view().next)
        val before = character()
        saga.chooseClass("Ranger")
        assertEquals("Ranger", character().cls)
        assertTrue(character().updatedAt > before.updatedAt)
        assertEquals("Ranger", view().classId)
        assertEquals(SagaEngine.CLASS_START, view().virtues[Virtue.GRIT])
        saga.chooseClass("Bard")
        assertEquals("Ranger", view().classId)
    }

    @Test
    fun `open choose and finish walk the road`() = runBlocking {
        throughPrologue()
        saga.openNext()
        assertEquals(0, embers())
        var open = view().scene!!
        assertEquals("Start", open.stageTitle)
        assertEquals("Leap past Someday", open.choices[0].choice.text)
        assertEquals(2, open.choices[0].bonus)
        assertEquals(SagaEngine.odds(9, 2), open.choices[0].odds)
        assertEquals(SagaEngine.odds(9, 4), open.choices[0].oddsWithSkill)
        assertTrue(open.choices[1].locked)
        assertTrue(open.skillReady)

        saga.choose("locked", false, emptyMap())
        saga.choose("nope", false, emptyMap())
        saga.finishScene()
        assertNull(view().scene!!.result)

        saga.choose("leap", true, emptyMap())
        open = view().scene!!
        val result = open.result!!
        val (d1, d2) = SagaEngine.dice(42L)
        assertEquals(listOf(d1, d2, 4, 9), listOf(result.die1, result.die2, result.bonus, result.target))
        assertEquals(SagaEngine.tier(d1 + d2 + 4, 9), result.tier)
        assertTrue(result.skillUsed)
        assertEquals("the skill is free", 25, character().mp)
        saga.choose("leap", true, emptyMap())
        assertEquals("the skill is free", 25, character().mp)
        assertEquals(listOf("LEAPT"), view().memories)
        assertEquals(listOf("rope"), view().items)

        saga.finishScene()
        val v = view()
        assertNull(v.scene)
        assertEquals(1, v.walked)
        assertEquals(2, v.chronicle.size)
        // FOX is missing, so the stand-in is next, at the same road position.
        assertEquals(NextStep.Road("r2b", book.stages[0], 2), v.next)
        saga.openNext()
        assertNull("no ember, no road scene", view().scene)
        log("a", "t1")
        saga.collectEmbers()
        saga.openNext()
        assertEquals("r2b", view().scene!!.scene.id)
        assertFalse("once per stage", view().scene!!.skillReady)
        saga.choose("on", false, emptyMap())
        saga.finishScene()
        assertEquals(NextStep.RoadGoesOn, view().next)
    }

    @Test
    fun `a restart keeps seed and result`() = runBlocking {
        throughPrologue()
        saga.openNext()
        saga = repo(seed = 7L)
        saga.openNext()
        saga.choose("leap", false, emptyMap())
        val result = view().scene!!.result!!
        assertEquals(SagaEngine.dice(42L), result.die1 to result.die2)
        saga = repo(seed = 9L)
        assertEquals(result, view().scene!!.result)
        assertEquals(0, embers())
    }

    @Test
    fun `death opens one comeback scene and re-arms`() = runBlocking {
        saga.collectEmbers()
        saga.noteDeathFlag(true)
        saga.noteDeathFlag(false)
        throughPrologue()
        assertTrue("ignored before the class", view().next is NextStep.Road)
        saga.noteDeathFlag(true)
        assertEquals(NextStep.Extra("cb"), view().next)
        saga.openNext()
        saga.choose("up", false, emptyMap())
        saga.finishScene()
        saga.noteDeathFlag(true)
        assertTrue("already noted", view().next is NextStep.Road)
        saga.noteDeathFlag(false)
        saga.noteDeathFlag(true)
        assertEquals(NextStep.Extra("cb"), view().next)
    }

    @Test
    fun `save file round trip`() = runBlocking {
        throughPrologue()
        log("a", "t1")
        saga.collectEmbers()
        saga.linkTag("tag1", "wit")
        saga.openNext()
        saga.choose("leap", false, emptyMap())
        val saved = view()
        val file = saga.exportSave()

        saga.finishScene()
        saga.linkTag("tag1", null)
        assertTrue(saga.importSave(file))
        assertEquals(saved, view())
        assertEquals(file, saga.exportSave())
    }

    @Test
    fun `garbage is rejected and changes nothing`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        val before = view()
        val bad = listOf(
            "", "hello", "[]", "{}", """{"format":"lantern-road-save","version":1}""",
            file.replace("lantern-road-save", "something-else"),
            file.replace("\"version\":2", "\"version\":3"),
            file.replace("\"embersSpent\":0", "\"embersSpent\":-1"),
            file.replace("\"classId\":\"Warrior\"", "\"classId\":\"Wizard\""),
            file.replace("\"wordsJson\":\"{", "\"wordsJson\":\"x{"),
            file.dropLast(5),
        )
        bad.forEach { assertFalse(it, saga.importSave(it)) }
        assertEquals(before, view())
        assertNotNull(before.classId)
    }

    @Test
    fun `choosing or loading a class keeps the character above a deletion mark that lies ahead`() = runBlocking {
        val mark = core.hlcClock.now() + 3_600_000L
        core.insertTombstone(TombstoneEntity("char", mark))
        core.insertCharacter(character().copy(updatedAt = mark + 1))
        throughPrologue()
        assertEquals("Warrior", character().cls)
        assertTrue("chosen", character().updatedAt > mark)

        val file = saga.exportSave()
        core.insertCharacter(character().copy(cls = "Mage", updatedAt = mark + 1))
        assertTrue(saga.importSave(file))
        assertEquals("Warrior", character().cls)
        assertTrue("loaded", character().updatedAt > mark)
    }

    @Test
    fun `the present game is handed over before a file replaces it`() = runBlocking {
        val older = saga.exportSave()
        throughPrologue()
        val present = saga.exportSave()
        val kept = mutableListOf<String>()
        assertFalse(saga.importSave("hello") { kept += it })
        assertEquals("a wrong file replaces nothing", emptyList<String>(), kept)
        val replaced = SagaWrites.replaced.value
        assertTrue(saga.importSave(older) { kept += it })
        assertEquals(listOf(present), kept)
        assertEquals("typed lines of the old game are void", replaced + 1, SagaWrites.replaced.value)
    }

    @Test
    fun `no copy, no loading`() = runBlocking {
        val older = saga.exportSave()
        throughPrologue()
        val present = saga.exportSave()
        val failed = runCatching { saga.importSave(older) { throw java.io.IOException("no space") } }
        assertTrue(failed.isFailure)
        assertEquals(present, saga.exportSave())
    }

    @Test
    fun `only rows that can count are read from the log`() = runBlocking {
        val kinds = listOf("complete", "habitTap", "habitReps", "miss", "create", "purchase")
        var n = 0
        for (kind in kinds) for (direction in listOf(null, 1, -1)) for (taskId in listOf(null, "", "t")) for (at in listOf(start - 1, start, start + day, start + day + 1)) {
            core.insertImportedLog(EventLogEntity(timestamp = at, kind = kind, direction = direction, taskId = taskId, uid = "k${n++}", dev = "other"))
        }
        val counting = core.getLogsInRangeSync(start, start + day).filter {
            !it.taskId.isNullOrEmpty() && (it.kind == "complete" || (it.kind in setOf("habitTap", "habitReps") && it.direction == 1))
        }
        assertEquals("3 complete, 1 of each habit kind, at 2 times", 10, counting.size)
        assertEquals(counting.toSet(), core.getCountableLogsSync(start, start + day).toSet())
    }

    @Test
    fun `embers are counted without reading the whole log`() = runBlocking {
        val noWholeLog = object : EventLogDao by coreDb.eventLogDao() {
            override suspend fun getLogsInRangeSync(from: Long, to: Long): List<EventLogEntity> = error("reads the whole log")
        }
        val watched = RpgRepository(
            coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), noWholeLog,
            coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
            coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
            SyncDataStore(ApplicationProvider.getApplicationContext()), database = coreDb, hlc = DefaultHlcClock(1_000L) { }
        )
        log("new", "t1")
        SagaRepository(sagaDb, watched, book, { ZoneId.of("UTC") }, { 42L }).collectEmbers()
        assertEquals(SagaEngine.GIFT_EMBERS + 1, embers())
    }
}
