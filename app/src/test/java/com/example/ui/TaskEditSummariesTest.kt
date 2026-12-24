package com.example.ui

import com.example.data.local.entities.QuickLogMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Option B edit sheet: the value text shown on the right of each property row. */
class TaskEditSummariesTest {

    private val all = List(7) { true }
    private fun days(vararg on: Int) = List(7) { it in on }

    @Test fun `repeat summary names the common patterns`() {
        assertEquals("Every day", repeatSummary(all))
        assertEquals("Never", repeatSummary(List(7) { false }))
        assertEquals("Weekdays", repeatSummary(days(1, 2, 3, 4, 5)))
        assertEquals("Weekends", repeatSummary(days(0, 6)))
    }

    @Test fun `repeat summary lists other days in week order`() {
        assertEquals("Mon, Wed, Fri", repeatSummary(days(1, 3, 5)))
        assertEquals("Sun, Tue", repeatSummary(days(0, 2)))
        assertEquals("Sat", repeatSummary(days(6)))
    }

    @Test fun `repeat summary of a short list reads as never`() {
        assertEquals("Never", repeatSummary(emptyList()))
    }

    @Test fun `repeat presets match their summary`() {
        assertEquals("Every day", repeatSummary(REPEAT_EVERY_DAY))
        assertEquals("Weekdays", repeatSummary(REPEAT_WEEKDAYS))
        assertEquals("Weekends", repeatSummary(REPEAT_WEEKENDS))
    }

    @Test fun `images summary counts`() {
        assertEquals("None", imagesSummary(0))
        assertEquals("1 image", imagesSummary(1))
        assertEquals("4 images", imagesSummary(4))
    }

    @Test fun `difficulty and shortcut summaries use the control labels`() {
        assertEquals("Medium", difficultySummary("medium"))
        assertEquals("Log", difficultySummary("log"))
        assertEquals("Off", shortcutSummary(null))
        assertEquals("+1 and −1", shortcutSummary(QuickLogMode.BOTH))
    }

    @Test fun `header title names the type and new vs edit`() {
        assertEquals("Edit habit", editSheetTitle("habit", isNew = false))
        assertEquals("Edit to-do", editSheetTitle("todo", isNew = false))
        assertEquals("Edit daily", editSheetTitle("daily", isNew = false))
        assertEquals("New daily", editSheetTitle("daily", isNew = true))
        assertEquals("New habit", editSheetTitle("habit", isNew = true))
        assertEquals("New to-do", editSheetTitle("todo", isNew = true))
    }

    @Test fun `title auto-focus only when the title is blank`() {
        assertEquals(true, shouldAutoFocusTitle(""))
        assertEquals(true, shouldAutoFocusTitle("   "))
        assertEquals(false, shouldAutoFocusTitle("Buy milk"))
    }

    @Test fun `checklist count is done over total`() {
        val items = listOf(
            com.example.data.local.entities.ChecklistItem(id = "a", text = "A", done = true),
            com.example.data.local.entities.ChecklistItem(id = "b", text = "B", done = false),
        )
        assertEquals("1 / 2", checklistCount(items))
        assertEquals("0 / 0", checklistCount(emptyList()))
    }

    @Test fun `reminder date label is short day and month`() {
        assertEquals("Fri, 23 Oct", reminderDateLabel("2026-10-23"))
        assertEquals(null, reminderDateLabel("bad"))
    }
}
