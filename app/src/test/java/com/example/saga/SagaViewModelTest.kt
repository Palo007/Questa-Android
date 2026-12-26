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
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.SagaViewModel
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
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
            waitFor { vm.book.value != null }
            val game = runBlocking { shared.get() }
            vm.open()
            vm.openNext()
            waitFor { told > 0 }
            assertEquals("one action, not the look at the log", 1, told)
            assertEquals(1, opened)
            assertEquals(vm.book.value, game.book())
        } finally {
            closeGame()
        }
    }

    /** Waits for the view model's work to end before the database closes under it. */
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
            waitFor { vm.book.value != null }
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
            // Loading unites the days and links; the story is the file's.
            assertEquals(story(old), story(runBlocking { game.exportSave() }))
            waitFor { vm.lastCopy.value?.savedAt != 1_000L }
            assertEquals("the way back from the way back", present, vm.lastCopy.value!!.file.readText())
        } finally {
            closeGame()
            dir.deleteRecursively()
        }
    }
}
