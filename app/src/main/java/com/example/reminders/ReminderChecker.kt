package com.example.reminders

import com.example.data.local.entities.ReminderSpec
import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.TimeZone

/**
 * WP-8.11: Opti `checkReminders` (app.js:2165-2205), run by the alarm receiver, after boot and clock
 * changes, and by the foreground catch-up (app.js:8597-8601 visibilitychange-visible).
 *
 * For every task and every reminder: `due` -> post the normal payload; else `missed` -> post the
 * "Missed at HH:MM - " payload; then set `lastFiredKey = fireKey(r, now)` (no updatedAt bump). When
 * today has nothing to show, the newest slot of an earlier day since the last check is shown once.
 * The gate (notifications allowed) closed -> nothing fires and nothing is marked. Tracking paused ->
 * nothing fires, and the slots of that time don't come later; the synced fire key stays as it was.
 *
 * "Already shown" = the fire key, or this phone's own note in [memory] (a sync can bring the task back
 * with an older fire key). One process-wide mutex keeps two checks from both posting the same slot.
 */
class ReminderChecker(
    private val loadTasks: suspend () -> List<TaskEntity>,
    private val repository: ReminderRepository,
    private val notifier: ReminderNotifier,
    private val gate: NotificationGate,
    private val memory: ReminderMemory,
    private val tz: () -> TimeZone = { TimeZone.getDefault() },
    private val paused: suspend () -> Boolean = { false },
) {
    /**
     * Returns how many notifications were posted. A slot at most [lateOkMin] minutes old gets the
     * normal text: an inexact alarm is often a few minutes late.
     */
    suspend fun checkReminders(nowMs: Long, lateOkMin: Int = 0): Int = LOCK.withLock {
        val zone = tz()
        val nowWall = ReminderEngine.wallMs(nowMs, zone)
        val notes = memory.fired().toMutableSet()
        var fired = 0
        var complete = true
        if (gate.canNotify()) {
            val pass = Pass(nowMs, nowWall, zone, lateOkMin, memory.lastCheck(), notes, paused())
            for (t in loadTasks()) {
                t.reminders.orEmpty().forEachIndexed { idx, r ->
                    try {
                        if (pass.check(t, idx, r)) fired++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // One bad task must not silence the others; the next check looks again.
                        complete = false
                        logReminderFailure("reminder check failed for one task", e)
                    }
                }
            }
        }
        // Also with the gate closed, as the web app: slots from that time are not shown later.
        if (complete) memory.checked(nowWall, notes.filterTo(HashSet()) { isRecent(it, nowWall) })
        fired
    }

    private inner class Pass(
        val nowMs: Long,
        val nowWall: Long,
        val zone: TimeZone,
        val lateOkMin: Int,
        val lastCheck: Long?,
        val notes: MutableSet<String>,
        val paused: Boolean,
    ) {
        /** True when a notification was posted. */
        suspend fun check(t: TaskEntity, idx: Int, r: ReminderSpec): Boolean {
            val ref = t.id + "#" + (r.id?.takeIf { it.isNotEmpty() } ?: idx.toString()) + "|"
            val today = ReminderEngine.fireKey(r, nowMs, zone)
            if (ref + today in notes) return false
            val due = ReminderEngine.isDue(t, r, nowMs, zone)
            if (due || ReminderEngine.isMissed(t, r, nowMs, zone)) {
                // Tracking is paused: stay silent, and don't show this slot later either.
                if (paused) {
                    memory.addFired(ref + today)
                    notes += ref + today
                    return false
                }
                val time = ReminderEngine.parseTime(r.time.orEmpty())
                val late = time == null || nowWall / MINUTE_MS % MINUTES_PER_DAY - (time.first * 60 + time.second) > lateOkMin
                post(ReminderEngine.payload(t, r, missed = !due && late), t, r, ref + today)
                repository.markFired(t.id, idx, today)
                return true
            }
            if (paused) return false
            val slot = ReminderEngine.missedEarlierSlot(t, r, lastCheck, nowMs, zone) ?: return false
            val note = ref + ReminderEngine.slotKey(r, ReminderEngine.localAt(slot))
            if (note in notes) return false
            val late = nowWall / MINUTE_MS - slot / MINUTE_MS > lateOkMin
            // lastFiredKey stays: it is synced and must never go back to an earlier day.
            post(if (late) ReminderEngine.earlierPayload(t, r, slot, nowWall) else ReminderEngine.payload(t, r, missed = false), t, r, note)
            return true
        }

        /** One tag per slot time (as the web app), so two reminders of a task don't replace each other. */
        private fun post(p: ReminderPayload, t: TaskEntity, r: ReminderSpec, note: String) {
            notifier.post(p.copy(tag = "questa-${t.id}-${r.time.orEmpty().replace(":", "")}"))
            memory.addFired(note)
            notes += note
        }
    }

    /** Older slots are never looked at again (7 days back, one day ahead for a clock set back). */
    private fun isRecent(note: String, nowWall: Long): Boolean {
        val day = note.substringAfterLast('|').take(8)
        return day >= ReminderEngine.localAt(nowWall - 8 * DAY_MS).dateCompact &&
            day <= ReminderEngine.localAt(nowWall + DAY_MS).dateCompact
    }

    private companion object {
        val LOCK = Mutex()
        const val MINUTE_MS = 60_000L
        const val MINUTES_PER_DAY = 1440L
        const val DAY_MS = 86_400_000L
    }
}
