package com.example.reminders

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.dao.TaskDao
import com.example.data.local.entities.ReminderSpec
import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.TimeZone

/** Shared in-memory Room setup for the reminder tests that touch the task table. */
abstract class ReminderDbTestBase {
    protected lateinit var db: AppDatabase
    protected lateinit var dao: TaskDao

    @Before
    fun openDb() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.taskDao()
    }

    @After
    fun closeDb() = db.close()

    internal val memory = FakeReminderMemory()

    protected fun checker(notifier: ReminderNotifier, gate: Boolean = true, tz: () -> TimeZone = { UTC }) = ReminderChecker(
        loadTasks = { dao.getTasksWithReminders() },
        repository = ReminderRepository(db),
        notifier = notifier,
        gate = { gate },
        memory = memory,
        tz = tz
    )

    protected fun habit(id: String, time: String, lastFiredKey: String = "", updatedAt: Long = 1000L) = TaskEntity(
        id = id, type = "habit", title = "H-$id", updatedAt = updatedAt, createdAt = 1L,
        reminders = listOf(ReminderSpec(id = "r-$id", enabled = true, kind = "weekly", time = time, lastFiredKey = lastFiredKey, days = List(7) { true }))
    )
}

/** D10 / app.js:2198: markFired rewrites reminders[idx].lastFiredKey and nothing else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarkFiredNoBumpTest : ReminderDbTestBase() {

    @Test
    fun `markFired changes only lastFiredKey and keeps updatedAt`() = runBlocking {
        val t = habit("a", "09:00", updatedAt = 4242L).let {
            it.copy(reminders = it.reminders!! + ReminderSpec(id = "second", enabled = true, time = "10:00"))
        }
        dao.insertTask(t)
        assertTrue(ReminderRepository(db).markFired("a", 1, "20260924-10:00"))
        val after = dao.getTaskByIdSync("a")!!
        assertEquals(4242L, after.updatedAt)
        assertEquals("", after.reminders!![0].lastFiredKey)
        assertEquals("20260924-10:00", after.reminders!![1].lastFiredKey)
        assertEquals(t.copy(reminders = null), after.copy(reminders = null, extraJson = t.extraJson))
    }

    @Test
    fun `markFired on a missing task or index is a no-op`() = runBlocking {
        dao.insertTask(habit("a", "09:00"))
        val repo = ReminderRepository(db)
        assertFalse(repo.markFired("nope", 0, "k"))
        assertFalse(repo.markFired("a", 5, "k"))
        assertEquals("", dao.getTaskByIdSync("a")!!.reminders!![0].lastFiredKey)
    }

    /**
     * opus review (FIX): markFired used to write the whole row it had read. A UI tap (or a sync
     * pull) that lands between that read and the write was lost. Here the tap is injected right
     * after markFired's read; it must survive, and the reminder key must still be written.
     */
    @Test
    fun `a counter update between markFired read and write survives`() = runBlocking {
        dao.insertTask(habit("a", "09:00", updatedAt = 1000L).copy(cUp = 5))
        var injected = false
        val racing = object : TaskDao by dao {
            override suspend fun getTaskByIdSync(id: String): TaskEntity? {
                val read = dao.getTaskByIdSync(id)
                if (!injected && read != null) {
                    injected = true
                    dao.updateTask(read.copy(cUp = 6, updatedAt = 2000L)) // the user taps +
                }
                return read
            }
        }
        assertTrue(ReminderRepository(db, racing).markFired("a", 0, "20260924-09:00"))
        assertTrue(injected)
        val after = dao.getTaskByIdSync("a")!!
        assertEquals(6, after.cUp)
        assertEquals(2000L, after.updatedAt)
        assertEquals("20260924-09:00", after.reminders!![0].lastFiredKey)
    }
}

