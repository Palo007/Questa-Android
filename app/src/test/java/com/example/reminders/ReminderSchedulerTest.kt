package com.example.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PX-73: AlarmManager tiers per SDK (minSdk 26), one alarm for the earliest slot. */
class ReminderSchedulerTest {

    private val items = listOf(
        ReminderItem("a#0", "a", "habit", "A", "", "13:00", null, null),
        ReminderItem("b#0", "b", "todo", "B", "", "14:00", "2026-09-24", null)
    )

    private fun run(sdk: Int, exact: Boolean): FakeAlarmApi {
        val api = FakeAlarmApi(exactAllowed = exact)
        ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = sdk, clock = { FIXED_NOW_MS }, tz = { UTC }).rearm(items)
        return api
    }

    private fun onlyMethod(api: FakeAlarmApi, method: String) {
        assertEquals(listOf(method to ReminderScheduler.ALARM_KEY), api.calls)
    }

    @Test fun `sdk 30 uses setExactAndAllowWhileIdle`() = onlyMethod(run(30, exact = false), "setExactAndAllowWhileIdle")
    @Test fun `sdk 31 without exact permission uses setAndAllowWhileIdle`() = onlyMethod(run(31, exact = false), "setAndAllowWhileIdle")
    @Test fun `sdk 31 with exact permission uses setExactAndAllowWhileIdle`() = onlyMethod(run(31, exact = true), "setExactAndAllowWhileIdle")
    @Test fun `sdk 34 with exact permission uses setExactAndAllowWhileIdle`() = onlyMethod(run(34, exact = true), "setExactAndAllowWhileIdle")
    @Test fun `sdk 34 without exact permission uses setAndAllowWhileIdle`() = onlyMethod(run(34, exact = false), "setAndAllowWhileIdle")

    @Test
    fun `security exception falls back to set`() {
        val api = FakeAlarmApi(exactAllowed = true, throwOnExact = true)
        ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC }).rearm(items)
        onlyMethod(api, "set")
    }

    @Test
    fun `one alarm at the earliest next slot, also for more items than Android allows alarms`() {
        assertEquals(mapOf(ReminderScheduler.ALARM_KEY to utcMs(2026, 9, 24, 13, 0)), run(34, exact = true).armed)
        val api = FakeAlarmApi()
        val s = ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC })
        s.rearm(List(600) { items[0].copy(key = "t$it#0", time = if (it == 599) "12:30" else "13:00") })
        assertEquals(mapOf(ReminderScheduler.ALARM_KEY to utcMs(2026, 9, 24, 12, 30)), api.armed)
        assertEquals(600, s.armedCount())
    }

    @Test
    fun `the alarm is overdue from its time until the next re-arm`() {
        val s = ReminderScheduler(FakeAlarmApi(), MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC })
        assertFalse(s.isOverdue(FIXED_NOW_MS))
        s.rearm(items)
        val at = utcMs(2026, 9, 24, 13, 0)
        assertFalse(s.isOverdue(at - 1))
        assertTrue(s.isOverdue(at))
        s.rearm(items, nowMs = at)
        assertFalse(s.isOverdue(at))
    }

    @Test
    fun `without a next slot the alarm is cancelled and nothing is counted`() {
        val api = FakeAlarmApi()
        val store = MemoryArmedKeyStore()
        val s = ReminderScheduler(api, store, sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC })
        s.rearm(items)
        assertEquals(2, s.armedCount())
        api.calls.clear()
        val pastOnce = items[1].copy(time = "11:00")
        s.rearm(listOf(pastOnce))
        assertEquals(listOf("cancel" to ReminderScheduler.ALARM_KEY), api.calls)
        assertEquals(0, s.armedCount())
        assertTrue(api.armed.isEmpty())
    }

    /** WP-8.22-B: "Last checked" (Bubblewrap SettingsActivity.kt:146) = the last full re-derive. */
    @Test
    fun `rearm records the check time, also when nothing is armed`() {
        val store = MemoryArmedKeyStore()
        val s = ReminderScheduler(FakeAlarmApi(), store, sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC })
        assertEquals(0L, s.lastCheckedAt())
        s.rearm(items)
        assertEquals(FIXED_NOW_MS, s.lastCheckedAt())
        s.rearm(emptyList(), nowMs = FIXED_NOW_MS + 60_000L)
        assertEquals(FIXED_NOW_MS + 60_000L, store.checkedAt)
        assertEquals(0, s.armedCount())
    }

    @Test
    fun `timezone change re-arms at the new local time`() {
        val api = FakeAlarmApi()
        var zone = UTC
        val s = ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { zone })
        s.rearm(items.take(1))
        zone = java.util.TimeZone.getTimeZone("Europe/Bratislava") // UTC+2 in September: 14:00 local now
        s.rearm(items.take(1))
        assertEquals("13:00 Bratislava tomorrow = 11:00Z", utcMs(2026, 9, 25, 11, 0), api.armed[ReminderScheduler.ALARM_KEY])
    }
}
