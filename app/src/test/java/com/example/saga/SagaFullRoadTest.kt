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
import com.example.data.local.entities.RewardEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.SyncDataStore
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.packs.PackLang
import com.example.saga.packs.StrictJson
import com.example.saga.shared.GearRow
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternChoice
import com.example.saga.shared.LanternClass
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternRow
import com.example.saga.shared.LanternShade
import com.example.saga.shared.LanternStory
import com.example.saga.shared.balance
import com.example.saga.shared.pack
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
import java.io.File
import java.time.ZoneId
import java.util.Random

/** The shipped book on a game that had walked the first five stages before there were more. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SagaFullRoadTest {
    private val start = 1_792_144_800_000L
    private var nowMs = start
    private var seed = Random(0)
    private val speak = MutableStateFlow(Speak())

    private lateinit var coreDb: AppDatabase
    private lateinit var sagaDb: LanternDatabase
    private lateinit var core: RpgRepository
    private lateinit var saga: SagaRepository
    private lateinit var savedClock: () -> Long
    private lateinit var savedZone: () -> ZoneId

    private val book: SagaBook = SagaContent.load(
        File("src/main/assets/${SagaContent.DIR}").listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }.map { it.readText() },
    )
    private val slovak = PackLang.checked(StrictJson.parse(File("src/main/assets/saga/sk/text.json").readBytes()), book, null)!!

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        savedClock = BootGate.clock
        savedZone = BootGate.zoneProvider
        BootGate.clock = { nowMs }
        BootGate.zoneProvider = { ZoneId.of("UTC") }
        begin()
    }

    /** Empty databases. */
    private fun begin() {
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
        runBlocking { core.insertCharacter(CharacterEntity(lvl = 2, xp = 10, gold = 5.0, mp = 25, updatedAt = 0L)) }
        saga = SagaRepository(
            sagaDb, core, OwnBook(book, mapOf("sk" to slovak)), { ZoneId.of("UTC") }, { seed.nextLong() }, speak = speak,
        )
    }

    private fun end() {
        sagaDb.close()
        coreDb.close()
    }

    @After
    fun tearDown() {
        end()
        BootGate.clock = savedClock
        BootGate.zoneProvider = savedZone
        AppBootQuiesce.quiesce()
    }

    private val LanternGame.tale: LanternStory get() = pack(LANTERN_ROAD)!!.story!!
    private fun view() = runBlocking { saga.view.first() }
    private fun game() = runBlocking { LanternStore(sagaDb).read().game!! }

    private fun change(edit: (LanternGame) -> LanternGame) = runBlocking {
        val store = LanternStore(sagaDb)
        val held = store.read()
        store.write(held, held.copy(game = edit(held.game!!)))
    }

    private fun tell(edit: (LanternStory) -> LanternStory) = change { game ->
        val pack = game.pack(LANTERN_ROAD)!!
        game.withPack(pack.copy(story = edit(pack.story!!)))
    }

    private val oldRoad = book.stages.filter { it.number <= 5 }.flatMap { it.scenes }

    /** A game of 1.12 whose road was walked to the end by a hero of [classId] who took [pick] of each scene. */
    private fun oldFinishedGame(classId: String = "Mage", pick: (List<Choice>) -> Choice = { it.first() }) {
        runBlocking { saga.collectEmbers() }
        val virtues = SagaEngine.virtues(Virtue.of(book.classInfo(classId)!!.virtue), emptyMap())
        var hero = HeroFacts(classId, virtues, emptySet(), emptySet())
        val choices = mutableListOf<LanternChoice>()
        val words = LinkedHashMap<String, String>()
        for (id in book.prologue + oldRoad) {
            val scene = SagaEngine.resolve(book, id, hero)!!
            val choice = pick(scene.choices.filter { SagaEngine.meets(it.requires, hero) })
            val outcome = choice.result ?: choice.cost!!
            hero = hero.copy(memories = hero.memories + outcome.memories, items = hero.items + outcome.items)
            // wardThen did not exist in 1.12.
            scene.inputs.filter { it.key != "wardThen" }.forEach { words[it.key] = it.default }
            choices += if (choice.roll == null) LanternChoice(scene.id, choice.id, nowMs)
            else LanternChoice(scene.id, choice.id, nowMs, Tier.COST.id, 3L to 4L, 1, choice.roll!!.target.toLong())
        }
        val days = (1..20).map { back ->
            LanternDay(SagaEngine.dayStamp(SagaEngine.date(game().startDay).minusDays(back.toLong())), false, ('a'..'g').map { "t$it" to "" })
        }.reversed()
        change { game ->
            val pack = game.pack(LANTERN_ROAD)!!
            val story = pack.story!!.copy(
                content = 1, prologueWalked = 3, walked = oldRoad.size.toLong(), spent = oldRoad.size.toLong(), open = null,
                choices = choices, words = words.toList(), memories = hero.memories.toList(), items = hero.items.toList(),
                shades = (1L..5L).map { LanternShade(it, 20, fellBy = "Run") },
            )
            game.copy(
                startDay = days.first().day, days = days, heroClass = LanternClass(classId, 0, 1),
                // Every finished task left a hit, here at no Shade.
                strikes = days.flatMap { day -> day.tasks.map { LanternRow(day.day, it.first, listOf(LanternHit(1, "0", 0))) } } + listOf(
                    LanternRow(days.last().day, "", listOf(LanternHit(9, "$LANTERN_ROAD:5", 0))),
                    LanternRow(days.last().day, "h1", listOf(LanternHit(2, "$LANTERN_ROAD:5", 0))),
                    LanternRow(days.last().day, "h2", listOf(LanternHit(3, "$LANTERN_ROAD:5", 0), LanternHit(9, "0", -1))),
                    LanternRow(days.last().day, "gone", listOf(LanternHit(8, "$LANTERN_ROAD:5", 0))),
                ),
            ).withPack(
                pack.copy(
                    story = story,
                    gear = listOf(GearRow(book.gear.first { !it.rare }.id, "wit", 1, nowMs, 0)),
                    finds = listOf(days.last().day to book.finds.first().id),
                ),
            )
        }
    }

    @Test
    fun `an old finished game goes on into the sixth stage with all it had`() = runBlocking {
        oldFinishedGame()
        val old = game()
        saga.collectEmbers()
        val now = game()
        val next = view().next as NextStep.Road
        assertEquals(Triple("s6_inn", 6, 1), Triple(next.sceneId, next.stage.number, next.numberInStage))
        assertNotNull("the map of the stage", next.stage.opening)
        assertEquals("The Scorekeeper", view().shade!!.name)
        assertFalse(view().shade!!.fallen)
        fun kept(g: LanternGame) = listOf(
            g.tale.memories, g.tale.items, g.tale.words, g.tale.choices, g.tale.walked, g.tale.content,
            g.pack(LANTERN_ROAD)!!.gear, g.pack(LANTERN_ROAD)!!.finds, g.days, g.strikes, balance(g),
        )
        assertEquals("reading it changes nothing", kept(old), kept(now))
        assertEquals(1L, now.tale.content)
        assertEquals(old.tale.shades, now.tale.shades.filter { it.stage <= 5 })

        saga.openNext()
        val opened = game()
        assertEquals("s6_inn", opened.tale.open!!.scene)
        assertEquals("only a scene that is opened needs the new app", 2L, opened.tale.content)
        assertEquals(balance(old) - 1, balance(opened))
        assertEquals(kept(old).take(5), kept(opened).take(5))
        assertEquals(kept(old).slice(6..9), kept(opened).slice(6..9))
    }

    /** Sets the hero in front of [sceneId] with [words] saved and opens it. */
    private fun openAt(sceneId: String, words: Map<String, String>) = runBlocking {
        oldFinishedGame()
        tell { it.copy(walked = book.road.indexOf(sceneId).toLong(), words = it.words + words.toList()) }
        saga.collectEmbers()
        saga.openNext()
        assertEquals(sceneId, game().tale.open!!.scene)
    }

    /** The bonus shown for the first open roll of [sceneId], and the one the game then stored. */
    private fun rolled(sceneId: String, words: Map<String, String>): Triple<ChoiceView, Int, LanternChoice> {
        openAt(sceneId, words)
        val shown = view().scene!!.choices.first { it.choice.roll != null && !it.locked }
        runBlocking { saga.choose(shown.choice.id, false, emptyMap()) }
        val record = game().tale.choices.last()
        end()
        begin()
        return Triple(shown, shown.bonus, record)
    }

    @Test
    fun `the ward adds one to a roll of its stage, in the odds and in the record`() {
        val ward = mapOf("wardThen" to "I start")
        val stage = book.stages.single { it.ward != null }
        assertEquals("wardThen", stage.ward)
        fun rolling(st: Stage) = st.scenes.first { id -> book.scene(id)!!.choices.any { it.roll != null && it.requires == null } }
        val inside = rolling(stage)
        val (plain, plainBonus, plainRecord) = rolled(inside, emptyMap())
        val (warded, wardedBonus, wardedRecord) = rolled(inside, ward)
        assertEquals(listOf(0, 1), listOf(plain.ward, warded.ward))
        assertEquals(plainBonus + 1, wardedBonus)
        val target = warded.choice.roll!!.target
        assertEquals(SagaEngine.odds(target, wardedBonus), warded.odds)
        assertEquals(SagaEngine.odds(target, wardedBonus + SagaEngine.SKILL_BONUS), warded.oddsWithSkill)
        assertEquals(plainBonus.toLong(), plainRecord.bonus)
        assertEquals(wardedBonus.toLong(), wardedRecord.bonus)

        val outside = rolling(book.stages.single { it.number == 7 })
        val (without, _, _) = rolled(outside, emptyMap())
        val (with, _, record) = rolled(outside, ward)
        assertEquals(0, with.ward)
        assertEquals(without.bonus, with.bonus)
        assertEquals(without.bonus.toLong(), record.bonus)
    }

    @Test
    fun `helpers, rewards and habits are offered, the village grows and the finder brings the find`() = runBlocking {
        for ((id, type) in listOf("h1" to "habit", "h2" to "daily", "t1" to "todo")) {
            core.insertTask(TaskEntity(id = id, type = type, title = "Task $id", createdAt = 0L, updatedAt = 0L))
        }
        core.insertReward(RewardEntity(id = "r1", title = "Tea", cost = 5.0, createdAt = 0L, updatedAt = 0L))
        oldFinishedGame()
        tell { it.copy(memories = (it.memories + "FOX").distinct()) }
        change { g -> g.withPack(g.pack(LANTERN_ROAD)!!.copy(finds = listOf(SagaEngine.dayOf(nowMs, ZoneId.of("UTC")) to book.finds[3].id))) }
        val v = view()
        assertEquals("dead strikes and lost tasks do not count", listOf("Task h2", "Task h1"), v.helpers)
        assertEquals(listOf("Tea"), v.rewards)
        assertEquals(setOf("Task h1", "Task h2"), v.tasks.map { it.title }.toSet())
        assertEquals("seven a day, and h1, h2 and the lost one", 143, v.doneTasks)
        assertEquals(book.progress.last { it.at <= 143 }.picture, v.village!!.name)
        assertEquals(FindView(book.finds[3].text, book.finds[3].picture), v.today.find)
        assertEquals(book.finder!!.picture, v.today.finder!!.name)
        assertEquals(book.finder!!.line, v.today.finderLine)
        assertEquals(book.shades.filter { it.stage <= 5 }.map { it.fallPicture }, v.fallen.map { it.picture?.name })

        tell { it.copy(memories = it.memories - "FOX") }
        assertNull(view().today.finder)
        assertNotNull(view().today.find)
        tell { it.copy(memories = it.memories + "FOX", walked = 0) }
        assertNull("not before its stage", view().today.finder)
    }

    /** From an old finished game to the last scene, any open choice, any answer. */
    private fun playOn(number: Long, lang: String, classId: String) = runBlocking {
        val random = Random(number)
        val shownBook = if (lang == "sk") PackLang.lay(book, slovak) else book
        seed = Random(number + 100)
        speak.value = Speak(choice = lang)
        oldFinishedGame(classId) { it[random.nextInt(it.size)] }
        val where = "$lang $number"
        var steps = 0
        while (true) {
            assertTrue("$where: no end", ++steps < 200)
            saga.collectEmbers()
            val v = view()
            val next = v.next
            if (next is NextStep.RoadGoesOn) break
            if (next is NextStep.Road && next.guarded) {
                tell { t -> t.copy(shades = t.shades.map { if (it.stage == next.stage.number.toLong()) it.copy(fellBy = "Run") else it }) }
                continue
            }
            saga.openNext()
            val open = view().scene
            assertNotNull("$where: $next does not open", open)
            val id = open!!.scene.id
            assertEquals("$where: $id", lang, view().lang)
            val free = open.choices.filter { !it.locked }
            assertTrue("$where: stuck at $id", free.isNotEmpty())
            // As the screen does it: every field is sent, one left alone with the words it shows.
            val typed = open.scene.inputs.associate { it.key to if (random.nextBoolean()) "My ${it.key}" else it.default }
            saga.choose(free[random.nextInt(free.size)].choice.id, open.skillReady && random.nextBoolean(), typed)
            val done = view().scene!!
            assertNotNull("$where: $id has no result", done.result)
            assertTrue("$where: $id has an empty result", done.result!!.outcome.text.isNotBlank())
            val texts = listOf(done.scene.title, done.scene.text, done.result!!.outcome.text) + done.also + open.also + open.scene.choices.map { it.text }
            assertEquals("$where: $id", emptyList<String>(), texts.filter { '{' in it || '}' in it })
            assertEquals("$where: $id gains a paragraph by its own answer", open.also.size, done.also.size)
            saga.finishScene()
        }
        val v = view()
        assertEquals(where, 48 to 48, v.walked to v.roadLength)
        assertEquals(where, 2L, game().tale.content)
        assertEquals(where, 12, v.fallen.size)
        val summary = v.summary!!
        assertEquals(where, 12 to 143, summary.fallen to summary.tasks)
        assertEquals(where, 20, summary.days)
        assertTrue(where, summary.title in shownBook.titles.map { it.title })
        assertEquals(where, shownBook.kept.map { it.label }, summary.kept.map { it.label })
        assertEquals(where, listOf(1, 3, 1), summary.kept.map { it.words.size })
    }

    @Test
    fun `a random play from an old finished game always reaches the end`() {
        var number = 0L
        for (lang in listOf("en", "sk")) for (classId in listOf("Warrior", "Mage", "Ranger", "Bard")) {
            playOn(++number, lang, classId)
            end()
            begin()
        }
    }
}
