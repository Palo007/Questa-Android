package com.example.data.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.clock.DefaultHlcClock
import com.example.data.boot.BootGate
import com.example.data.local.AppDatabase
import com.example.data.local.entities.CharacterEntity
import com.example.data.sync.backup.BackupPrefs
import com.example.data.sync.SerializationEngine
import com.example.saga.OwnBook
import com.example.saga.PackBook
import com.example.saga.SagaBook
import com.example.saga.SagaRepository
import com.example.saga.Stage
import com.example.saga.data.GameHeadEntity
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternParse
import com.example.saga.shared.activate
import com.example.saga.shared.canon
import com.example.saga.shared.install
import com.example.saga.shared.pack
import com.example.saga.shared.parseLantern
import com.example.saga.shared.uninstall
import com.example.saga.shared.withPack
import com.example.startup.StartupMigrations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/** The game in export, import and reset (CONTRACT.md section 8), on the web app's vector file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternBackupTest {
    private lateinit var coreDb: AppDatabase
    private lateinit var sagaDb: LanternDatabase
    private lateinit var core: RpgRepository
    private lateinit var sync: SyncDataStore
    private lateinit var prefs: BackupPrefs
    private lateinit var lantern: StoredLanternBackup
    private lateinit var saga: SagaRepository
    private lateinit var shelf: OwnBook
    private var syncAsked = 0
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var linked = false
    private val kept = mutableListOf<Pair<String, Boolean>>()
    private val clock = BootGate.clock
    private val zone = BootGate.zoneProvider
    private val now = 1772524800000L // 2026-03-03, a day after the vector's last one

    private val vector: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/lantern/backup-with-game.json")!!.readBytes().toString(Charsets.UTF_8),
    ).jsonObject
    private val plain = JsonObject(vector.filterKeys { it != "lantern" })

    @Before fun setUp() {
        AppBootQuiesce.quiesce()
        BootGate.clock = { now }
        BootGate.zoneProvider = { ZoneId.of("Europe/Bratislava") }
        val context = ApplicationProvider.getApplicationContext<Context>()
        coreDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sagaDb = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).allowMainThreadQueries().build()
        sync = SyncDataStore(context)
        core = RpgRepository(
            coreDb.characterDao(), coreDb.taskDao(), coreDb.rewardDao(), coreDb.eventLogDao(),
            coreDb.tagDao(), coreDb.deviceDao(), coreDb.charHistoryDao(), coreDb.tombstoneDao(),
            coreDb.customViewDao(), coreDb.snapshotExtrasDao(), coreDb.metricsExtrasDao(),
            sync, database = coreDb, hlc = DefaultHlcClock(1_000L) { },
        )
        val file = File(context.cacheDir, "lantern-backup-${System.nanoTime()}.preferences_pb")
        prefs = BackupPrefs(PreferenceDataStoreFactory.create(scope = scope) { file })
        runBlocking { core.insertCharacter(CharacterEntity(lvl = 5, cls = "Mage", updatedAt = 7L)) }
        val book = SagaRepository.ownBook(context)
        shelf = OwnBook(book)
        saga = SagaRepository(sagaDb, core, shelf, { ZoneId.of("Europe/Bratislava") }, { 1L }, connected = { linked })
        lantern = StoredLanternBackup(
            sagaDb, { saga }, connected = { linked }, gameOn = { false },
            keepCopy = { text, damaged -> kept += text to damaged }, askSync = { syncAsked++ },
        )
    }

    @After fun tearDown() {
        scope.cancel()
        sagaDb.close()
        coreDb.close()
        BootGate.clock = clock
        BootGate.zoneProvider = zone
        AppBootQuiesce.quiesce()
    }

    private fun importer() = SectionImporter(core, sync, prefs, null, lantern)
    private fun live(game: LanternBackup = lantern) = LiveBackupSource(core, sync, prefs, null, game)
    private suspend fun text(sections: Set<Section>? = null, game: LanternBackup = lantern) =
        CanonicalJson.stringifyPretty(live(game).exporter { now }.export(sections))
    private suspend fun export(sections: Set<Section>? = null) = live().exporter { now }.export(sections)
    private suspend fun load(file: JsonObject, mode: ImportMode = ImportMode.REPLACE, sections: Set<Section> = Section.entries.toSet()) =
        importer().importBackup(file, sections, mode)
    private suspend fun game(): LanternGame? = LanternStore(sagaDb).read().game
    private val LanternGame.road get() = pack(LANTERN_ROAD)!!.story!!
    private suspend fun pending() = LanternStore(sagaDb).read().local.pending
    private fun meta(file: JsonObject) = file["_backup"]!!.jsonObject
    private fun withGame(game: JsonElement) = JsonObject(plain + ("lantern" to game))
    private fun changed(vararg kv: Pair<String, JsonElement>) = JsonObject(vector["lantern"]!!.jsonObject + kv)
    private val onlyGame get() = JsonObject(mapOf("lantern" to vector["lantern"]!!))

    @Test fun noGame_orBoxUnticked_theFileIsByteForByteAsBefore() = runBlocking {
        val before = text(game = NoLanternBackup)
        assertEquals(before, text())
        assertFalse("lantern" in before)
        load(vector)
        val asBefore = text(game = NoLanternBackup)
        assertEquals(asBefore, text(Section.entries.toSet() - Section.LANTERN))
        assertFalse("sections" in meta(export(Section.entries.toSet() - Section.LANTERN)))
    }

    /** In the file the events stand apart, so the game is the last key of S: the web app's "directly before events". */
    @Test fun aFullFile_holdsTheGame_andItComesBackUnchanged() = runBlocking {
        load(vector)
        val file = export()
        assertEquals(listOf("lantern", "events"), importer().decode(file).keys.filter { it != "_backup" }.takeLast(2))
        assertFalse("partial" in meta(file))
        val own = game()!!
        assertEquals(canon(own), canon(importer().read(file).game.game!!))
    }

    @Test fun onlyTheGame_isAPartialFile_andImportsNothingElse() = runBlocking {
        load(vector)
        val file = export(setOf(Section.LANTERN))
        assertEquals("[\"lantern\"]", meta(file)["sections"]!!.jsonArray.toString())
        assertFalse("tasks" in file || "char" in file)
        lantern.wipe()
        core.insertCharacter(CharacterEntity(lvl = 30, cls = "Mage", updatedAt = 9L))
        val result = load(file)
        assertEquals(listOf(Section.LANTERN), result.sections)
        assertEquals(20260301, game()!!.startDay)
        assertEquals(30, core.getCharacterSync().lvl)
    }

    @Test fun theClass_comesWithTheGame_withoutANewStampWhileNotConnected() = runBlocking {
        load(vector)
        core.insertCharacter(CharacterEntity(lvl = 5, cls = "Mage", updatedAt = 9L))
        load(onlyGame)
        assertEquals("Warrior", core.getCharacterSync().cls)
        assertEquals(9L, core.getCharacterSync().updatedAt)
        linked = true
        core.insertCharacter(CharacterEntity(lvl = 5, cls = "Mage", updatedAt = 9L))
        load(onlyGame)
        assertTrue(core.getCharacterSync().updatedAt > 9L)
    }

    @Test fun replace_keepsACopy_andIsPendingOnlyWhenConnected() = runBlocking {
        load(vector)
        assertNull(pending())
        assertTrue(kept.isEmpty())
        load(vector)
        assertNull(pending())
        assertEquals(listOf(false), kept.map { it.second })
        linked = true
        load(vector)
        assertNotNull(pending())
    }

    @Test fun merge_keepsTheFurtherGame_andMergeIntoNothingIsNotPending() = runBlocking {
        linked = true
        load(vector, ImportMode.MERGE)
        assertNull(pending())
        val further = game()!!
        load(withGame(changed("story" to JsonObject(vector["lantern"]!!.jsonObject["story"]!!.jsonObject + ("walked" to JsonPrimitive(0))))), ImportMode.MERGE)
        assertEquals(further.road.walked, game()!!.road.walked)
        assertNull(pending())
        assertTrue(kept.isEmpty())
    }

    @Test fun aDamagedOrNewerGame_theTasksAreImported_andItIsSaid() = runBlocking {
        for ((bad, message) in listOf(
            JsonPrimitive("x") to "The Lantern Road in this file is damaged and was skipped.",
            changed("v" to JsonPrimitive(99)) to "The Lantern Road in this file needs a newer Questa and was skipped.",
        )) {
            val result = load(withGame(bad))
            assertEquals(message, result.gameNote)
            assertNull(game())
            assertTrue("h1" in text(game = NoLanternBackup))
        }
    }

    @Test fun theGame_isNeverKeptWithTheTasks() = runBlocking {
        load(vector)
        val leftOver = "{\"lantern\":{\"v\":1}}" // stored by an older version
        core.saveSnapshotExtrasJson(leftOver)
        assertFalse("lantern" in live(NoLanternBackup).fullLocalState().toSnapshot())
        load(vector, sections = setOf(Section.PREFS))
        assertFalse("lantern" in SerializationEngine.parseExtraJson(core.getSnapshotExtrasJson())!!)
    }

    @Test fun theKeySwitch_writesItsLocalFileWithoutADamagedGame() = runBlocking {
        sagaDb.dao().putHead(GameHeadEntity(text = "{oops"))
        val file = StartupMigrations.preSwitchExporter { live() }.export(null)
        assertFalse("lantern" in file)
        assertTrue("_backup" in file)
    }

    @Test fun theImportDialog_saysThatAnUnreadableGameWillBeReplaced() = runBlocking {
        val file = lanternPart(vector["lantern"]).game!!
        for ((stored, what, unticked) in listOf(Triple("{oops", "a damaged game", false), Triple("{\"v\":99}", "a game from a newer Questa", true))) {
            sagaDb.dao().putHead(GameHeadEntity(text = stored))
            val (line, untick) = lantern.preview(file)
            assertEquals("Here: $what. It will be replaced; a safety copy is kept. In the file: ${lantern.where(file)}.", line)
            assertEquals(unticked, untick)
        }
    }

    @Test fun aRefusedGame_isSaidDamaged_aThrownErrorNotSaved() = runBlocking {
        for ((answer, said) in listOf<Pair<() -> Boolean, String>>(
            { false } to "The Lantern Road in this file is damaged and was skipped.",
            { throw IllegalStateException("disk") } to "The Lantern Road could not be saved on this device.",
        )) {
            val game = object : LanternBackup by NoLanternBackup {
                override suspend fun import(game: LanternGame, merge: Boolean) = answer()
            }
            val result = SectionImporter(core, sync, prefs, null, game).importBackup(vector, Section.entries.toSet(), ImportMode.REPLACE)
            assertEquals(said, result.gameNote)
        }
    }

    @Test fun aFailingCountOrSync_doesNotFailTheImport() = runBlocking {
        val failing = StoredLanternBackup(
            sagaDb, { saga }, connected = { true }, gameOn = { error("no prefs") },
            keepCopy = { _, _ -> }, askSync = { error("no worker") },
        )
        assertTrue(failing.import(lanternPart(vector["lantern"]).game!!, false))
        assertEquals(0, syncAsked)
        linked = true
        assertTrue(lantern.import(lanternPart(vector["lantern"]).game!!, true))
        assertEquals(1, syncAsked)
    }

    @Test fun anOldSaveFile_isAFileThatHoldsOnlyTheGame() = runBlocking {
        load(vector)
        val save = Json.parseToJsonElement(
            "{\"format\":\"lantern-road-save\",\"version\":3,\"game\":${vector["lantern"]}}",
        ).jsonObject
        lantern.wipe()
        val read = importer().read(save)
        assertTrue(ExportSections.detect(read.data).isEmpty())
        assertEquals("gBackup", read.game.game!!.gameId)
        assertEquals(listOf(Section.LANTERN), load(save).sections)
        assertEquals(20260301, game()!!.startDay)
    }

    @Test fun anUnreadableGame_theFileIsMadeWithoutIt_theAutomaticBackupIsNot() = runBlocking {
        sagaDb.dao().putHead(GameHeadEntity(text = "{oops"))
        assertFalse("lantern" in export())
        try {
            live().backupText()
            fail("no automatic backup")
        } catch (e: IllegalStateException) {
            assertEquals("The Lantern Road could not be read: the stored game is damaged.", e.message)
        }
        load(vector)
        assertEquals(20260301, game()!!.startDay)
        assertEquals(listOf("{oops" to true), kept)
    }

    /** The game screen points here when the stored game is damaged or from a newer app. */
    @Test fun aStoredGameThatCantBeRead_isReplacedByMergeToo() = runBlocking {
        for (bad in listOf("{oops", changed("v" to JsonPrimitive(99)).toString())) {
            sagaDb.dao().putHead(GameHeadEntity(text = bad))
            kept.clear()
            sagaDb.dao().clearDays()
            sagaDb.dao().clearDayTasks()
            sagaDb.dao().clearStrikes()
            assertNull(load(vector, ImportMode.MERGE).gameNote)
            assertEquals(20260301, game()!!.startDay)
            assertEquals(listOf(bad to true), kept)
        }
    }

    @Test fun aWipeThatFails_saysSo() = runBlocking {
        sagaDb.openHelper.writableDatabase.execSQL("DROP TABLE game_head")
        try {
            lantern.wipe()
            fail("must throw")
        } catch (e: IllegalStateException) {
            assertEquals("The Lantern Road could not be erased on this device. Restart the app and reset again.", e.message)
        }
    }

    @Test fun whereTheGameStands() = runBlocking {
        load(vector)
        assertEquals("stage 1, 1 scene", lantern.where(game()!!))
    }

    private val moss = PackBook(SagaBook(stages = listOf(Stage(1, "", listOf("m1", "m2", "m3")))), 1)

    /** The game of the vector, with a second story that it plays. */
    private fun withMoss(roadWalked: Long? = null): LanternGame {
        val own = lanternPart(vector["lantern"]).game!!
        val both = activate(install(own, "moss", 2, "Moss", "Ann", 1, now), "moss", now)
        val road = both.pack(LANTERN_ROAD)!!
        val pack = both.pack("moss")!!
        return both.withPack(pack.copy(story = pack.story!!.copy(prologueWalked = 1, walked = 2)))
            .withPack(road.copy(story = road.story!!.let { it.copy(walked = roadWalked ?: it.walked) }))
    }

    @Test fun storyPackages_areInTheFile_andTheMissingOnesAreNamed() = runBlocking {
        val result = load(withGame(Json.parseToJsonElement(canon(withMoss()))))
        assertTrue(Section.LANTERN in result.sections)
        assertEquals("Install here: Moss", result.gameNote)
        assertEquals("moss", game()!!.active.pack)
        val file = export()
        lantern.wipe()
        shelf.books.value += "moss" to moss
        val again = load(file)
        assertNull("its files are here", again.gameNote)
        assertEquals(2L, game()!!.pack("moss")!!.story!!.walked)
        shelf.books.value -= "moss"
        assertEquals("Install here: Moss", load(export(setOf(Section.LANTERN))).gameNote)
        saga.uninstallPack("moss")
        assertEquals("off: nothing is missing", emptyList<String>(), lantern.missing())
    }

    @Test fun whereSeveralStoriesStand() = runBlocking {
        val road = "The Lantern Road: stage 1, 1 of ${SagaRepository.ownBook(ApplicationProvider.getApplicationContext()).road.size} scenes"
        assertEquals("Moss: 2 scenes; $road", lantern.where(withMoss()))
        shelf.books.value += "moss" to moss
        assertEquals("Moss: stage 1, 2 of 3 scenes; $road", lantern.where(withMoss()))
        assertEquals("1 scene", NoLanternBackup.where(lanternPart(vector["lantern"]).game!!))
        val none = uninstall(uninstall(withMoss(), "moss", now + 1), LANTERN_ROAD, now + 1)
        assertEquals("no story", lantern.where(none))
    }

    @Test fun theOwnGameIsFurther_onTheStoryThatTheFilePlays() = runBlocking {
        val own = withMoss(roadWalked = 5)
        assertTrue(lantern.import(own, false))
        val behind = lanternPart(vector["lantern"]).game!!
        assertTrue("on The Lantern Road", lantern.preview(behind).second)
        val further = withMoss(roadWalked = 0).let { g -> g.withPack(g.pack("moss")!!.let { it.copy(story = it.story!!.copy(walked = 3)) }) }
        assertFalse("the file plays Moss and is further there", lantern.preview(further).second)
        assertTrue(lantern.preview(withMoss().let { g -> g.withPack(g.pack("moss")!!.let { it.copy(story = it.story!!.copy(walked = 1)) }) }).second)
    }

    @Test fun aForgottenStory_staysForgottenAfterMerge_andComesBackWithReplace() = runBlocking {
        assertTrue(lantern.import(withMoss(), false))
        val file = export(setOf(Section.LANTERN))
        var copy = ""
        assertTrue(saga.forgetPack("moss") { copy = it })
        assertTrue("the safety copy has it", "\"moss\"" in copy)
        load(file, ImportMode.MERGE)
        assertNull(game()!!.pack("moss")!!.story)
        assertFalse(game()!!.pack("moss")!!.on)
        load(file)
        assertEquals(2L, game()!!.pack("moss")!!.story!!.walked)
        assertTrue(game()!!.pack("moss")!!.on)
        saga.forgetPack("moss") {}
        load(Json.parseToJsonElement(copy).jsonObject)
        assertEquals("from the safety copy too", 2L, game()!!.pack("moss")!!.story!!.walked)
    }

    /** Such a number is fine in Dropbox, but a made-up file must not push the counters to their end. */
    @Test fun aFileWithCountersNearTheirEnd_isDamaged() = runBlocking {
        val high = withMoss().copy(epoch = 900_001)
        assertTrue(parseLantern(canon(high)) is LanternParse.Ok)
        val said = "The Lantern Road in this file is damaged and was skipped."
        val value = Json.parseToJsonElement(canon(high))
        assertEquals(said, lanternPart(value).problem)
        val save = JsonObject(mapOf("format" to JsonPrimitive("lantern-road-save"), "version" to JsonPrimitive(3), "game" to value))
        assertEquals(said, importer().read(save).game.problem)
    }
}
