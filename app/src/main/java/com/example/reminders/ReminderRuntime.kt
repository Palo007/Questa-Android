package com.example.reminders

import android.app.AlarmManager
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.data.local.AppDatabase
import com.example.data.local.dao.TaskDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

/**
 * WP-8.11: what the receivers and the lifecycle observer need. [ReminderRuntime.provider] builds
 * the real one from [AppDatabase]; tests replace it.
 */
class ReminderRuntime(
    private val dao: TaskDao,
    val scheduler: ReminderScheduler,
    val checker: ReminderChecker,
    val clock: ReminderClock = SystemReminderClock
) {
    /** Re-derive every alarm from the stored tasks (boot, time/timezone change, after a fire). */
    suspend fun rearmAll(nowMs: Long = clock.nowMs()) {
        scheduler.rearm(ReminderEngine.items(dao.getTasksWithReminders()), nowMs)
    }

    /**
     * An alarm fired, or alarms may be lost (boot, clock change): run Opti's `checkReminders`, then arm
     * the next slot, also when the check failed (else no reminder would ever fire again).
     */
    suspend fun onAlarm(nowMs: Long = clock.nowMs()) {
        try {
            checker.checkReminders(nowMs, LATE_OK_MIN)
        } finally {
            rearmAll(nowMs)
        }
    }

    companion object {
        /** An alarm this late still reads as on time. */
        const val LATE_OK_MIN = 15

        @Volatile private var instance: ReminderRuntime? = null

        /** Overridable in tests. */
        @Volatile var provider: (Context) -> ReminderRuntime = { ctx -> instance ?: build(ctx).also { instance = it } }

        fun build(ctx: Context): ReminderRuntime {
            val app = ctx.applicationContext
            val dao = AppDatabase.getDatabase(app).taskDao()
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val checker = ReminderChecker(
                loadTasks = { dao.getTasksWithReminders() },
                repository = ReminderRepository(AppDatabase.getDatabase(app)),
                notifier = AndroidReminderNotifier(app),
                gate = PrefNotificationGate.forApp(app), // WP-8.14: Opti's notificationsEnabled pref
                memory = PrefsReminderMemory(app),
                paused = { AppDatabase.getDatabase(app).syncPrefsDao().get()?.paused == true },
            )
            return ReminderRuntime(dao, ReminderScheduler(app, am), checker)
        }
    }
}

/**
 * Room observer: every change to the tasks that carry reminders re-arms the alarms (replaces
 * Bubblewrap's reminders.json polling, O4). A task whose reminders were removed leaves the flow,
 * so [ReminderScheduler.rearm] no longer counts it and [cancelStale] removes its notification.
 *
 * Re-arming replaces the alarm. When that alarm is due but not delivered yet, [check] runs first, or
 * its slot would move to the next day.
 */
class ReminderObserver(
    private val dao: TaskDao,
    private val scheduler: ReminderScheduler,
    private val clock: ReminderClock = SystemReminderClock,
    private val check: suspend (Long) -> Unit = {},
    private val cancelStale: (Set<String>) -> Unit = {},
) {
    /**
     * WP-8.22-D item 3: runs in the handler-less `applicationScope`, so an exception here (a DB
     * that cannot open) used to crash the app on every launch. It now logs, tries again with growing
     * pauses and gives up after [MAX_RETRIES]; cancellation still propagates.
     */
    fun start(scope: CoroutineScope): Job = scope.launch {
        try {
            dao.observeTasksWithReminders()
                .map { ReminderEngine.items(it) }
                .retryWhen { e, attempt ->
                    if (e !is Exception || e is CancellationException || attempt >= MAX_RETRIES) return@retryWhen false
                    logReminderFailure("reminder observer failed, trying again", e)
                    delay((FIRST_RETRY_MS shl attempt.toInt()).coerceAtMost(MAX_RETRY_MS))
                    true
                }
                .distinctUntilChanged()
                .collect { items ->
                    val nowMs = clock.nowMs()
                    step("check before re-arming") { if (scheduler.isOverdue(nowMs)) check(nowMs) }
                    step("re-arming") { scheduler.rearm(items, nowMs) }
                    step("removing old notifications") { cancelStale(items.mapTo(HashSet()) { it.taskId }) }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logReminderFailure("reminder observer stopped", e)
        }
    }

    private inline fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logReminderFailure("$name failed", e)
        }
    }

    private companion object {
        const val MAX_RETRIES = 20L
        const val FIRST_RETRY_MS = 1_000L
        const val MAX_RETRY_MS = 300_000L
    }
}

/**
 * (r9, m-R8-3) `ProcessLifecycleOwner.ON_START` -> [ReminderChecker.checkReminders], Opti's
 * visibilitychange-visible -> `checkReminders()` (app.js:8597-8601).
 */
class ReminderForegroundObserver(
    private val checker: ReminderChecker,
    private val scope: CoroutineScope,
    private val clock: ReminderClock = SystemReminderClock
) : DefaultLifecycleObserver {
    @Volatile var lastJob: Job? = null
        private set

    override fun onStart(owner: LifecycleOwner) {
        // WP-8.22-D item 3: same scope as ReminderObserver; a failed check logs, never crashes.
        lastJob = scope.launch {
            try {
                checker.checkReminders(clock.nowMs())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logReminderFailure("missed-reminder check failed", e)
            }
        }
    }
}

internal fun logReminderFailure(msg: String, e: Exception) {
    try {
        android.util.Log.e("Questa.reminders", msg, e)
    } catch (_: Throwable) {
        // android.util.Log is a stub in plain JVM tests.
    }
}
