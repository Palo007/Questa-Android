package com.example.reminders

import com.example.data.local.entities.ReminderSpec
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * Saving a to-do whose reminder time is already past says so, once.
 * Same cases as tests/reminder-passed-notice.test.js in the web app.
 */
class ReminderPassedNoticeTest {

    private val tz: TimeZone = TimeZone.getTimeZone("Europe/Prague")
    private fun at(s: String): Long = LocalDateTime.parse(s).atZone(ZoneId.of("Europe/Prague")).toInstant().toEpochMilli()

    private fun once(s: String?): ReminderSpec? = s?.let {
        val (date, time) = it.removePrefix("off ").split(" ")
        ReminderSpec(id = "r", enabled = !it.startsWith("off "), kind = "once", time = time, date = date)
    }

    private class Case(val name: String, val prev: String?, val saved: String, val done: Boolean, val now: String, val notice: Boolean)

    @Test
    fun `only a to-do reminder newly set to the past is announced`() {
        val cases = listOf(
            Case("new, this morning", null, "2026-12-24 09:00", false, "2026-12-24T20:15:00", true),
            Case("new, an earlier day", null, "2026-12-23 23:00", false, "2026-12-24T08:00:00", true),
            Case("new, this very minute", null, "2026-12-24 20:15", false, "2026-12-24T20:15:30", false),
            Case("new, one minute ago", null, "2026-12-24 20:14", false, "2026-12-24T20:15:00", true),
            Case("new, later today", null, "2026-12-24 21:00", false, "2026-12-24T20:15:00", false),
            Case("new, tomorrow morning", null, "2026-12-25 09:00", false, "2026-12-24T20:15:00", false),
            Case("new, next year", null, "2027-01-01 00:00", false, "2026-12-31T23:59:59", false),
            Case("old and unchanged", "2026-12-23 09:00", "2026-12-23 09:00", false, "2026-12-24T20:15:00", false),
            Case("time changed", "2026-12-24 08:00", "2026-12-24 09:00", false, "2026-12-24T20:15:00", true),
            Case("date changed", "2026-12-23 09:00", "2026-12-24 09:00", false, "2026-12-24T20:15:00", true),
            Case("switched on again", "off 2026-12-24 09:00", "2026-12-24 09:00", false, "2026-12-24T20:15:00", true),
            Case("a to-do that is done", null, "2026-12-24 09:00", true, "2026-12-24T20:15:00", false),
            Case("a date that is no date", null, "nope 09:00", false, "2026-12-24T20:15:00", false)
        )
        val wrong = cases.filter { c ->
            ReminderEditorRules.savedTooLate(once(c.prev), once(c.saved), c.done, at(c.now), tz) != c.notice
        }
        assertEquals(emptyList<String>(), wrong.map { it.name })
    }

    @Test
    fun `a daily, a habit and a switched off reminder say nothing`() {
        val now = at("2026-12-24T20:15:00")
        for (kind in listOf("daily", "weekly")) {
            val r = ReminderSpec(enabled = true, kind = kind, time = "09:00", date = "2026-12-23")
            assertEquals(kind, false, ReminderEditorRules.savedTooLate(null, r, false, now, tz))
        }
        assertEquals(false, ReminderEditorRules.savedTooLate(once("2026-12-24 09:00"), null, false, now, tz))
    }

    /** The notice "notifications are off": only when this save set or moved the reminder. */
    @Test
    fun `only a reminder set or moved by this save counts`() {
        val a = ReminderSpec(id = "r", enabled = true, kind = "weekly", time = "09:00", days = List(7) { true })
        fun check(want: Boolean, prev: ReminderSpec?, saved: ReminderSpec?) = assertEquals("$prev -> $saved", want, ReminderEditorRules.setOrMoved(prev, saved))
        check(true, null, a)
        check(true, a.copy(enabled = false), a)
        check(true, a, a.copy(time = "10:00"))
        check(true, a, a.copy(days = List(7) { it != 0 }))
        check(true, a, a.copy(kind = "once", date = "2026-12-30"))
        check(true, a.copy(kind = "once", date = "2026-12-30"), a.copy(kind = "once", date = "2026-12-31"))
        check(false, a, a.copy(lastFiredKey = "20261225-09:00"))
        check(false, a, a.copy(enabled = false))
        check(false, null, a.copy(enabled = false))
        check(false, a, null)
    }
}
