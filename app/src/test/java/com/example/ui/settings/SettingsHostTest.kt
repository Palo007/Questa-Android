package com.example.ui.settings

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.QuestaApplication
import com.example.data.attachments.AttachmentRepositoryImpl
import com.example.data.local.AppDatabase
import com.example.reminders.PrefsReminderMemory
import com.example.reminders.ReminderChecker
import com.example.reminders.ReminderRepository
import com.example.reminders.ReminderRuntime
import com.example.ui.freshMainDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** The storage app behind the Save dialog: one file. */
class OneFileProvider : ContentProvider() {
    lateinit var file: File
    val deleted = mutableListOf<String?>()
    var openedOnMain = false
    var size: Long? = null
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (Looper.myLooper() == Looper.getMainLooper()) openedOnMain = true
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "android:deleteDocument") deleted += method
        return Bundle()
    }
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? =
        size?.let { MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf(it)) } }
    override fun getType(uri: Uri): String? = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** Saving to a picked file: no empty file stays behind that looks like a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SaveFileTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val uri = Uri.parse("content://questa.test.files/document/1")
    private lateinit var provider: OneFileProvider
    private var saved = 0

    @Before fun setUp() {
        provider = Robolectric.buildContentProvider(OneFileProvider::class.java).create("questa.test.files").get()
        provider.file = File.createTempFile("picked", ".json")
    }

    @After fun tearDown() { provider.file.delete() }

    @Test fun aSave_writesTheText_offTheMainThread() {
        provider.file.writeText("an older and much longer file")
        runBlocking { saveFile(context, uri, "Saved", onSaved = { saved++ }) { "{}" } }
        assertEquals("{}", provider.file.readText())
        assertFalse(provider.openedOnMain)
        assertEquals(1, saved)
        assertTrue(provider.deleted.isEmpty())
    }

    @Test fun aFailedSave_deletesTheEmptyFile() {
        runBlocking { saveFile(context, uri, "Saved", onSaved = { saved++ }) { throw IOException("no space") } }
        assertEquals(1, provider.deleted.size)
        assertEquals(0, saved)
    }

    @Test fun aFailedSave_leavesAnOlderFileAlone() {
        provider.file.writeText("good old backup")
        runBlocking { saveFile(context, uri, "Saved") { throw IOException("no space") } }
        assertTrue(provider.deleted.isEmpty())
        assertEquals("good old backup", provider.file.readText())
    }

    /** Some file apps answer 0 or -1 for "unknown": then the size is measured after reading. */
    @Test fun aSizeOfZeroOrLess_isUnknown() {
        for ((told, want) in listOf(null to null, -1L to null, 0L to null, 5L to 5L)) {
            provider.size = told
            assertEquals("told $told", want, fileSize(context, uri))
        }
    }
}