/** Opti checkReminders (app.js:2165-2205) over Room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderCheckerTest : ReminderDbTestBase() {

    @Test
    fun `due fires normal, past fires missed, both marked, second run fires nothing`() = runBlocking {
        dao.insertTask(habit("due", "12:00"))
        dao.insertTask(habit("past", "08:00"))
        dao.insertTask(habit("future", "18:00"))
        val n = RecordingNotifier()
        val c = checker(n)
        assertEquals(2, c.checkReminders(FIXED_NOW_MS))
        assertEquals(setOf("Time to score your habit!", "Missed at 08:00 - Time to score your habit!"), n.posted.map { it.body }.toSet())
        assertEquals("20260924-12:00", dao.getTaskByIdSync("due")!!.reminders!![0].lastFiredKey)
        assertEquals("20260924-08:00", dao.getTaskByIdSync("past")!!.reminders!![0].lastFiredKey)
        assertEquals(1000L, dao.getTaskByIdSync("past")!!.updatedAt)
        assertEquals(0, c.checkReminders(FIXED_NOW_MS + 30_000))
        assertEquals(2, n.posted.size)
    }

    @Test
    fun `closed gate fires and marks nothing`() = runBlocking {
        dao.insertTask(habit("past", "08:00"))
        val n = RecordingNotifier()
        assertEquals(0, checker(n, gate = false).checkReminders(FIXED_NOW_MS))
        assertTrue(n.posted.isEmpty())
        assertEquals("", dao.getTaskByIdSync("past")!!.reminders!![0].lastFiredKey)
    }

    @Test
    fun `a slot another device already fired (synced key) does not fire again`() = runBlocking {
        dao.insertTask(habit("synced", "12:00", lastFiredKey = "20260924-12:00"))
        val n = RecordingNotifier()
        assertEquals(0, checker(n).checkReminders(FIXED_NOW_MS))
    }
}

/** (r9, m-R8-3) ON_START -> checkReminders fires what AlarmManager missed while backgrounded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundCatchUpTest : ReminderDbTestBase() {

    @Test
    fun `ON_START runs the check and fires the missed slot once`() = runBlocking {
        dao.insertTask(habit("missed", "07:30"))
        val n = RecordingNotifier()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val observer = ReminderForegroundObserver(checker(n), scope, clock = { FIXED_NOW_MS })
        val owner = object : LifecycleOwner {
            val reg = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = reg
        }
        owner.lifecycle.addObserver(observer)
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        assertEquals(null, observer.lastJob)
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_START)
        observer.lastJob!!.join()
        assertEquals(listOf("Missed at 07:30 - Time to score your habit!"), n.posted.map { it.body })
        // Background, then foreground again: already marked, nothing new.
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_START)
        observer.lastJob!!.join()
        assertEquals(1, n.posted.size)
        scope.cancel()
    }
}

/** PX-74: boot / time / timezone / package-replaced re-arm; armedCount is equal after boot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootRearmTest : ReminderDbTestBase() {

    @Test
    fun `after boot armedCount is unchanged and only system actions re-arm`() = runBlocking {
        dao.insertTask(habit("a", "13:00"))
        dao.insertTask(habit("b", "06:00"))
        dao.insertTask(TaskEntity(id = "off", type = "habit", title = "x", reminders = listOf(ReminderSpec(enabled = false, time = "10:00")), createdAt = com.example.data.clock.PhysicalClock.nowMs(), updatedAt = com.example.data.clock.PhysicalClock.nowMs()))
        val store = MemoryArmedKeyStore()
        fun runtime(api: FakeAlarmApi) = ReminderRuntime(
            dao, ReminderScheduler(api, store, sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC }),
            checker(RecordingNotifier()), clock = { FIXED_NOW_MS }
        )
        val before = FakeAlarmApi()
        runtime(before).rearmAll()
        assertEquals(2, runtime(before).scheduler.armedCount())

        val afterBoot = FakeAlarmApi() // a reboot drops every alarm
        assertFalse(ReminderBootReceiver.handle("com.example.OTHER", runtime(afterBoot)))
        assertTrue(afterBoot.armed.isEmpty())
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            assertTrue(action, ReminderBootReceiver.handle(action, runtime(afterBoot)))
        }
        assertEquals(before.armed, afterBoot.armed)
        assertEquals(2, runtime(afterBoot).scheduler.armedCount())
        assertEquals("android.intent.action.TIME_SET", Intent.ACTION_TIME_CHANGED)
    }

    @Test
    fun `alarm fire posts, marks and arms the next day`() = runBlocking {
        dao.insertTask(habit("a", "12:00"))
        val api = FakeAlarmApi()
        val n = RecordingNotifier()
        val rt = ReminderRuntime(
            dao, ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC }),
            checker(n), clock = { FIXED_NOW_MS }
        )
        ReminderReceiver.handle(rt, FIXED_NOW_MS + 500)
        assertEquals(1, n.posted.size)
        assertEquals(utcMs(2026, 9, 25, 12, 0), api.armed[ReminderScheduler.ALARM_KEY])
    }

    @Test
    fun `boot and clock changes show what was passed or jumped over, once`() = runBlocking {
        dao.insertTask(habit("a", "09:00"))
        val n = RecordingNotifier()
        val rt = ReminderRuntime(
            dao, ReminderScheduler(FakeAlarmApi(), MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC }),
            checker(n), clock = { FIXED_NOW_MS }
        )
        for (action in ReminderBootReceiver.ACTIONS) ReminderBootReceiver.handle(action, rt)
        assertEquals(listOf("Missed at 09:00 - Time to score your habit!"), n.posted.map { it.body })
        assertTrue(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED in ReminderBootReceiver.ACTIONS)
    }

    @Test
    fun `the next slot is armed also when the check fails`() = runBlocking {
        dao.insertTask(habit("a", "13:00"))
        val api = FakeAlarmApi()
        val broken = ReminderChecker(
            loadTasks = { throw IOException("disk") }, repository = ReminderRepository(db),
            notifier = RecordingNotifier(), gate = { true }, memory = memory, tz = { UTC }
        )
        val rt = ReminderRuntime(
            dao, ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC }),
            broken, clock = { FIXED_NOW_MS }
        )
        var failed = false
        try { ReminderReceiver.handle(rt) } catch (e: IOException) { failed = true }
        assertTrue(failed)
        assertEquals(utcMs(2026, 9, 24, 13, 0), api.armed[ReminderScheduler.ALARM_KEY])
        assertEquals("not a complete check", null, memory.last)
    }

    /** The app starts (or a task changes) when the alarm is due but Android has not delivered it. */
    @Test
    fun `a due alarm that was not delivered rings before the observer re-arms`() = runBlocking {
        dao.insertTask(habit("a", "12:00"))
        val api = FakeAlarmApi()
        val scheduler = ReminderScheduler(api, MemoryArmedKeyStore(), sdkInt = 34, clock = { FIXED_NOW_MS }, tz = { UTC })
        scheduler.rearm(ReminderEngine.items(dao.getTasksWithReminders()), FIXED_NOW_MS - 60_000)
        val n = RecordingNotifier()
        val c = checker(n)
        val live = mutableListOf<Set<String>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ReminderObserver(
            dao, scheduler, clock = { FIXED_NOW_MS + 5 * 60_000 },
            check = { c.checkReminders(it, ReminderRuntime.LATE_OK_MIN) }, cancelStale = { synchronized(live) { live += it } }
        ).start(scope)
        withTimeout(10_000) { while (synchronized(live) { live.isEmpty() }) delay(10) }
        assertEquals("5 minutes late reads as on time", listOf("Time to score your habit!"), n.posted.map { it.body })
        assertEquals(utcMs(2026, 9, 25, 12, 0), api.armed[ReminderScheduler.ALARM_KEY])
        // Saving a reminder whose time has passed today does not ring at once: no alarm is overdue.
        dao.insertTask(habit("b", "10:00"))
        withTimeout(10_000) { while (synchronized(live) { live.last() } != setOf("a", "b")) delay(10) }
        assertEquals(1, n.posted.size)
        scope.cancel()
    }
}

