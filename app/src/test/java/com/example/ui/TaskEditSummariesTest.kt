package com.example.ui

import com.example.data.local.entities.QuickLogMode
import com.example.data.local.entities.TagEntity
import com.example.reminders.ReminderEditorRules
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

    @Test fun `buttons summary shows which sides are on`() {
        assertEquals("+ and −", buttonsSummary(null, null, 0, 0))
        assertEquals("+ only", buttonsSummary(true, false, 0, 0))
        assertEquals("− only", buttonsSummary(false, null, 0, 0))
        assertEquals("None", buttonsSummary(false, false, 0, 0))
    }

    @Test fun `buttons summary adds the counters when any is set`() {
        assertEquals("+ and − · +12 / −3", buttonsSummary(null, null, 12, 3))
        assertEquals("+ only · +0 / −1", buttonsSummary(true, false, 0, 1))
    }

    @Test fun `reminder summary is Off when disabled`() {
        val d = ReminderEditorRules.Draft(enabled = false, time = "10:00", date = "2026-10-23", days = all)
        assertEquals("Off", reminderSummary("todo", d))
        assertEquals("Off", reminderSummary("habit", d))
    }

    @Test fun `reminder summary for a todo shows date and time`() {
        val d = ReminderEditorRules.Draft(enabled = true, time = "09:00", date = "2026-10-23", days = all)
        assertEquals("Fri, 23 Oct, 09:00", reminderSummary("todo", d))
    }

    @Test fun `reminder summary for a todo with a bad date falls back to the time`() {
        val d = ReminderEditorRules.Draft(enabled = true, time = "07:30", date = "nope", days = all)
        assertEquals("07:30", reminderSummary("todo", d))
    }

    @Test fun `reminder summary for a daily is the time and a blank time reads 09_00`() {
        assertEquals("18:15", reminderSummary("daily", ReminderEditorRules.Draft(true, "18:15", "2026-10-23", days(1))))
        assertEquals("09:00", reminderSummary("daily", ReminderEditorRules.Draft(true, "", "2026-10-23", all)))
    }

    @Test fun `reminder summary for a habit adds its days when not every day`() {
        assertEquals("08:00", reminderSummary("habit", ReminderEditorRules.Draft(true, "08:00", "2026-10-23", all)))
        assertEquals("08:00 · Weekdays", reminderSummary("habit", ReminderEditorRules.Draft(true, "08:00", "2026-10-23", days(1, 2, 3, 4, 5))))
    }

    @Test fun `images summary counts`() {
        assertEquals("None", imagesSummary(0))
        assertEquals("1 image", imagesSummary(1))
        assertEquals("4 images", imagesSummary(4))
    }

    private val now = 1_700_000_000_000L
    private val work = TagEntity("g1", "Work", "#4488ff", createdAt = now, updatedAt = now)
    private val home = TagEntity("g2", "Home", "#06D6A0", createdAt = now, updatedAt = now)

    @Test fun `tags summary joins names of selected tags by id or legacy name`() {
        assertEquals("None", tagsSummary(emptyList(), listOf(work, home)))
        assertEquals("Home, Work", tagsSummary(listOf("g2", "Work"), listOf(work, home)))
    }

    @Test fun `tags summary drops tokens with no tag and duplicates`() {
        assertEquals("Work", tagsSummary(listOf("g1", "Work", "orphan"), listOf(work, home)))
        assertEquals("None", tagsSummary(listOf("orphan"), listOf(work)))
    }

    @Test fun `difficulty reset and shortcut summaries use the control labels`() {
        assertEquals("Medium", difficultySummary("medium"))
        assertEquals("Log", difficultySummary("log"))
        assertEquals("Weekly", resetSummary("weekly"))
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
