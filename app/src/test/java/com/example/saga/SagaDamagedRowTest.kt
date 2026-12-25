package com.example.saga

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.data.sync.SafetyCopies
import com.example.saga.ui.SagaDamagedRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The way to the raw text of a damaged or newer game. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaDamagedRowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theDamagedGame_canBeSaved() {
        var saved = 0
        compose.setContent { SagaDamagedRow(SafetyCopies.Copy(File("1-damaged.txt"), 1L, true)) { saved++ } }
        compose.onNodeWithTag("lantern_damaged_line").assertExists()
        compose.onNodeWithTag("lantern_damaged").performClick()
        assertEquals(1, saved)
    }
}