/**
 * Slots of an earlier day and the notes of this phone. The rule and most cases are those of the web app
 * (tests/missed-reminders.test.js).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MissedEarlierDayTest : ReminderDbTestBase() {
    private val n = RecordingNotifier()
    private fun bodies() = n.posted.map { it.body }

    @Test
    fun `yesterday's slot is shown once with its day, today's fire key stays free`() = runBlocking {
        dao.insertTask(habit("a", "21:00"))
        memory.last = utcMs(2026, 9, 23, 20, 0)
        assertEquals(1, checker(n).checkReminders(FIXED_NOW_MS))
        assertEquals(listOf("Missed yesterday at 21:00 - Time to score your habit!"), bodies())
        assertEquals("", dao.getTaskByIdSync("a")!!.reminders!![0].lastFiredKey)
        assertEquals(0, checker(n).checkReminders(FIXED_NOW_MS + 60_000))
        assertEquals("tonight's slot rings as usual", 1, checker(n).checkReminders(utcMs(2026, 9, 24, 21, 0)))
        assertEquals("Time to score your habit!", bodies().last())
    }

    @Test
    fun `days switched off give one notification per reminder`() = runBlocking {
        dao.insertTask(habit("late", "21:00"))
        dao.insertTask(habit("early", "08:00"))
        memory.last = utcMs(2026, 9, 10, 12, 0)
        assertEquals(2, checker(n).checkReminders(FIXED_NOW_MS))
        assertEquals(setOf("Missed yesterday at 21:00 - Time to score your habit!", "Missed at 08:00 - Time to score your habit!"), bodies().toSet())
        assertEquals(0, checker(n).checkReminders(FIXED_NOW_MS + 60_000))
    }

    @Test
    fun `an older slot names its day`() = runBlocking {
        val base = habit("a", "21:00")
        dao.insertTask(base.copy(reminders = base.reminders!!.map { r -> r.copy(days = List(7) { it == 1 }) })) // Mondays
        memory.last = utcMs(2026, 9, 20, 12, 0)
        checker(n).checkReminders(FIXED_NOW_MS)
        assertEquals(listOf("Missed on Mon 21 Sep at 21:00 - Time to score your habit!"), bodies())
    }

    @Test
    fun `nothing without an earlier check, before it, or for a stamp in the future`() = runBlocking {
        dao.insertTask(habit("a", "21:00"))
        for (last in listOf(null, utcMs(2026, 9, 23, 21, 0), FIXED_NOW_MS + 86_400_000L)) {
            memory.last = last
            assertEquals("last check $last", 0, checker(n).checkReminders(FIXED_NOW_MS))
        }
    }

    @Test
    fun `nothing for a done or fired slot, a new task or a wrong time`() = runBlocking {
        val daily = habit("ticked", "21:00").copy(type = "daily")
        dao.insertTask(daily.copy(doneDay = 20260923))
        dao.insertTask(daily.copy(id = "done", done = true))
        dao.insertTask(habit("todo", "21:00").copy(type = "todo", done = true))
        dao.insertTask(habit("web", "21:00", lastFiredKey = "20260923-21:00"))
        dao.insertTask(habit("new", "21:00").copy(createdAt = utcMs(2026, 9, 24, 7, 0)))
        dao.insertTask(habit("odd", "21:0"))
        memory.last = utcMs(2026, 9, 23, 12, 0)
        assertEquals(bodies().toString(), 0, checker(n).checkReminders(FIXED_NOW_MS))
    }

    /** 23:00 in UTC; the phone moves to UTC+2, where it is 01:00 of the next day: 23:30 never came. */
    @Test
    fun `a slot that a timezone change jumps over is shown`() = runBlocking {
        dao.insertTask(habit("a", "23:30"))
        var zone = UTC
        val c = checker(n) { zone }
        assertEquals(0, c.checkReminders(utcMs(2026, 9, 24, 23, 0)))
        zone = TimeZone.getTimeZone("Europe/Bratislava")
        assertEquals(1, c.checkReminders(utcMs(2026, 9, 24, 23, 1)))
        assertEquals(listOf("Missed yesterday at 23:30 - Time to score your habit!"), bodies())
    }

    @Test
    fun `with notifications off the check still counts, as in the web app`() = runBlocking {
        dao.insertTask(habit("a", "21:00"))
        memory.last = utcMs(2026, 9, 23, 20, 0)
        assertEquals(0, checker(n, gate = false).checkReminders(FIXED_NOW_MS))
        assertEquals(0, checker(n).checkReminders(FIXED_NOW_MS + 60_000))
    }

    @Test
    fun `a sync that brings the old fire key back does not ring again`() = runBlocking {
        dao.insertTask(habit("a", "12:00"))
        assertEquals(1, checker(n).checkReminders(FIXED_NOW_MS))
        dao.insertTask(habit("a", "12:00")) // the merge took the web's copy
        assertEquals(0, checker(n).checkReminders(FIXED_NOW_MS + 60_000))
        assertEquals("the next day rings", 1, checker(n).checkReminders(FIXED_NOW_MS + 86_400_000L))
    }

    @Test
    fun `one failing task does not silence the others and is tried again`() = runBlocking {
        dao.insertTask(habit("a", "12:00").copy(orderIndex = 1))
        dao.insertTask(habit("b", "12:00").copy(orderIndex = 2))
        var broken = true
        val flaky = ReminderNotifier { p -> if (broken && p.title == "H-a") error("boom") else n.post(p) }
        assertEquals(1, checker(flaky).checkReminders(FIXED_NOW_MS))
        assertEquals(null, memory.last)
        broken = false
        assertEquals(1, checker(flaky).checkReminders(FIXED_NOW_MS + 1_000))
        assertEquals(listOf("H-b", "H-a"), n.posted.map { it.title })
    }

    @Test
    fun `two reminders of one task get their own tags`() = runBlocking {
        val a = habit("a", "08:00")
        dao.insertTask(a.copy(reminders = a.reminders!! + a.reminders!![0].copy(id = "r2", time = "09:00")))
        checker(n).checkReminders(FIXED_NOW_MS)
        assertEquals(listOf("questa-a-0800", "questa-a-0900"), n.posted.map { it.tag })
    }

    @Test
    fun `the phone's memory survives a restart and is not in the backup`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val m = PrefsReminderMemory(ctx)
        assertEquals(null, m.lastCheck())
        m.addFired("a#0|20260924-12:00")
        m.addFired("b#0|20260924-12:00")
        assertEquals(setOf("a#0|20260924-12:00", "b#0|20260924-12:00"), PrefsReminderMemory(ctx).fired())
        m.checked(5L, setOf("b#0|20260924-12:00"))
        assertEquals(5L, PrefsReminderMemory(ctx).lastCheck())
        assertEquals(setOf("b#0|20260924-12:00"), PrefsReminderMemory(ctx).fired())
        val res = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
        val line = "<exclude domain=\"sharedpref\" path=\"${PrefsReminderMemory.PREFS}.xml\" />"
        assertEquals(1, File(res, "backup_rules.xml").readText().split(line).size - 1)
        assertEquals("cloud and transfer", 2, File(res, "data_extraction_rules.xml").readText().split(line).size - 1)
    }
}
