package com.example.saga

import com.example.data.local.dao.CharacterDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgEngine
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
import com.example.saga.SagaRepository.Paid
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternLocal
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.data.started
import com.example.saga.packs.PackLang
import com.example.saga.shared.CanPlay
import com.example.saga.shared.GearRow
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternClass
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternGear
import com.example.saga.shared.LanternPack
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternShade
import com.example.saga.shared.LanternStory
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.withPack
import kotlinx.coroutines.flow.MutableStateFlow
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

    private fun repo(seed: Long) = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { seed })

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
        gear = listOf(
            GearInfo("club", "hand", "might", name = "Club", text = "A club."),
            GearInfo("pot", "head", "might", name = "Pot", text = "A pot."),
            GearInfo("coat", "cloak", "might", name = "Coat", text = "A coat."),
            GearInfo("star", "off", "wit", rare = true, name = "Star", text = "A star."),
        ),
    )

    private fun log(uid: String, taskId: String, at: Long = nowMs, kind: String = "complete", dev: String = "other") =
        runBlocking {
            core.insertImportedLog(EventLogEntity(timestamp = at, kind = kind, taskId = taskId, uid = uid, dev = dev))
        }

    private fun story(file: String) =
        (kotlinx.serialization.json.Json.parseToJsonElement(file) as kotlinx.serialization.json.JsonObject)
            .let { (parseLantern(it.getValue("game")) as LanternParse.Ok).game.tale }

    /** The story of [file] as it stands once the file replaced a game: a new run, whose strikes count from there. */
    private fun replacing(file: String, run: Long = 1) = story(file).copy(run = run)

    private val LanternGame.road: LanternPack get() = pack(LANTERN_ROAD)!!
    private val LanternGame.tale: LanternStory get() = road.story!!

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

    private val OLD_SAVE =
        """{"format":"lantern-road-save","version":2,"state":{"startDay":20261016},"credits":[]}"""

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
    fun `play opens what is free, and never spends an ember`() = runBlocking {
        saga.collectEmbers()
        assertTrue(saga.openFree())
        assertEquals("p1", view().scene?.scene?.id)
        assertTrue("the open scene stays", saga.openFree())
        saga.choose("a", false, emptyMap())
        saga.finishScene()
        assertTrue("the choice of a class", saga.openFree())
        assertNull(view().scene)
        saga.chooseClass("Warrior")
        log("a", "t1")
        saga.collectEmbers()
        val balance = embers()
        assertTrue(balance > 0)
        assertFalse(saga.openFree())
        assertNull(view().scene)
        assertEquals(balance, embers())
        saga.openNext()
        assertEquals(balance - 1, embers())
        assertTrue("a scene that is paid for", saga.openFree())
        assertEquals(balance - 1, embers())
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
        val bad = file.replace("\"choice\":\"leap\"", "\"choice\":\"gone\"")
        assertFalse(bad == file)
        assertFalse(saga.importSave(bad))
        assertTrue(saga.importSave(file))
    }

    /** The choice had a plain result when it was picked; the new version of the story rolls dice there. */
    @Test
    fun `a result that a new version no longer has can still be left`() = runBlocking {
        saga.collectEmbers()
        saga.openNext()
        saga.choose("a", false, emptyMap())
        val roll = Choice("a", "Now with dice", roll = Roll("might", 7), triumph = Outcome("t"), cost = Outcome("c"), setback = Outcome("s"))
        val newer = book.copy(scenes = book.scenes.map { s -> if (s.id == "p1") s.copy(choices = listOf(roll)) else s })
        val updated = SagaRepository(sagaDb, core, OwnBook(newer), { ZoneId.of("UTC") }, { 1L })
        assertEquals(Outcome(""), updated.view.first().scene!!.result!!.outcome)
        updated.finishScene()
        assertNull(updated.view.first().scene)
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
    fun `a second fall during the comeback scene waits although the clock went back`() = runBlocking {
        saga.collectEmbers()
        throughPrologue()
        saga.noteDeathFlag(true)
        saga.openNext()
        saga.noteDeathFlag(false)
        nowMs -= 60_000
        saga.noteDeathFlag(true)
        saga.choose("up", false, emptyMap())
        saga.finishScene()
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
        // A link is taken by its time, so the later unlink stays. The taps of today strike again at the next count.
        assertEquals(saved.copy(tagLinks = emptyMap(), today = saved.today.copy(strikes = emptyList()), doneTasks = 0), view())
        assertEquals(replacing(file), story(saga.exportSave()))
        saga.collectEmbers()
        assertEquals(saved.today, view().today)
        assertEquals(1, view().doneTasks)
    }

    @Test
    fun `garbage is rejected and changes nothing`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        val before = view()
        val bad = listOf(
            "", "hello", "[]", "{}", """{"format":"lantern-road-save","version":1}""",
            file.replace("lantern-road-save", "something-else"),
            file.replace("\"version\":3", "\"version\":4"),
            file.replace("\"spent\":0", "\"spent\":-1"),
            file.replace("\"class\":[\"Warrior\"", "\"class\":[\"Wizard\""),
            file.replace("\"words\":[", "\"words\":x["),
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

    private fun breakHead(text: String) =
        sagaDb.openHelper.writableDatabase.execSQL("UPDATE game_head SET text = ?", arrayOf(text))

    private fun markNewer() = runBlocking {
        val store = LanternStore(sagaDb)
        val held = store.read()
        store.write(held, held.copy(local = held.local.copy(newer = true)))
    }

    @Test
    fun `a damaged or newer stored game is replaced by a file, its text kept first`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        for (bad in listOf("broken", """{"v":3}""")) {
            breakHead(bad)
            assertTrue(view().broken)
            assertEquals(bad, bad != "broken", view().newer)
            val kept = mutableListOf<String>()
            assertTrue(bad, saga.importSave(file, keep = { error("not a save file") }, keepDamaged = { kept += it }))
            assertFalse(view().broken)
            assertEquals(bad, kept.single().lineSequence().first())
            assertEquals(replacing(file), story(saga.exportSave()))
        }
    }

    @Test
    fun `the safety copy of a damaged game holds days, strikes and finds`() = runBlocking {
        throughPrologue()
        sagaDb.openHelper.writableDatabase.apply {
            execSQL("INSERT INTO game_day VALUES (20261001, 1)")
            execSQL("INSERT INTO game_day_task VALUES (20261001, 'day-task', 'wit')")
            execSQL("INSERT INTO game_strike VALUES (20261001, 'struck-task', '[[1,\"7\",0]]')")
        }
        // Finds are part of the packs in the head.
        breakHead("""broken "finds":[[20261001,"a-find"]]""")
        var copy = ""
        assertTrue(saga.importSave(OLD_SAVE) { copy = it })
        for (part in listOf("broken", "20261001", "day-task", "struck-task", "a-find")) assertTrue(part, part in copy)
    }

    @Test
    fun `unlinking what has no link writes nothing`() = runBlocking {
        throughPrologue()
        val before = saga.exportSave()
        nowMs += 1000
        saga.linkTag("tag1", null)
        saga.linkTask("t1", null)
        assertEquals(before, saga.exportSave())
    }

    @Test
    fun `an old save with unknown words and links to missing tasks loads without the bad parts`() = runBlocking {
        val old = OLD_SAVE
            .replace("\"startDay\":20261016", "\"startDay\":20261016,\"wordsJson\":\"nonsense\"," +
                "\"tagLinksJson\":\"{\\\"good\\\":\\\"wit\\\",\\\"bad\\\":\\\"luck\\\"}\"," +
                "\"taskLinksJson\":\"{\\\"gone-task\\\":\\\"grit\\\"}\"")
            .replace("\"credits\":[]", "\"credits\":[{\"localDay\":20261016,\"taskId\":\"gone\",\"embers\":1,\"virtue\":\"luck\"}]")
        assertTrue(saga.importSave(old))
        val game = LanternStore(sagaDb).read().game!!
        assertEquals(listOf("good"), game.links.map { it.key })
        assertEquals(listOf("gone-task"), game.taskLinks.map { it.key })
        assertEquals(listOf("gone" to ""), game.days.single { it.day == 20261016 }.tasks)
    }

    @Test
    fun `while a newer game waits nothing is played or written`() = runBlocking {
        throughPrologue()
        saga.openNext()
        markNewer()
        assertTrue(view().newer)
        val before = LanternStore(sagaDb).read()
        nowMs += 1000
        log("late", "t9")
        saga.collectEmbers()
        saga.choose("leap", false, emptyMap())
        saga.finishScene()
        saga.openNext()
        saga.linkTag("tag1", "wit")
        saga.linkTask("t1", "wit")
        saga.vow("t1")
        saga.noteDeathFlag(true)
        assertEquals(before, LanternStore(sagaDb).read())
    }

    @Test
    fun `while a newer game waits no first game is made`() = runBlocking {
        LanternStore(sagaDb).write(Stored(), Stored(local = LanternLocal(newer = true)))
        saga.collectEmbers()
        saga.openNext()
        saga.linkTag("tag1", "wit")
        saga.chooseClass("Warrior")
        assertNull(LanternStore(sagaDb).read().game)
    }

    @Test
    fun `a loaded class gets a new character stamp only while connected`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        core.insertCharacter(character().copy(cls = "Mage", updatedAt = 5L))
        assertTrue(saga.importSave(file))
        assertEquals("Warrior", character().cls)
        assertEquals("an old character must not beat the newer one of the others", 5L, character().updatedAt)

        core.insertCharacter(character().copy(cls = "Mage", updatedAt = 5L))
        val synced = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { 42L }, { "me" }) { true }
        assertTrue(synced.importSave(file))
        assertEquals("Warrior", character().cls)
        assertTrue(character().updatedAt > 5L)
    }

    @Test
    fun `merging a file unites both games, replacing takes its story`() = runBlocking {
        val older = saga.exportSave()
        throughPrologue()
        saga.linkTag("tag1", "wit")
        val present = saga.exportSave()
        val kept = mutableListOf<String>()
        assertTrue(saga.importSave(older, merge = true) { kept += it })
        assertEquals("the further story stays", story(present), story(saga.exportSave()))
        assertEquals("nothing is lost, so no copy", emptyList<String>(), kept)
        assertTrue(saga.importSave(older) { kept += it })
        assertEquals(replacing(older), story(saga.exportSave()))
        assertEquals(1, kept.size)
    }

    @Test
    fun `with no game yet a file is taken as it is, with a new id and no pending`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        for (merge in listOf(true, false)) {
            LanternStore(sagaDb).clear()
            val synced = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { 42L }, { "me" }) { true }
            assertTrue(synced.importSave(file, merge = merge))
            val held = LanternStore(sagaDb).read()
            assertEquals("no pending after Merge", merge, held.local.pending == null)
            assertEquals(replacing(file), story(synced.exportSave()))
            assertFalse(held.game!!.gameId in file)
        }
    }

    /** A character table where [onRead] runs once after the next read and [fail] breaks writes. */
    private inner class Watched : CharacterDao by coreDb.characterDao() {
        var onRead: (suspend () -> Unit)? = null
        var fail = false

        private suspend fun read() {
            val run = onRead ?: return
            onRead = null
            run()
        }

        override fun getCharacter() = coreDb.characterDao().getCharacter().onEach { read() }
        override suspend fun getCharacterSync() = coreDb.characterDao().getCharacterSync().also { read() }
        override suspend fun insertCharacter(character: CharacterEntity) {
            if (fail) throw java.io.IOException("no space")
            coreDb.characterDao().insertCharacter(character)
        }

        val saga = SagaRepository(
            sagaDb,
            RpgRepository(
                this, coreDb.taskDao(), coreDb.rewardDao(), coreDb.eventLogDao(),
                coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
                coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
                SyncDataStore(ApplicationProvider.getApplicationContext()), database = coreDb, hlc = DefaultHlcClock(1_000L) { }
            ),
            OwnBook(book), { ZoneId.of("UTC") }, { 42L },
        )
    }

    @Test
    fun `a task ticked while the class is written is not lost`() = runBlocking {
        throughPrologue()
        core.insertCharacter(character().copy(cls = "Mage", gold = 5.0, updatedAt = 7L))
        val watched = Watched()
        var tick: Job? = null
        watched.onRead = {
            tick = GlobalScope.launch(Dispatchers.IO) { core.editCharacter { it.copy(gold = it.gold + 10) } }
            withTimeoutOrNull(500) { tick!!.join() }
        }
        watched.saga.giveClass(held().game!!)
        tick!!.join()
        assertEquals("Warrior", character().cls)
        assertEquals(15.0, character().gold, 0.0)
    }

    @Test
    fun `a class that could not be written is repaired at the next count`() = runBlocking {
        throughPrologue()
        val file = saga.exportSave()
        core.insertCharacter(character().copy(cls = "Mage", updatedAt = 5L))
        val watched = Watched()
        watched.fail = true
        assertTrue("the game was replaced", watched.saga.importSave(file))
        assertEquals("Mage", character().cls)
        watched.fail = false
        watched.saga.collectEmbers()
        assertEquals("Warrior", character().cls)
        assertEquals("no new stamp", 5L, character().updatedAt)
    }

    @Test
    fun `a device id renewed after the start counts at once`() = runBlocking {
        throughPrologue()
        var id = "old"
        val synced = SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { 42L }, { id }) { true }
        synced.collectEmbers()
        id = "new"
        core.insertImportedLog(EventLogEntity(timestamp = start + 1, kind = "complete", taskId = "o", uid = "o1", dev = "old"))
        core.insertImportedLog(EventLogEntity(timestamp = start + 2, kind = "complete", taskId = "n", uid = "n1", dev = "new"))
        synced.collectEmbers()
        val counted = LanternStore(sagaDb).read().game!!.strikes.map { it.task }
        assertTrue("own", "n" in counted)
        assertFalse("the old phone's", "o" in counted)
    }

    @Test
    fun `a connected device leaves the class to the sync step`() = runBlocking {
        throughPrologue()
        core.insertCharacter(character().copy(cls = "Mage", updatedAt = 5L))
        SagaRepository(sagaDb, core, OwnBook(book), { ZoneId.of("UTC") }, { 42L }, { "me" }) { true }.collectEmbers()
        assertEquals("Mage", character().cls)
    }

    @Test
    fun `a save with a raw control character in a string is damaged`() = runBlocking {
        val file = saga.exportSave()
        val bad = file.replaceFirst("\"gameId\":\"", "\"gameId\":\"" + 1.toChar())
        assertTrue(bad != file)
        assertFalse(saga.importSave(bad))
        assertFalse("an unquoted word beside the game", saga.importSave(file.replaceFirst("{", "{\"x\":yes,")))
    }

    @Test
    fun `only a replaced story voids what belonged to the old one`() = runBlocking {
        val older = saga.exportSave()
        throughPrologue()
        val further = saga.exportSave()
        val before = SagaWrites.replaced.value
        assertTrue(saga.importSave(older, merge = true))
        assertEquals("own story kept", before, SagaWrites.replaced.value)
        assertTrue(saga.importSave(older))
        assertTrue(saga.importSave(further, merge = true))
        assertEquals("a merge does not undo a replace in the same game", before + 1, SagaWrites.replaced.value)
        LanternStore(sagaDb).clear()
        saga.collectEmbers()
        assertTrue(saga.importSave(further, merge = true))
        assertEquals("the file's story taken", before + 2, SagaWrites.replaced.value)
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
        SagaRepository(sagaDb, watched, OwnBook(book), { ZoneId.of("UTC") }, { 42L }).collectEmbers()
        assertEquals(SagaEngine.GIFT_EMBERS + 1, embers())
    }

    private fun held() = runBlocking { LanternStore(sagaDb).read() }

    @Test
    fun `rebirth resets the character and gives all stories the new class`() = runBlocking {
        throughPrologue()
        core.insertCharacter(character().copy(lvl = 42, xp = 50, hp = 20.0, gold = 300.5))
        val was = held()
        assertEquals("Reborn: level 1, Bard", saga.rebirth("Bard"))
        val c = character()
        assertEquals(listOf<Any>("Bard", 1, 0, 50.0, 200.5, 25), listOf<Any>(c.cls, c.lvl, c.xp, c.hp, c.gold, c.mp))
        val now = held()
        assertEquals("Bard", now.game!!.heroClass.id)
        assertEquals(RpgEngine.rebornAs(c)!!.first, now.game!!.heroClass.rebornAt)
        assertEquals("a new class has walked nothing", 0L, now.game!!.heroClass.steps)
        assertEquals("no step of a story", was.game!!.copy(heroClass = now.game!!.heroClass), now.game)
        assertEquals(was.local, now.local)
        val bought = coreDb.eventLogDao().getLogsSinceSync(0L).single { it.taskTitle == "Orb of Rebirth" }
        assertEquals("purchase", bought.kind)
        assertEquals(100.0, bought.cost!!, 0.0)
        assertEquals("""{"effect":"From level 42 to level 1, Bard"}""", bought.payloadJson)
    }

    @Test
    fun `a rebirth that cannot be paid changes nothing`() = runBlocking {
        throughPrologue()
        val was = character() to held().game
        assertEquals("Not enough gold", saga.rebirth("Bard"))
        assertEquals(was, character() to held().game)
    }

    @Test
    fun `rebirth without a game makes none, and before the class is chosen the story still asks`() = runBlocking {
        core.insertCharacter(character().copy(gold = 500.0))
        saga.rebirth("Bard")
        assertEquals("Bard", character().cls)
        assertNull(held().game)
        saga.collectEmbers()
        saga.rebirth("Mage")
        assertEquals("Mage", character().cls)
        assertEquals(LanternClass(), held().game!!.heroClass)
    }

    @Test
    fun `rebirth keeps the character above a deletion mark that lies ahead`() = runBlocking {
        val mark = core.hlcClock.now() + 3_600_000L
        core.insertTombstone(TombstoneEntity("char", mark))
        core.insertCharacter(character().copy(gold = 500.0, updatedAt = mark + 1))
        saga.rebirth("Bard")
        assertTrue(character().updatedAt > mark)
    }

    @Test
    fun `the classes of the orb are those of the story`() {
        val real = SagaContent.load(
            java.io.File("src/main/assets/${SagaContent.DIR}").listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }.map { it.readText() }
        )
        assertEquals(real.classes.map { it.id to it.virtue }.toSet(), RpgEngine.Rebirth.CLASSES.map { it.first to it.second.lowercase() }.toSet())
    }

    @Test
    fun `a rebirth from another device reaches the story, its old class does not come back`() = runBlocking {
        throughPrologue()
        val old = held().game!!
        // As a sync leaves it: only the character knows.
        core.insertCharacter(RpgEngine.rebirth(character().copy(gold = 500.0), "Bard", 5_000L))
        saga.giveClass(old)
        assertEquals("Bard", character().cls)
        saga.collectEmbers()
        assertEquals(LanternClass("Bard", 5_000L, 0), held().game!!.heroClass)
        assertEquals("Bard", character().cls)
    }

    @Test
    fun `a class chosen after a rebirth is the newer one`() = runBlocking {
        core.insertCharacter(RpgEngine.rebirth(character().copy(gold = 500.0), "Bard", 5_000L))
        throughPrologue()
        assertEquals(LanternClass("Warrior", 5_000L, 0), held().game!!.heroClass)
        assertEquals("Warrior", character().cls)
    }

    private fun richWith(gold: Double) = runBlocking { core.insertCharacter(character().copy(gold = gold)) }

    private fun purchases() = runBlocking { coreDb.eventLogDao().getLogsSinceSync(0L).filter { it.kind == "purchase" } }

    private fun shadeFell(stage: Long) = runBlocking {
        val store = LanternStore(sagaDb)
        val held = store.read()
        val pack = held.game!!.road
        val fallen = pack.copy(story = pack.story!!.copy(shades = pack.story!!.shades.filter { it.stage != stage } + LanternShade(stage, 20, fellBy = "Run")))
        store.write(held, held.copy(game = held.game!!.withPack(fallen)))
    }

    @Test
    fun `gear is paid with gold, logged like a potion and worn at once`() = runBlocking {
        saga.collectEmbers()
        richWith(50.5)
        val was = held()
        assertEquals(Paid.Bought("Club"), saga.buyGear(LANTERN_ROAD, "club"))
        assertEquals(10.5, character().gold, 0.0)
        val event = purchases().single()
        assertEquals(listOf("Club", 40.0, """{"effect":"Gear for the Lantern Road"}"""), listOf(event.taskTitle, event.cost, event.payloadJson))
        val now = held()
        assertEquals(listOf(GearRow("club", "might", 1, start, 0)), now.game!!.road.gear)
        assertEquals("no step of the story", was.game!!.tale to was.local, now.game!!.tale to now.local)
        val gear = view().gear
        assertEquals(10.5, gear.gold, 0.0)
        assertEquals(1, gear.bonus[Virtue.MIGHT])
        assertEquals("club", gear.hero.worn["hand"]?.ref)
        assertTrue(gear.owned.getValue("hand").single().worn)
        assertEquals("a rare item is not sold", listOf("pot", "coat"), gear.shop.map { it.info.id })

        assertEquals(Paid.NoGold, saga.buyGear(LANTERN_ROAD, "pot"))
        assertNull("owned already", saga.buyGear(LANTERN_ROAD, "club"))
        assertNull(saga.buyGear(LANTERN_ROAD, "star"))
        assertEquals(now, held())
        assertEquals(10.5, character().gold, 0.0)
        assertEquals(1, purchases().size)
    }

    @Test
    fun `a double tap buys and pays once`() = runBlocking {
        saga.collectEmbers()
        richWith(500.0)
        val said = List(2) { async(Dispatchers.IO) { saga.buyGear(LANTERN_ROAD, "club") } }.awaitAll()
        assertEquals(setOf(null, Paid.Bought("Club")), said.toSet())
        assertEquals(460.0, character().gold, 0.0)
        assertEquals(1, purchases().size)
        assertEquals(1, held().game!!.road.gear.size)
    }

    @Test
    fun `the gold comes back when the gear cannot be written`() = runBlocking {
        saga.collectEmbers()
        richWith(50.0)
        sagaDb.openHelper.writableDatabase
            .execSQL("CREATE TRIGGER no_space BEFORE INSERT ON game_head BEGIN SELECT RAISE(ABORT, 'no space'); END")
        assertTrue(runCatching { saga.buyGear(LANTERN_ROAD, "club") }.isFailure)
        assertEquals(50.0, character().gold, 0.0)
        assertEquals("nothing was bought", emptyList<EventLogEntity>(), purchases())
        assertEquals(emptyList<GearRow>(), held().game!!.road.gear)
    }

    @Test
    fun `the forge changes virtue and level for gold`() = runBlocking {
        saga.collectEmbers()
        richWith(200.0)
        saga.buyGear(LANTERN_ROAD, "club")
        assertEquals(Paid.Attuned("Club", "grit"), saga.attuneGear("club", "grit"))
        assertEquals(Paid.Tempered("Club"), saga.temperGear("club"))
        assertNull(saga.temperGear("club"))
        assertNull(saga.attuneGear("club", "grit"))
        assertNull(saga.attuneGear("club", "luck"))
        assertEquals(60.0, character().gold, 0.0)
        assertEquals(GearRow("club", "grit", 2, start + 2, 0), held().game!!.road.gear.single())
        assertEquals(2, view().gear.bonus[Virtue.GRIT])
    }

    @Test
    fun `the header gets the hero of the gear page`() = runBlocking {
        assertNull("no game yet", saga.hero.first())
        throughPrologue("Mage")
        shadeFell(1)
        val item = view().gear.waiting!!.items.first { !it.rare }
        saga.pickGear(LANTERN_ROAD, 1, item.id)
        saga.wearGear(item.slot, item.id)
        val hero = saga.hero.first()!!
        assertEquals("Mage" to setOf(item.slot), hero.classId to hero.worn.keys)
        assertEquals(view().gear.hero, hero)
    }

    @Test
    fun `one of three is picked after a Shade fell, and the roll counts it`() = runBlocking {
        throughPrologue()
        assertNull(view().gear.waiting)
        shadeFell(1)
        val waiting = view().gear.waiting!!
        assertEquals(1L to 3, waiting.stage to waiting.items.size)
        val item = waiting.items.first { !it.rare }
        saga.pickGear(LANTERN_ROAD, 2, item.id)
        assertEquals("not the Shade that was on the screen", emptyList<GearRow>(), held().game!!.road.gear)
        repeat(2) { saga.pickGear(LANTERN_ROAD, 1, item.id) }
        assertEquals(listOf(GearRow(item.id, "might", 1, start, 1)), held().game!!.road.gear)
        assertNull(view().gear.waiting)
        assertEquals("a pick is free", emptyList<EventLogEntity>(), purchases())

        saga.openNext()
        val leap = view().scene!!.choices[0]
        assertEquals(3 to 1, leap.bonus to leap.gear)
        assertEquals(SagaEngine.odds(9, 3) to SagaEngine.odds(9, 5), leap.odds to leap.oddsWithSkill)
        saga.wearGear(item.slot, null)
        assertEquals(2 to 0, view().scene!!.choices[0].let { it.bonus to it.gear })
        saga.wearGear(item.slot, item.id)
        saga.choose("leap", true, emptyMap())
        assertEquals(5, view().scene!!.result!!.bonus)
        assertEquals(5L, held().game!!.tale.choices.last().bonus)
    }

    @Test
    fun `the Orb leaves gear and looks alone`() = runBlocking {
        throughPrologue()
        richWith(500.0)
        saga.buyGear(LANTERN_ROAD, "club")
        saga.look("hair", 4)
        saga.look("hair", 9)
        val was = held().game!!
        saga.rebirth("Bard")
        assertEquals(was.road.gear to was.hero, held().game!!.road.gear to held().game!!.hero)
        assertEquals(4, view().gear.hero.looks["hair"])
        assertEquals("Bard", view().gear.hero.classId)
    }

    @Test
    fun `gear stays when another story wins or an older game is loaded, a reset clears it`() = runBlocking {
        saga.collectEmbers()
        val older = saga.exportSave()
        throughPrologue()
        val further = saga.exportSave()
        LanternStore(sagaDb).clear()
        saga.collectEmbers()
        richWith(100.0)
        saga.buyGear(LANTERN_ROAD, "club")
        val gear = held().game!!.road.gear
        assertTrue("a game with only gear is not empty", held().game!!.started)
        assertTrue(saga.importSave(further, merge = true))
        assertEquals(story(further), story(saga.exportSave()))
        assertEquals(gear, held().game!!.road.gear)
        assertTrue(saga.importSave(older))
        assertEquals(gear, held().game!!.road.gear)
        SagaWrites.wipe(sagaDb)
        saga.collectEmbers()
        assertEquals(emptyList<GearRow>(), held().game!!.road.gear)
        assertEquals("for sale again", listOf("club", "pot", "coat"), view().gear.shop.map { it.info.id })
    }

    // ------------------------------------------------------------ story packages

    /** As a package brings it: no classes of its own, and a choice leans to a virtue. Its ids are those of [book] where they can be. */
    private val moss = SagaBook(
        title = "Moss",
        prologue = listOf("p1"),
        stages = listOf(Stage(1, "Down", listOf("r1", "r2")), Stage(2, "Up", listOf("m3"))),
        comeback = "cb",
        welcomeBack = "wb",
        roadGoesOn = "end",
        items = listOf(Item("rope", "Vine", "A vine.")),
        scenes = listOf(
            scene("p1", plain("a", "heart"), plain("b", "grit")).copy(
                text = "Moss, {nemesis}.", inputs = listOf(NameInput("nemesis", "Name it", "Mould", maxLength = 8)),
            ),
            scene("r1", rollChoice), scene("r2", plain("on")), scene("m3", plain("on")),
            scene("cb", plain("up")), scene("wb", plain("hi")), scene("end", plain("ok")),
        ),
        shades = listOf(ShadeInfo(1, "Damp", arrives = "It drips.", falls = "{task} dried it.")),
        finds = listOf(FindInfo("a", "A snail")),
        gear = listOf(
            GearInfo("club", "hand", "heart", name = "Root", text = "A root."),
            GearInfo("helm", "head", "might", name = "Helm", text = "A helm."),
            GearInfo("cape", "cloak", "might", name = "Cape", text = "A cape."),
        ),
    )

    /** The packs whose files are here, as the store of packages gives them. */
    private inner class Shelf(vararg packs: Pair<String, PackBook>) : PackBooks {
        override val books = MutableStateFlow(mapOf(LANTERN_ROAD to PackBook(book, 1), *packs))
        fun put(id: String, book: PackBook?) {
            books.value = if (book == null) books.value - id else books.value + (id to book)
        }
    }

    private val shelf = Shelf("moss" to PackBook(moss, 3))

    /** A second story beside The Lantern Road, turned on but not active. */
    private suspend fun withMoss() {
        saga = SagaRepository(sagaDb, core, shelf, { ZoneId.of("UTC") }, { 42L })
        saga.collectEmbers()
        assertTrue(saga.installPack("moss", 1, "Moss", "Ann", 3))
    }

    private fun game() = held().game!!

    private fun mossTale() = game().pack("moss")!!.story!!

    private suspend fun scene(choice: String, words: Map<String, String> = emptyMap()) {
        saga.openNext()
        saga.choose(choice, false, words)
        saga.finishScene()
    }

    /** Everything a user can do in a story. */
    private suspend fun tryAll() {
        saga.openNext()
        for (id in listOf("a", "leap", "on")) saga.choose(id, false, emptyMap())
        saga.finishScene()
        saga.chooseClass("Mage")
        saga.vow("t1")
    }

    private fun breakWrites() = sagaDb.openHelper.writableDatabase
        .execSQL("CREATE TRIGGER no_space BEFORE INSERT ON game_head BEGIN SELECT RAISE(ABORT, 'no space'); END")

    @Test
    fun `both books are playable, and one without classes has the usual ones`() {
        assertEquals(SagaContent.CLASSES, PackBook(moss, 3).book.classes)
        assertEquals(book.classes, PackBook(book, 1).book.classes)
        assertEquals(emptyList<String>(), SagaContent.validate(PackBook(moss, 3).book).filter { "leans" !in it })
        val real = SagaContent.load(
            java.io.File("src/main/assets/${SagaContent.DIR}").listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }.map { it.readText() }
        )
        // The people of the Lantern Road speak its lines; the usual ones, for any other story, name nobody.
        assertEquals(real.classes.map { it.copy(line = "") }, SagaContent.CLASSES.map { it.copy(line = "") })
        assertEquals(emptyList<String>(), SagaContent.CLASSES.map { it.line }.filter { '"' in it })
    }

    @Test
    fun `a virtue in a package stands for the class of that virtue`() = runBlocking {
        withMoss()
        assertTrue(saga.activatePack("moss"))
        scene("a")
        assertEquals(NextStep.ChooseClass("Bard"), view().next)
        saga.chooseClass("Bard")
        assertEquals("Bard", character().cls)
        assertEquals(NextStep.Road("r1", moss.stages[0], 1), view().next)

        // The class goes along: the other story does not ask again.
        assertTrue(saga.activatePack(LANTERN_ROAD))
        scene("a")
        assertEquals(NextStep.Road("r1", book.stages[0], 1), view().next)
        assertEquals("Bard", view().classId)
    }

    @Test
    fun `a book's own class of a virtue comes before the usual one`() {
        val own = moss.copy(classes = listOf(ClassInfo("Mage", "heart", "l", "f", "s"), ClassInfo("Bard", "wit", "l", "f", "s")))
        assertEquals("Mage", SagaEngine.suggestClass(own, listOf("heart")))
        assertEquals("a class id stays one", "Bard", SagaEngine.suggestClass(own, listOf("Bard")))
    }

    @Test
    fun `a second story is played beside The Lantern Road and leaves it alone`() = runBlocking {
        withMoss()
        throughPrologue()
        assertEquals(LANTERN_ROAD to book, view().pack to view().book)
        val road = game().road
        for (i in 1..3) log("a$i", "t$i")
        saga.collectEmbers()

        assertTrue(saga.activatePack("moss"))
        assertEquals("moss" to "Moss", view().pack to view().book!!.title)
        assertEquals(NextStep.Prologue("p1"), view().next)
        assertEquals("the class goes along", "Warrior", view().classId)
        nowMs += 1000
        scene("b", mapOf("nemesis" to "Rot"))
        assertEquals("its own word", "Rot", view().words["nemesis"])
        assertEquals("no second class question", NextStep.Road("r1", moss.stages[0], 1), view().next)
        val embers = embers()
        saga.openNext()
        assertEquals("embers are shared", embers - 1, embers())
        saga.choose("leap", false, emptyMap())
        saga.finishScene()
        assertEquals(1L to 1L, mossTale().walked to mossTale().spent)
        assertEquals("a road scene of any story", 1L, game().heroClass.steps)
        assertTrue("stamped by its own steps", mossTale().at >= nowMs)
        assertEquals(road.story, game().road.story)
        assertEquals("one item id, two items", "Vine", view().book!!.items.single { it.id == view().items.single() }.name)

        // The Shade of this story takes the strikes from here on, the finds of the day are shared.
        assertEquals("Damp", view().shade!!.name)
        assertEquals("the find of the day was The Lantern Road's or none", null, game().pack("moss")!!.finds.firstOrNull())
        nowMs += day
        for (i in 1..3) log("b$i", "t$i")
        val said = saga.collectEmbers()
        assertEquals("Damp" to 6, said.shadeName to said.strikes)
        assertTrue(said.find)
        assertEquals(listOf(FindView("A snail")), view().finds)
        assertEquals(FindView("A snail"), view().today.find)
        assertTrue(game().strikes.filter { it.day == game().days.last().day }.flatMap { it.hits }.all { it.target == "moss:1" })

        assertTrue(saga.activatePack(LANTERN_ROAD))
        assertEquals("Someday", view().words["nemesis"])
        assertEquals(0, view().walked)
        assertEquals(road.story, game().road.story)
    }

    @Test
    fun `an open scene waits while the other story is played`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.openNext()
        val open = view().scene
        saga.activatePack("moss")
        assertNull(view().scene)
        scene("a")
        saga.activatePack(LANTERN_ROAD)
        assertEquals(open, view().scene)
    }

    @Test
    fun `gear of a package has its own ids beside The Lantern Road's`() = runBlocking {
        withMoss()
        throughPrologue()
        richWith(500.0)
        assertEquals(Paid.Bought("Club"), saga.buyGear(LANTERN_ROAD, "club"))
        assertEquals(Paid.Bought("Root"), saga.buyGear("moss", "club"))
        assertEquals(Paid.Bought("Helm"), saga.buyGear("moss", "helm"))
        assertEquals("""{"effect":"Gear for Moss"}""", purchases().last().payloadJson)
        assertNull("not in that book", saga.buyGear(LANTERN_ROAD, "helm"))
        assertNull("no such pack", saga.buyGear("fern", "helm"))
        assertEquals(listOf("club"), game().road.gear.map { it.item })
        assertEquals(listOf("club", "helm"), game().pack("moss")!!.gear.map { it.item })
        val gear = view().gear
        assertEquals("a free slot is filled", mapOf("hand" to "club", "head" to "moss:helm"), gear.hero.worn.mapValues { it.value.ref })
        assertEquals(setOf("club", "moss:club"), gear.owned.getValue("hand").map { it.ref }.toSet())
        assertEquals(listOf(LANTERN_ROAD to "pot", LANTERN_ROAD to "coat", "moss" to "cape"), gear.shop.map { it.pack to it.info.id })

        assertEquals(Paid.Tempered("Root"), saga.temperGear("moss:club"))
        assertEquals(Paid.Attuned("Root", "wit"), saga.attuneGear("moss:club", "wit"))
        assertEquals(listOf(2L to "wit"), game().pack("moss")!!.gear.filter { it.item == "club" }.map { it.level to it.virtue })
        assertEquals("the other club is as it was", 1L to "might", game().road.gear.single().let { it.level to it.virtue })
        saga.wearGear("hand", "moss:club")
        assertEquals(listOf("moss:club", "moss:helm"), view().gear.hero.worn.values.map { it.ref })
        assertEquals(2, view().gear.bonus[Virtue.WIT])

        assertTrue(saga.uninstallPack("moss"))
        assertEquals("not worn and not for sale without its pack", emptyList<String>(), view().gear.hero.worn.values.map { it.ref })
        assertEquals(listOf("club"), view().gear.owned.values.flatten().map { it.ref })
        assertEquals(setOf(LANTERN_ROAD), view().gear.shop.map { it.pack }.toSet())
        assertNull(saga.temperGear("moss:helm"))
        assertEquals(500.0 - 3 * 40 - LanternGear.TEMPER - LanternGear.ATTUNE, character().gold, 0.0)
    }

    @Test
    fun `the pick after a Shade fell names its pack`() = runBlocking {
        withMoss()
        throughPrologue()
        val held = held()
        val pack = held.game!!.pack("moss")!!
        val fallen = pack.copy(story = pack.story!!.copy(shades = listOf(LanternShade(1, 20, fellBy = "Run"))))
        LanternStore(sagaDb).write(held, held.copy(game = held.game!!.withPack(fallen)))
        val waiting = view().gear.waiting!!
        assertEquals("moss" to "Damp", waiting.pack to waiting.shadeName)
        val item = waiting.items.first()
        saga.pickGear(LANTERN_ROAD, 1, item.id)
        assertEquals("another pack's Shade", waiting, view().gear.waiting)
        saga.pickGear("moss", 1, item.id)
        assertEquals(listOf(item.id to 1L), game().pack("moss")!!.gear.map { it.item to it.stage })
        assertEquals(emptyList<GearRow>(), game().road.gear)
    }

    /** With [why] nothing is shown of the story and no step changes the game, while days and gear go on. */
    private suspend fun nothingToPlay(why: CanPlay, pack: String) {
        val v = view()
        assertEquals(NextStep.None(why), v.next)
        assertEquals(pack, v.pack)
        assertNull(v.book)
        assertNull(v.scene)
        assertNull(v.shade)
        assertEquals(listOf<Any>(0, 0, emptyList<Any>(), emptyList<Any>()), listOf(v.walked, v.roadLength, v.chronicle, v.memories))
        assertEquals("Warrior", v.classId)
        val strip = runBlocking { saga.strip.first() }
        assertEquals(listOf(v.next, v.pack, v.embers, v.shade), listOf(strip.next, strip.pack, strip.embers, strip.shade))
        val before = held()
        tryAll()
        assertEquals(before, held())
        saga.linkTag("tag$why", "wit")
        assertTrue("links stay possible", "tag$why" in view().tagLinks)
        val days = game().days
        log("n$why", "n$why")
        assertEquals("tasks still count", 1, saga.collectEmbers().let { game().days.last().tasks.size - (days.lastOrNull()?.tasks?.size ?: 0) })
    }

    @Test
    fun `without a story nothing is played, and its strikes help no later one`() = runBlocking {
        withMoss()
        throughPrologue()
        val stories = game().packs.map { it.story }
        assertTrue(saga.activatePack(""))
        nothingToPlay(CanPlay.OFF, "")
        assertEquals(emptyList<StrikeLine>(), view().today.strikes)
        assertEquals(stories, game().packs.map { it.story })
        assertTrue(saga.activatePack(LANTERN_ROAD))
        saga.collectEmbers()
        assertEquals("a task ticked without a story", 0, view().shade?.damage ?: 0)
    }

    @Test
    fun `an uninstalled story is off and comes back as it was`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        saga.openNext()
        val open = view().scene
        val tale = mossTale()
        assertTrue(saga.uninstallPack("moss"))
        nothingToPlay(CanPlay.OFF, "")
        assertEquals(tale, mossTale())
        assertTrue(saga.installPack("moss", 1, "Moss", "Ann", 3))
        assertEquals("active again", "moss" to open, view().pack to view().scene)
    }

    @Test
    fun `a story whose files are not here waits for them`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        val was = view()
        val tale = mossTale()
        shelf.put("moss", null)
        nothingToPlay(CanPlay.NO_FILES, "moss")
        assertEquals("no Shade is changed without the book", tale, mossTale())
        assertNull(saga.book("moss"))
        shelf.put("moss", PackBook(moss, 3))
        assertEquals("the view follows the files", was.next to was.book, view().next to view().book)
        assertEquals(moss.title, saga.book("moss")!!.title)
    }

    @Test
    fun `a story played further with a newer package waits for the update`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        shelf.put("moss", PackBook(moss, 4))
        assertEquals("an update alone changes nothing", 3L, mossTale().content)
        saga.openNext()
        assertEquals("the scene notes the content it came from", 4L, mossTale().content)
        val open = view().scene
        for (older in listOf(PackBook(moss.copy(scenes = moss.scenes.filter { it.id != "r1" }), 4), PackBook(moss, 3))) {
            shelf.put("moss", older)
            assertEquals(NextStep.None(CanPlay.UPDATE), view().next)
        }
        nothingToPlay(CanPlay.UPDATE, "moss")
        shelf.put("moss", PackBook(moss, 4))
        assertEquals(open, view().scene)
    }

    @Test
    fun `the view shows a new file at once`() = runBlocking {
        withMoss()
        saga.activatePack("moss")
        shelf.put("moss", null)
        val seen = async(Dispatchers.Default) { withTimeoutOrNull(10_000) { saga.view.first { it.next is NextStep.Prologue } } }
        kotlinx.coroutines.delay(200)
        shelf.put("moss", PackBook(moss, 3))
        assertEquals("moss", seen.await()?.pack)
    }

    @Test
    fun `restart and forget keep the embers spent`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        richWith(100.0)
        saga.buyGear("moss", "helm")
        scene("leap")
        val embers = embers()
        val replaced = SagaWrites.replaced.value
        assertTrue(saga.restartStory("moss"))
        assertEquals("typed lines are void", replaced + 1, SagaWrites.replaced.value)
        assertEquals(NextStep.Prologue("p1"), view().next)
        assertEquals("a new Shade stands", 0 to "Damp", view().shade!!.let { it.damage to it.name })
        assertEquals(listOf<Any>(embers, "Warrior", 1), listOf(embers(), view().classId, game().pack("moss")!!.gear.size))

        val present = saga.exportSave()
        val kept = mutableListOf<String>()
        assertTrue(saga.forgetPack("moss") { kept += it })
        assertEquals("a copy first", listOf(present), kept)
        val left = game().pack("moss")!!
        assertEquals(listOf<Any?>(1L, false, null, 0), listOf(left.gen, left.on, left.story, left.gear.size))
        assertEquals(embers, embers())
        assertEquals(emptyMap<String, Any>(), view().gear.hero.worn)
        assertEquals("the other story is as it was", 1L, game().tale.prologueWalked)

        assertTrue("the file brings it back", saga.importSave(present))
        assertEquals(listOf("helm"), game().pack("moss")!!.gear.map { it.item })
    }

    @Test
    fun `a change of a pack that is not active voids nothing typed`() = runBlocking {
        withMoss()
        throughPrologue()
        val replaced = SagaWrites.replaced.value
        saga.restartStory("moss")
        saga.uninstallPack("moss")
        saga.installPack("moss", 2, "Moss", "Ann", 3)
        assertEquals(replaced, SagaWrites.replaced.value)
        val same = held()
        assertTrue("again", saga.installPack("moss", 2, "Moss", "Ann", 3))
        assertTrue("unknown", saga.activatePack("fern"))
        assertTrue("unknown", saga.uninstallPack("fern"))
        assertEquals(same, held())
        saga.activatePack("moss")
        assertEquals(replaced + 1, SagaWrites.replaced.value)
    }

    @Test
    fun `a change of a pack that fails half way changes nothing`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        richWith(100.0)
        val was = held()
        val replaced = SagaWrites.replaced.value
        assertTrue("no copy, no forgetting", runCatching { saga.forgetPack("moss") { throw java.io.IOException("no space") } }.isFailure)
        assertEquals(was, held())
        breakWrites()
        val steps = listOf<suspend () -> Any?>(
            { saga.forgetPack("moss") {} }, { saga.restartStory("moss") }, { saga.uninstallPack("moss") }, { saga.activatePack(LANTERN_ROAD) },
            { saga.installPack("fern", 1, "Fern", "Ann", 1) }, { saga.openNext() }, { saga.buyGear("moss", "helm") },
        )
        steps.forEachIndexed { i, step ->
            assertTrue("step $i", runCatching { step() }.isFailure)
            assertEquals("step $i", was, held())
        }
        assertEquals("nothing typed is void", replaced, SagaWrites.replaced.value)
        assertEquals("the gold came back", 100.0, character().gold, 0.0)
        assertEquals(emptyList<EventLogEntity>(), purchases())
    }

    @Test
    fun `no pack is changed while a newer game waits or the game is damaged`() = runBlocking {
        withMoss()
        throughPrologue()
        markNewer()
        val was = held()
        assertFalse(saga.installPack("fern", 1, "Fern", "Ann", 1))
        assertFalse(saga.forgetPack("moss") { error("no copy of what stays") })
        assertEquals(was, held())
        breakHead("broken")
        assertFalse(saga.activatePack("moss"))
        assertFalse(saga.restartStory("moss"))
        assertEquals("", view().pack)
    }

    @Test
    fun `an open result is checked against the book of its pack, if that is here and new enough`() = runBlocking {
        withMoss()
        throughPrologue()
        saga.activatePack("moss")
        scene("a")
        saga.openNext()
        saga.choose("leap", false, emptyMap())
        val file = saga.exportSave()
        val other = file.replace("\"choice\":\"leap\"", "\"choice\":\"gone\"")
        assertTrue(other != file)
        assertFalse(saga.importSave(other))
        assertTrue(saga.importSave(file))
        // Another device may have played it with a newer package.
        shelf.put("moss", PackBook(moss, 2))
        assertTrue(saga.importSave(other))
        assertEquals(NextStep.None(CanPlay.UPDATE), view().next)
        shelf.put("moss", null)
        assertTrue(saga.importSave(other))
        assertEquals(NextStep.None(CanPlay.NO_FILES), view().next)
        assertEquals("gone", mossTale().choices.last().choice)
    }

    // ------------------------------------------------------------ other languages

    /** Every text with "sk " in front: enough to see which book is shown. */
    private fun slovak(of: SagaBook) = PackLang.english(of).mapValues { "sk " + it.value.first }

    private val speak = MutableStateFlow(Speak())

    private fun slovakDevice() {
        speak.value = Speak(device = listOf("sk-SK", "en-US"))
    }

    /** "moss" with Slovak texts, active. */
    private suspend fun withSlovakMoss(moss: SagaBook = this.moss) {
        val talk = PackBook(moss, 3, mapOf("sk" to slovak(moss)))
        saga = SagaRepository(sagaDb, core, Shelf("moss" to talk), { ZoneId.of("UTC") }, { 42L }, speak = speak)
        saga.collectEmbers()
        assertTrue(saga.installPack("moss", 1, "Moss", "Ann", 3))
        saga.activatePack("moss")
    }

    @Test
    fun `the language changes with a scene open, and only English is saved`() = runBlocking {
        withSlovakMoss()
        saga.openNext()
        val english = view()
        val before = game()
        assertEquals("en" to "T p1", english.lang to english.scene!!.scene.title)

        slovakDevice()
        val shown = view()
        assertEquals("sk" to "sk T p1", shown.lang to shown.scene!!.scene.title)
        assertEquals("sk Moss, sk Mould.", shown.scene!!.scene.text)
        assertEquals("sk Mould", shown.scene!!.scene.inputs.single().default)
        assertEquals("sk Mould", shown.words["nemesis"])
        assertEquals("sk Moss", shown.book!!.title)
        assertEquals("the game is as before", before, game())
        assertEquals("the English book for all else", "Moss", saga.book("moss")!!.title)

        saga.choose("a", false, mapOf("nemesis" to "sk Mould"))
        assertEquals("Mould", mossTale().words.toMap()["nemesis"])
        assertEquals("sk Done.", view().scene!!.result!!.outcome.text)
        saga.finishScene()
        assertEquals("sk T p1", view().chronicle.single().title)
        assertEquals("sk Mould", view().words["nemesis"])

        speak.value = speak.value.copy(choice = "en")
        assertEquals("Mould", view().words["nemesis"])
        assertEquals("T p1", view().chronicle.single().title)
    }

    @Test
    fun `a word of one's own stays as typed`() = runBlocking {
        slovakDevice()
        withSlovakMoss()
        saga.openNext()
        saga.choose("a", false, mapOf("nemesis" to "Fog"))
        assertEquals("Fog", mossTale().words.toMap()["nemesis"])
        assertEquals("Fog", view().words["nemesis"])
    }

    @Test
    fun `a fixed task title is translated only where it is shown`() = runBlocking {
        withSlovakMoss()
        val held = held()
        val pack = held.game!!.pack("moss")!!
        val fallen = pack.copy(story = pack.story!!.copy(shades = listOf(LanternShade(1, 20, fellBy = "A task"))))
        LanternStore(sagaDb).write(held, held.copy(game = held.game!!.withPack(fallen)))
        slovakDevice()
        val shown = view()
        assertEquals(FallenShade("sk Damp", "sk „Úloha“ dried it."), shown.fallen.single())
        assertEquals("sk Damp", shown.gear.waiting!!.shadeName)
        assertEquals("A task", mossTale().shades.single().fellBy)
    }

    @Test
    fun `a task the player named like a fixed title keeps its name`() = runBlocking {
        withSlovakMoss()
        slovakDevice()
        for ((id, title) in listOf("mine" to "A task", "gone" to "A task")) {
            if (id == "mine") {
                core.insertTask(TaskEntity(id = id, type = "habit", title = title, createdAt = 0L, updatedAt = 0L))
            }
            core.insertImportedLog(
                EventLogEntity(
                    timestamp = nowMs, kind = "complete", taskType = "habit", taskId = id, taskTitle = title, uid = "own-$id", dev = "other",
                ),
            )
        }
        saga.collectEmbers()
        assertEquals(listOf("A task", "Úloha"), view().today.strikes.map { it.title }.sorted())
    }

    @Test
    fun `a fixed title is in the language of the screens, also over an English story`() = runBlocking {
        saga = SagaRepository(sagaDb, core, shelf, { ZoneId.of("UTC") }, { 42L }, speak = speak)
        slovakDevice()
        core.insertImportedLog(
            EventLogEntity(
                timestamp = nowMs, kind = "complete", taskType = "habit", taskId = "gone", taskTitle = "A task", uid = "own-gone", dev = "other",
            ),
        )
        saga.collectEmbers()
        assertEquals(listOf("Úloha"), view().today.strikes.map { it.title })
    }

    @Test
    fun `a default of the second scene that asks for the same word is translated too`() = runBlocking {
        val twice = moss.copy(
            scenes = moss.scenes.map {
                if (it.id == "r2") it.copy(inputs = listOf(NameInput("nemesis", "Name it", "Rot", maxLength = 8))) else it
            },
        )
        withSlovakMoss(twice)
        val held = held()
        val pack = held.game!!.pack("moss")!!
        val named = pack.copy(story = pack.story!!.copy(words = listOf("nemesis" to "Rot")))
        LanternStore(sagaDb).write(held, held.copy(game = held.game!!.withPack(named)))
        slovakDevice()
        assertEquals("sk Rot", view().words["nemesis"])
    }

    @Test
    fun `an English player sees what was there before`() = runBlocking {
        saga.collectEmbers()
        saga.openNext()
        val before = view()
        saga = SagaRepository(
            sagaDb, core, OwnBook(book, mapOf("sk" to slovak(book))), { ZoneId.of("UTC") }, { 42L }, speak = speak,
        )
        speak.value = Speak(device = listOf("en-GB", "sk-SK"))
        assertEquals(before, view())
    }
}
