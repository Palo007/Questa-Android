package com.example.ui

import com.example.data.local.entities.TagEntity
import android.app.Application
import androidx.activity.ComponentDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.example.data.clock.PhysicalClock
import com.example.data.local.entities.ChecklistItem
import com.example.data.local.entities.ReminderSpec
import com.example.data.local.entities.TaskEntity
import com.example.reminders.ReminderEditorRules
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/** The task editor keeps what was typed: Back and Cancel ask, Save takes a subtask not added yet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TaskEditSheetChangesTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private var dismissed = 0
    private var saved: List<ChecklistItem>? = null

    private fun item(n: Int, id: String = "s$n") = ChecklistItem(id = id, text = "Step $n", done = false)

    private fun show(checklist: List<ChecklistItem> = emptyList(), reminder: ReminderSpec? = null) {
        val task = TaskEntity(id = "t1", type = "todo", title = "Todo", checklist = checklist, reminders = listOfNotNull(reminder), createdAt = PhysicalClock.nowMs(), updatedAt = PhysicalClock.nowMs())
        val open = mutableStateOf(true)
        rule.setContent {
            if (open.value) TaskEditSheet(
                task = task,
                onDismiss = { dismissed++; open.value = false },
                onSave = { _, _, _, _, _, items, _, _, _, _, _, _, _, _ -> saved = items },
            )
        }
        rule.waitForIdle()
    }

    /** Back as the phone sends it: to the sheet's own window. */
    private fun back() {
        rule.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test fun `back asks before it drops a changed title`() {
        show()
        rule.onNodeWithTag("task_title_input").performTextReplacement("Changed")
        rule.waitForIdle()
        back()
        rule.onNodeWithText("Discard changes?").assertExists()
        assertEquals(0, dismissed)
    }

    @Test fun `back closes an unchanged sheet`() {
        show()
        back()
        assertEquals(1, dismissed)
    }

    @Test fun `save takes the subtask still being typed`() {
        show(listOf(item(1)))
        rule.onNodeWithTag("checklist_subtask_input").performScrollTo().performTextInput("Step 2")
        rule.onNodeWithTag("save_task_button").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Step 1", "Step 2"), saved?.map { it.text })
    }

    @Test fun `saving a reminder set to a past time says so`() {
        // stored as a habit's weekly reminder: the save makes it a to-do's single date, in the past
        show(reminder = ReminderSpec(id = "r", enabled = true, kind = "weekly", time = "09:00", date = "2020-01-01"))
        rule.onNodeWithTag("save_task_button").performClick()
        rule.waitForIdle()
        assertEquals(ReminderEditorRules.PASSED_NOTICE, ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<ChecklistItem>(), saved)
    }

    @Test fun `saving an old to-do with its reminder unchanged says nothing`() {
        show(reminder = ReminderSpec(id = "r", enabled = true, kind = "once", time = "09:00", date = "2020-01-01"))
        rule.onNodeWithTag("task_title_input").performTextReplacement("Changed")
        rule.onNodeWithTag("save_task_button").performClick()
        rule.waitForIdle()
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test fun `cancel asks when only a subtask was typed`() {
        show()
        rule.onNodeWithTag("checklist_subtask_input").performScrollTo().performTextInput("Step 1")
        rule.onNodeWithTag("cancel_task_button").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Discard changes?").assertExists()
        assertEquals(0, dismissed)
    }

    @Test fun `subtasks with the same or no id open and stay unchanged`() {
        show(listOf(item(1, "a"), item(2, "a"), item(3, ""), item(4, "")))
        rule.onNodeWithText("Step 1").assertExists()
        rule.onNodeWithText("Step 2").assertExists()
        rule.onNodeWithTag("cancel_task_button").performClick()
        rule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test fun `an added subtask scrolls into view`() {
        show((1..12).map { item(it) })
        rule.onNodeWithTag("checklist_subtask_input").performScrollTo().performTextInput("Step 13")
        rule.onNodeWithTag("add_subtask_button").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Step 13").assertIsDisplayed()
    }

    @Test fun `a tag chip is announced as on or off`() {
        val tag = TagEntity(id = "t9", name = "work", color = "#FF0000", createdAt = 1L, updatedAt = 1L)
        rule.setContent { TaskEditSheet(task = null, availableTags = listOf(tag), onDismiss = {}, onSave = { _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> }) }
        rule.onNodeWithTag("task_tag_work").performScrollTo().assertIsOff().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("task_tag_work").assertIsOn()
    }
}
