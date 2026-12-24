package com.example.saga

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.QuestaApplication
import com.example.saga.data.LanternDatabase
import com.example.saga.ui.SagaViewModel
import com.example.ui.freshMainDispatcher
import com.example.ui.settings.OneFileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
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
}