/** The slots of the pause are noted before it ends, or a late alarm would ring right after it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResumeCheckTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as QuestaApplication
    private val real = ReminderRuntime.provider

    @Before fun setUp() = AppBootQuiesce.quiesce()
    @After fun tearDown() { ReminderRuntime.provider = real; AppBootQuiesce.quiesce() }

    @Test fun theCheckRuns_whileStillPaused_andOnlyThen() = runBlocking {
        val pausedAtCheck = mutableListOf<Boolean>()
        var fail = false
        val built = ReminderRuntime.build(app)
        val checker = ReminderChecker(
            loadTasks = { pausedAtCheck += app.repository.pauseState().paused; if (fail) throw IOException("db"); emptyList() },
            repository = ReminderRepository(AppDatabase.getDatabase(app)),
            notifier = { }, gate = { true }, memory = PrefsReminderMemory(app),
        )
        ReminderRuntime.provider = { ReminderRuntime(AppDatabase.getDatabase(app).taskDao(), built.scheduler, checker) }
        val backend = AppSettingsBackend(app)
        backend.setPaused(true)
        assertTrue(pausedAtCheck.isEmpty())
        backend.setPaused(false)
        assertEquals(listOf(true), pausedAtCheck)
        assertFalse(app.repository.pauseState().paused)
        backend.setPaused(true)
        fail = true
        backend.setPaused(false)
        assertFalse("a failed check does not keep the pause", app.repository.pauseState().paused)
    }
}

/** The avatar image is part of the character: a reset removes it (Opti S.char.faceImg). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResetAvatarTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as QuestaApplication

    @Before fun setUp() = AppBootQuiesce.quiesce()
    @After fun tearDown() = AppBootQuiesce.quiesce()

    @Test fun reset_removesTheAvatarImage() = runBlocking {
        val avatar = AvatarStore.forApp(app)
        avatar.set("image/png", 3L) { byteArrayOf(1, 2, 3).inputStream() }
        val file = avatar.image.value!!.file
        assertTrue(file.exists())
        AppSettingsBackend(app).resetEverything()
        assertEquals(null, avatar.image.value)
        assertFalse(file.exists())
    }

    /** As in the web app: what was erased must not stay on the device as a picture or a safety copy. */
    @Test fun reset_removesThePicturesAndTheSafetyCopies() = runBlocking {
        val picture = AttachmentRepositoryImpl.impl(app).fullFile("ab".repeat(32)).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        app.safetyCopies.save(ofDropbox = false, "{}")
        app.safetyCopies.saveDamaged("{")
        val game = File(app.filesDir, "safety/game/1-device.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        AppSettingsBackend(app).resetEverything()
        assertFalse(picture.exists())
        assertFalse(game.exists())
        assertTrue(app.safetyCopies.kept.value.isEmpty())
        assertEquals(null, app.safetyCopies.latest.value)
        assertEquals(null, app.safetyCopies.damaged.value)
        assertTrue(app.safetyCopies.all().isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsHostResumeTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** The permission was given in the Android settings, then the user came back. */
    @Test fun comingBack_readsThePermissionsAgain() {
        val backend = FakeSettingsBackend().apply { exact = false }
        val vm = SettingsViewModel(backend)
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { SettingsHost(vm, SettingsRoute.Root, onClose = {}) }
        }
        rule.waitForIdle()
        assertEquals(false, vm.state.value.exactAlarmsAllowed)
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        backend.exact = true
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(true, vm.state.value.exactAlarmsAllowed)
        vm.viewModelScope.cancel()
    }

    /** Notifications switched off in Android itself: there is no question for that, only its settings. */
    @Test fun requestPermission_whenSwitchedOffInAndroid_opensItsSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = FakeSettingsBackend().apply { permission = "denied" }
        val vm = SettingsViewModel(backend)
        rule.setContent { SettingsHost(vm, SettingsRoute.Root, onClose = {}) }
        rule.waitForIdle()
        rule.runOnIdle { vm.requestNotificationPermission() }
        rule.waitForIdle()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, opened.action)
        assertEquals(app.packageName, opened.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        vm.viewModelScope.cancel()
    }

    /** The battery hint: its button opens the phone's page about this app, and back from there the answer is read again. */
    @Test fun batteryHint_opensAppInfo_andIsReadAgainAfterComingBack() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = FakeSettingsBackend().apply { batterySaver = true }
        val vm = SettingsViewModel(backend)
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { SettingsHost(vm, SettingsRoute.Root, onClose = {}) }
        }
        rule.waitForIdle()
        assertEquals(true, vm.state.value.batterySaverOn)
        rule.runOnIdle { vm.openAppInfo() }
        rule.waitForIdle()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package:" + app.packageName, opened.dataString)
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        backend.batterySaver = false
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(false, vm.state.value.batterySaverOn)
        vm.viewModelScope.cancel()
    }

    /** A check runs, and minutes pass, while the Notifications window is open: its rows follow. */
    @Test fun openNotifications_followNewChecksAndThePassingTime() {
        val backend = FakeSettingsBackend().apply { remLastChecked = now - 5 * 60_000L; armed = 1 }
        val vm = SettingsViewModel(backend)
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { SettingsHost(vm, SettingsRoute.Root, onClose = {}) }
        }
        rule.runOnIdle { vm.openOption("notifications") }
        rule.onNodeWithText("Last checked: 5 minutes ago").assertExists()

        backend.now += 2 * 60_000L // nothing new, only time
        rule.mainClock.advanceTimeBy(11_000)
        rule.onNodeWithText("Last checked: 7 minutes ago").assertExists()

        backend.remLastChecked = backend.now // a check with one more reminder
        backend.armed = 2
        rule.mainClock.advanceTimeBy(11_000)
        rule.onNodeWithText("Last checked: 0 minutes ago").assertExists()
        rule.onNodeWithText("Reminders: 2 scheduled").assertExists()

        // Nothing is read while the app is in the background or the window is closed.
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        val seen = vm.state.value.nowMs
        backend.now += 60_000L
        rule.mainClock.advanceTimeBy(30_000)
        rule.waitForIdle()
        assertEquals(seen, vm.state.value.nowMs)
        rule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED; vm.openOption(null) }
        rule.waitForIdle()
        val closed = vm.state.value.nowMs
        backend.now += 60_000L
        rule.mainClock.advanceTimeBy(30_000)
        rule.waitForIdle()
        assertEquals(closed, vm.state.value.nowMs)
        vm.viewModelScope.cancel()
    }
}
