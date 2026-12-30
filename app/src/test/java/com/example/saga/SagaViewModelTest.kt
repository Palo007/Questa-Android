package com.example.saga

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.QuestaApplication
import com.example.data.local.AppDatabase
import com.example.data.sync.SafetyCopies
import com.example.saga.data.LanternDatabase
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackKind
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.SagaPage
import com.example.saga.ui.SagaViewModel
import com.example.saga.ui.StoryState
import com.example.saga.ui.StoryStep
import com.example.ui.freshMainDispatcher
import com.example.ui.settings.OneFileProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SagaViewModelTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as QuestaApplication
    private lateinit var vm: SagaViewModel

    @Before fun setUp() {
        freshMainDispatcher()
        AppBootQuiesce.quiesce()
        SagaPrefs.forApp(app).setEnabled(false)
        vm = SagaViewModel(app)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        AppBootQuiesce.quiesce()
        // Robolectric drops the native connections after each test: the next one must open its own.
        AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
    }

    /** Lets work on other threads come back to the main thread, for at most 5 s. */
    private fun waitFor(done: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
    }

    /** Waits until the game is loaded; the view stays watched, as by the open page. */
    private fun waitForBook() {
        vm.viewModelScope.launch { vm.view.collect {} }
        waitFor { vm.view.value.book != null }
        assertNotNull(vm.view.value.book)
    }

    @Test fun aFailedSave_leavesNoEmptyFileThatLooksLikeASave() {
        val provider = Robolectric.buildContentProvider(OneFileProvider::class.java).create("questa.test.saga").get()
        provider.file = File.createTempFile("game", ".json")
        try {
            // Switched off meanwhile: there is no game to save.
            vm.exportTo(Uri.parse("content://questa.test.saga/document/1"))
            waitFor { provider.deleted.isNotEmpty() }
            assertEquals(1, provider.deleted.size)
        } finally {
            provider.file.delete()
        }
    }

    @Test fun linesTypedForAnErasedGame_areForgotten() {
        val db = Room.inMemoryDatabaseBuilder(app, LanternDatabase::class.java).build()
        try {
            vm.drafts["p1/nemesis"] = "Mist"
            runBlocking { withContext(Dispatchers.IO) { SagaWrites.wipe(db) } }
            waitFor { vm.drafts.isEmpty() }
            assertTrue(vm.drafts.isEmpty())
        } finally {
            db.close()
        }
    }

    /** The Lantern Road's story in a saved game. */
    private fun story(file: String): JsonObject =
        Json.parseToJsonElement(file).jsonObject.getValue("game").jsonObject.getValue("packs").jsonArray
            .single { it.jsonArray[0].jsonPrimitive.content == LANTERN_ROAD }
            .jsonArray[1].jsonObject.getValue("story").jsonObject

    @Test fun theSharedRepositoryIsUsed_andEachActionOfThePlayerIsTold() {
        var opened = 0
        var told = 0
        val shared = SharedSaga { opened++; SagaRepository.open(app, app.repository) }
        vm.viewModelScope.cancel()
        vm = SagaViewModel(app, shared) { told++ }
        try {
            vm.setEnabled(true)
            waitForBook()
            val game = runBlocking { shared.get() }
            vm.open()
            vm.openNext()
            waitFor { told > 0 }
            assertEquals("one action, not the look at the log", 1, told)
            assertEquals(1, opened)
            assertEquals(vm.view.value.book, game.book())
        } finally {
            closeGame()
        }
    }

    /** Waits for the view model's work to end before the database closes under it. */
    @Test fun `the avatar opens the gear page, every other way the road`() {
        vm.setEnabled(true)
        vm.openGear()
        assertTrue(vm.isOpen.value)
        assertEquals(SagaPage.GEAR, vm.startPage)
        vm.close()
        vm.open()
        assertEquals(SagaPage.ROAD, vm.startPage)
    }

    private fun closeGame() {
        vm.setEnabled(false)
        val job = vm.viewModelScope.coroutineContext[Job]!!
        job.cancel()
        waitFor { job.isCompleted }
        assertTrue("work of the view model still runs", job.isCompleted)
        // The next test gets a new app folder, so it must not get this open database.
        LanternDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.let {
            (it.get(null) as LanternDatabase?)?.close()
            it.set(null, null)
        }
    }

    @Test fun goingBackToTheSafetyCopy_keepsACopyOfTheGameItReplaces() {
        val dir = File(app.filesDir, "safety/game").apply { deleteRecursively() }
        try {
            vm.setEnabled(true)
            waitForBook()
            val game = SagaRepository.open(app, app.repository)
            val old = runBlocking { game.collectEmbers(); game.exportSave() }
            SafetyCopies(dir) { 1_000L }.save(ofDropbox = false, old)
            val present = runBlocking { game.openNext(); game.exportSave() }
            assertNotEquals(old, present)

            vm.viewModelScope.launch { vm.lastCopy.collect {} }
            waitFor { vm.lastCopy.value != null }
            var done: Boolean? = null
            vm.goBackTo(vm.lastCopy.value!!) { done = it }
            waitFor { done != null }

            assertEquals(true, done)
            // Loading unites the days and links; the story is the file's, as a new run: strikes of the old one are dead.
            val before = story(old)
            val run = JsonPrimitive(before.getValue("run").jsonPrimitive.long + 1)
            assertEquals(JsonObject(before + ("run" to run)), story(runBlocking { game.exportSave() }))
            waitFor { vm.lastCopy.value?.savedAt != 1_000L }
            assertEquals("the way back from the way back", present, vm.lastCopy.value!!.file.readText())
        } finally {
            closeGame()
            dir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ the stories page

    private val said = mutableListOf<String>()
    private var told = 0
    private var picked = 0
    private lateinit var shared: SharedSaga
    private val failed = "That did not work. Nothing was changed."
    private val copies get() = File(app.filesDir, "safety/game")

    /** A view model with the real files and game; only the pictures are not decoded. */
    private fun withStories(work: () -> Unit) {
        lateinit var store: PackStore
        shared = SharedSaga { store.load(); SagaRepository.open(app, app.repository, packs = store) }
        store = PackStore(app, shared::get, { LanternDatabase.getDatabase(app) }, { true }) { file, bytes -> file.writeBytes(bytes) }
        vm.viewModelScope.cancel()
        vm = SagaViewModel(app, shared, store) { told++ }
        copies.deleteRecursively()
        try {
            vm.setEnabled(true)
            waitForBook()
            vm.viewModelScope.launch { vm.stories.collect {} }
            expect("the list") { vm.stories.value.isNotEmpty() }
            work()
        } finally {
            closeGame()
            copies.deleteRecursively()
        }
    }

    private fun expect(what: String, done: () -> Boolean) {
        waitFor(done)
        assertTrue(what, done())
    }

    private fun ready() = expect("the step ends") { !vm.packWork.value.busy }

    private fun pick(name: String) {
        val uri = Uri.parse("content://questa.test.stories/${picked++}")
        val bytes = javaClass.getResourceAsStream("/lantern/samples/$name.questapack")!!.readBytes()
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        vm.checkPackage(uri)
    }

    private fun check(name: String) {
        pick(name)
        ready()
    }

    private fun install(name: String) {
        check(name)
        assertNotNull(name, vm.packWork.value.question)
        vm.installPackage { said += it }
        ready()
        assertNull(name, vm.packWork.value.problem)
        assertNull(name, vm.packWork.value.question)
    }

    private fun moss() = vm.stories.value.firstOrNull { it.id == "moss" }

    private fun mossBecomes(state: StoryState) = expect("moss is $state") { moss()?.state == state }

    @Test fun buyingInSlovak_logsTheEnglishItemAndEffect() = withStories {
        SagaPrefs.forApp(app).setStoryLanguage("sk")
        try {
            runBlocking {
                shared.get().collectEmbers()
                app.repository.insertCharacter(app.repository.getCharacterSync().copy(gold = 50.0))
            }
            vm.buyGear(LANTERN_ROAD, "kettle_hammer") { said += it }
            expect("the message") { said.isNotEmpty() }
            assertTrue(said.single(), said.single().startsWith("Kúpené: "))
            val event = runBlocking { app.repository.getLogsSinceSync(0L) }.single { it.kind == "purchase" }
            assertEquals("Kettle-Smith's Hammer", event.taskTitle)
            assertEquals("""{"effect":"Gear for the Lantern Road"}""", event.payloadJson)
        } finally {
            SagaPrefs.forApp(app).setStoryLanguage("")
        }
    }

    @Test fun aPackageIsChecked_thenAskedFor_thenInstalled() = withStories {
        check("good-moss")
        val question = vm.packWork.value.question!!
        assertTrue("the question is on the page", vm.isOpen.value)
        assertEquals(PackKind.NEW, question.choice.kind)
        assertNull(question.otherAuthor)
        assertNull("nothing is installed before the yes", moss())
        assertEquals(0, told)

        vm.installPackage { said += it }
        ready()
        assertEquals(listOf("Installed: The Moss Stair"), said)
        assertEquals("a sync is asked for", 1, told)
        mossBecomes(StoryState.READY)
        assertEquals("Questa samples", moss()!!.info!!.manifest.author)
        assertEquals("the story of the player stays the active one", LANTERN_ROAD, vm.view.value.pack)
    }

    private fun saveTo(provider: OneFileProvider) {
        ShadowToast.reset()
        vm.exportStory("moss", Uri.parse("content://questa.test.export/document/1"))
        assertTrue("one step at a time", vm.packWork.value.busy)
        expect("the export says how it went") { ShadowToast.shownToastCount() == 1 }
        ready()
        assertFalse("not on the main thread", provider.openedOnMain)
    }

    @Test fun anExportedStory_isTheFileItCameFrom() = withStories {
        install("good-moss")
        told = 0
        val provider = Robolectric.buildContentProvider(OneFileProvider::class.java).create("questa.test.export").get()
        val bytes = javaClass.getResourceAsStream("/lantern/samples/good-moss.questapack")!!.readBytes()
        provider.file = File.createTempFile("story", ".questapack")
        try {
            provider.file.writeBytes(ByteArray(bytes.size + 100)) // an older, longer file
            saveTo(provider)
            assertEquals("Exported: The Moss Stair", ShadowToast.getTextOfLatestToast())
            assertArrayEquals(bytes, provider.file.readBytes())
            assertEquals(emptyList<String?>(), provider.deleted)
            assertEquals("nothing to sync", 0, told)

            // Damaged: an older file at that place stays, the empty one the system made goes.
            File(app.noBackupFilesDir, "packs/moss/1/art/cover.webp").writeText("x")
            saveTo(provider)
            assertEquals("A file of this story is damaged. Install the story again, then export it.", ShadowToast.getTextOfLatestToast())
            assertArrayEquals(bytes, provider.file.readBytes())
            assertEquals(emptyList<String?>(), provider.deleted)
            provider.file.writeBytes(ByteArray(0))
            saveTo(provider)
            assertEquals(1, provider.deleted.size)
        } finally {
            provider.file.delete()
        }
    }

    @Test fun theSameFileIsARepair_andANewerOneAnUpdate() = withStories {
        install("good-moss")
        check("good-moss")
        assertEquals(PackKind.REPAIR, vm.packWork.value.question!!.choice.kind)
        check("good-moss-v2")
        assertEquals("another file takes the place of the question", PackKind.UPDATE, vm.packWork.value.question!!.choice.kind)
        vm.installPackage { said += it }
        ready()
        expect("version 2 is here") { moss()?.info?.manifest?.version == 2 }
        check("good-moss")
        assertEquals(PackCode.E_OLDER, (vm.packWork.value.problem as PackProblem.Refused).code)
    }

    @Test fun aWrongFile_saysWhy_andChangesNothing() = withStories {
        install("good-moss")
        told = 0
        check("moss-v1-other-bytes")
        assertEquals(PackCode.E_SAME, (vm.packWork.value.problem as PackProblem.Refused).code)
        assertNull(vm.packWork.value.question)
        vm.dropPackage()
        assertNull(vm.packWork.value.problem)
        check("newer-engine")
        assertEquals(PackCode.E_NEWER, (vm.packWork.value.problem as PackProblem.Refused).code)
        assertEquals(0, told)
        assertEquals(StoryState.READY, moss()?.state)
    }

    @Test fun cancel_installsNothing() = withStories {
        check("good-moss")
        vm.dropPackage()
        vm.installPackage { said += it }
        waitFor { said.isNotEmpty() || told > 0 }
        assertEquals(emptyList<String>(), said)
        assertNull(moss())
    }

    @Test fun aCheckWhosePageWasLeft_asksNothing() = withStories {
        pick("good-moss")
        assertTrue(vm.packWork.value.checking)
        vm.close()
        assertTrue("it still runs", vm.packWork.value.busy)
        ready()
        assertNull(vm.packWork.value.question)
        assertNull(vm.packWork.value.problem)
    }

    @Test fun anotherAuthorThatASyncBrought_isAskedAbout() = withStories {
        check("good-moss")
        assertNull(vm.packWork.value.question!!.otherAuthor)
        runBlocking { shared.get().installPack("moss", 1, "The Moss Stair", "Zed", 1) }
        vm.installPackage { said += it }
        ready()
        assertEquals("Zed", vm.packWork.value.question!!.otherAuthor)
        assertEquals(emptyList<String>(), said)
        vm.installPackage { said += it }
        ready()
        assertEquals(listOf("Installed: The Moss Stair"), said)
    }

    @Test fun aStoryIsPlayed_andStartedAgain() = withStories {
        install("good-moss")
        mossBecomes(StoryState.READY)
        told = 0
        assertFalse(StoryStep.RESTART in moss()!!.steps)
        val led = mutableListOf<Boolean>()
        vm.playStory("moss", { said += it }) { led += it }
        ready()
        mossBecomes(StoryState.PLAYING)
        expect("its first scene is on the table") { vm.view.value.pack == "moss" && vm.view.value.scene != null }
        assertEquals(1, told)
        assertEquals(listOf(true), led)

        val before = vm.view.value.scene!!.scene.id
        vm.playStory("moss", { said += it }) { led += it }
        ready()
        assertEquals("on with the same scene", listOf(true, true), led)
        assertEquals(before, vm.view.value.scene!!.scene.id)
        expect("it can start again") { StoryStep.RESTART in moss()!!.steps }
        vm.restartStory("moss") { said += it }
        ready()
        expect("it is at its beginning") { StoryStep.RESTART !in moss()!!.steps }
        assertEquals("only the install said something", listOf("Installed: The Moss Stair"), said)
    }

    @Test fun twoTaps_areOneStep() = withStories {
        install("good-moss")
        mossBecomes(StoryState.READY)
        told = 0
        said.clear()
        vm.uninstallStory("moss") { said += it }
        vm.uninstallStory("moss") { said += it }
        ready()
        mossBecomes(StoryState.REMEMBERED)
        assertEquals(1, told)
        assertEquals(emptyList<String>(), said)
        assertNull("its files are gone", moss()!!.info)
    }

    @Test fun aStepTheStoryNoLongerOffers_isNotDone() = withStories {
        vm.playStory("moss", { said += it }) { error("it leads nowhere") }
        ready()
        assertEquals(listOf(failed), said)
        assertEquals(0, told)
        assertEquals(LANTERN_ROAD, vm.view.value.pack)
    }

    @Test fun forget_keepsACopyOfTheGameFirst() = withStories {
        install("good-moss")
        mossBecomes(StoryState.READY)
        vm.forgetStory("moss") { said += it }
        ready()
        expect("moss is not listed any more") { moss() == null }
        assertTrue(copies.listFiles()!!.single().readText().contains("The Moss Stair"))
    }

    @Test fun withoutTheCopy_nothingIsForgotten() = withStories {
        install("good-moss")
        mossBecomes(StoryState.READY)
        told = 0
        said.clear()
        copies.parentFile!!.mkdirs()
        copies.writeText("in the way") // no folder can be made here
        vm.forgetStory("moss") { said += it }
        ready()
        assertEquals(listOf(failed), said)
        assertEquals(0, told)
        assertEquals(StoryState.READY, moss()?.state)
        assertNotNull(moss()!!.info)
    }

    @Test fun aStoryInSlovak_isNamedSoInTheMessageAndTheList() = withStories {
        try {
            vm.setStoryLanguage("sk")
            install("good-moss-sk")
            assertEquals(listOf("Nainštalované: Machové schody"), said)
            expect("the card is in Slovak") { moss()?.title == "Machové schody" }
            vm.setStoryLanguage("")
            expect("and back") { moss()?.title == "The Moss Stair" }
        } finally {
            vm.setStoryLanguage("")
        }
    }

    @Test fun theLanternRoad_comesBackWithoutAFile() = withStories {
        fun road() = vm.stories.value.single { it.id == LANTERN_ROAD }
        // This app does not offer it any more; an older Questa on another device still can.
        runBlocking { shared.get().uninstallPack(LANTERN_ROAD) }
        expect("it is not on") { StoryStep.INSTALL in road().steps || StoryStep.AGAIN in road().steps }
        expect("no story is on the table") { vm.view.value.book == null }
        vm.installRoad(road().steps.first()) { said += it }
        ready()
        assertEquals(listOf("Installed: The Lantern Road"), said)
        expect("it is played again") { road().state == StoryState.PLAYING && vm.view.value.book != null }
    }
}
