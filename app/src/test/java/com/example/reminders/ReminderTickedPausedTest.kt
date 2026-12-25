package com.example.reminders

import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Reminders stay silent for a daily already ticked today and while tracking is paused.
 * Same cases as tests/reminder-ticked-paused.test.js in the web app. 2026-09-24 is a Thursday.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderTickedPausedTest : ReminderDbTestBase() {

    private var paused = false

    private fun at(d: Int, h: Int) = utcMs(2026, 9, d, h, 0)
    private fun daily(done: Boolean, doneDay: Int? = null, time: String = "12:00", type: String = "daily", id: String = "a") =
        habit(id, time).copy(type = type, done = done, doneDay = doneDay)

    private fun pass(nowMs: Long): Int = runBlocking {
        ReminderChecker({ dao.getTasksWithReminders() }, ReminderRepository(db), RecordingNotifier(), { true }, memory, { UTC }, { paused })
            .checkReminders(nowMs)
    }

    private fun put(vararg tasks: TaskEntity) = runBlocking { tasks.forEach { dao.insertTask(it) } }

    @Test
    fun `a daily ticked today is silent`() {
        val cases = listOf(
            Triple("ticked today", daily(true, 20260924), 0),
            Triple("ticked without a day", daily(true), 0),
            Triple("ticked with day 0", daily(true, 0), 0),
            Triple("a tick left from yesterday", daily(true, 20260923), 1),
            Triple("not ticked", daily(false, 20260923), 1),
            Triple("taken back today", daily(false, 20260924), 1),
            Triple("a habit, whatever its marks say", daily(true, 20260924, type = "habit"), 1),
        )
        for ((name, task, want) in cases) for (hour in listOf(12, 13)) {
            memory.last = null
            memory.notes = emptySet()
            put(task)
            assertEquals("$name at $hour:00", want, pass(at(24, hour)))
        }
    }

    @Test
    fun `paused - nothing rings, nothing comes late, the next day rings again`() {
        put(daily(false), daily(false, type = "habit", id = "b"))
        paused = true
        assertEquals(0, pass(at(24, 12)))
        val keys = runBlocking { dao.getTasksWithReminders().map { it.reminders!![0].lastFiredKey } }
        assertEquals("the synced fire key is not touched", listOf("", ""), keys)
        paused = false
        assertEquals(0, pass(at(24, 13)))
        assertEquals(2, pass(at(25, 12)))
    }

    @Test
    fun `paused - slots of earlier days don't come later`() {
        put(daily(false, time = "21:00"))
        memory.last = at(22, 20)
        paused = true
        assertEquals(0, pass(at(24, 7)))
        paused = false
        assertEquals(0, pass(at(24, 8)))
    }
}
