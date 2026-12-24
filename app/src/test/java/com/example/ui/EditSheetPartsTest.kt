package com.example.ui

import android.app.Application
import android.app.DatePickerDialog
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.reminders.ReminderEditorRules
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The editor's small controls: TalkBack hears what is chosen, and a broken reminder date can be replaced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EditSheetPartsTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    @Test fun `the chosen segment is announced as selected`() {
        rule.setContent { Segmented(listOf("easy" to "Easy", "hard" to "Hard"), "hard", {}, tagPrefix = "seg_") }
        rule.onNodeWithTag("seg_hard").assertIsSelected()
        rule.onNodeWithTag("seg_easy").assertIsNotSelected()
    }

    @Test fun `a day is announced as on or off`() {
        rule.setContent { DayChips(listOf(true, false, false, false, false, false, false), {}, "day_") }
        rule.onNodeWithTag("day_0").assertIsOn()
        rule.onNodeWithTag("day_1").assertIsOff()
    }

    @Test fun `a stored date that is no date still opens the date picker`() {
        val draft = ReminderEditorRules.Draft(enabled = true, time = "09:00", date = "nope", days = List(7) { true })
        rule.setContent { ReminderSection("todo", null, draft) {} }
        rule.onNodeWithTag("reminderDate").performClick()
        rule.waitForIdle()
        assertTrue(ShadowDialog.getLatestDialog() is DatePickerDialog)
    }
}
