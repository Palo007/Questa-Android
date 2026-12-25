package com.example.reminders

import com.example.data.local.entities.ReminderSpec
import com.example.data.local.entities.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * The date a new to-do reminder starts with: today, or tomorrow once 09:00 has come.
 * Same cases as tests/reminder-default-date.test.js in the web app.
 */
class ReminderDefaultDateTest {

    private val tz: TimeZone = TimeZone.getTimeZone("Europe/Prague")
    private fun at(s: String): Long = LocalDateTime.parse(s).atZone(ZoneId.of("Europe/Prague")).toInstant().toEpochMilli()

    @Test
    fun `the suggested date is the next 9 o'clock`() {
        val cases = listOf(
            "2026-12-24T00:00:00" to "2026-12-24",
            "2026-12-24T08:59:59" to "2026-12-24",
            "2026-12-24T09:00:00" to "2026-12-25",
            "2026-12-24T20:15:00" to "2026-12-25",
            "2026-12-31T23:59:59" to "2027-01-01",
            "2028-02-28T12:00:00" to "2028-02-29",
            "2026-10-24T20:00:00" to "2026-10-25"
        )
        for ((now, date) in cases) {
            val d = ReminderEditorRules.draftFrom(null, at(now), tz)
            assertEquals(now, "09:00 $date", "${d.time} ${d.date}")
        }
    }

    @Test
    fun `saved in the evening, it rings tomorrow at 9`() {
        val now = at("2026-12-24T20:15:00")
        val draft = ReminderEditorRules.draftFrom(null, now, tz).copy(enabled = true)
        val r = ReminderEditorRules.save(null, draft, "todo", null, now, tz) { "id" }.single()
        assertEquals("2026-12-25", r.date)
        val t = TaskEntity(id = "t", type = "todo", title = "x", reminders = listOf(r), createdAt = now, updatedAt = now)
        assertEquals(false, ReminderEngine.isMissed(t, r, at("2026-12-24T20:16:00"), tz))
        assertEquals(true, ReminderEngine.isDue(t, r, at("2026-12-25T09:00:00"), tz))
    }

    @Test
    fun `a set reminder opens as it was saved`() {
        val r = ReminderSpec(enabled = true, kind = "once", time = "08:00", date = "2026-12-24")
        val d = ReminderEditorRules.draftFrom(listOf(r), at("2026-12-24T20:15:00"), tz)
        assertEquals("08:00 2026-12-24", "${d.time} ${d.date}")
    }
}
