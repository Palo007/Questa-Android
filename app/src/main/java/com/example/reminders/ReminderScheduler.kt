package com.example.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import java.util.TimeZone

/** The AlarmManager calls the scheduler makes, one alarm per key. Tests pass a fake. */
interface AlarmApi {
    fun canScheduleExactAlarms(): Boolean
    fun setExactAndAllowWhileIdle(key: String, triggerAtMs: Long)
    fun setAndAllowWhileIdle(key: String, triggerAtMs: Long)
    fun set(key: String, triggerAtMs: Long)
    fun cancel(key: String)
}

/** The keys of the items that have a next slot, and the time of the alarm. Local only, never synced (D10). */
interface ArmedKeyStore {
    fun read(): Set<String>
    fun write(keys: Set<String>)
    /** WP-8.22-B: when [ReminderScheduler.rearm] last re-derived the alarms (Settings "Last checked"). */
    fun markChecked(atMs: Long) {}
    fun lastCheckedAt(): Long = 0L
    /** When the one alarm fires; 0 = none. */
    fun alarmAt(): Long
    fun writeAlarmAt(atMs: Long)
}

/**
 * WP-8.11 (PX-73): [rearm] re-derives the next slot of each item ([ReminderEngine.nextFireMs]) and sets
 * ONE alarm, for the earliest: every alarm checks all reminders and re-arms, and Android allows an app
 * only 500 alarms. (Alarms per reminder of an older version fire once more, find nothing new and are gone.)
 *
 * Tiers (minSdk 26): API 31+ without the exact permission -> setAndAllowWhileIdle, else
 * setExactAndAllowWhileIdle. A SecurityException (permission revoked mid-flight) falls back to set.
 */
class ReminderScheduler(
    private val alarms: AlarmApi,
    private val store: ArmedKeyStore,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val clock: ReminderClock = SystemReminderClock,
    private val tz: () -> TimeZone = { TimeZone.getDefault() }
) {
    constructor(ctx: Context, am: AlarmManager) :
        this(AndroidAlarmApi(ctx.applicationContext, am), PrefsArmedKeyStore(ctx.applicationContext))

    @Synchronized
    fun rearm(items: List<ReminderItem>, nowMs: Long = clock.nowMs()) {
        val zone = tz()
        val slots = LinkedHashMap<String, Long>()
        for (item in items) ReminderEngine.nextFireMs(item, nowMs, zone)?.let { slots[item.key] = it }
        val next = slots.values.minOrNull()
        if (next == null) alarms.cancel(ALARM_KEY) else schedule(ALARM_KEY, next)
        store.writeAlarmAt(next ?: 0L)
        store.write(slots.keys.toSet())
        store.markChecked(nowMs)
    }

    /** The alarm's time has come, but it has not run (its run would have re-armed). */
    fun isOverdue(nowMs: Long): Boolean = store.alarmAt() in 1L..nowMs

    fun armedCount(): Int = store.read().size

    fun lastCheckedAt(): Long = store.lastCheckedAt()

    private fun schedule(key: String, fireAt: Long) {
        try {
            when {
                sdkInt >= 31 && !alarms.canScheduleExactAlarms() -> alarms.setAndAllowWhileIdle(key, fireAt)
                else -> alarms.setExactAndAllowWhileIdle(key, fireAt)
            }
        } catch (e: SecurityException) {
            alarms.set(key, fireAt)
        }
    }

    companion object {
        const val ACTION_FIRE = "com.example.reminders.ACTION_REMINDER_FIRE"
        const val EXTRA_KEY = "key"
        const val ALARM_KEY = "next"
    }
}

/** The real [AlarmApi]: one broadcast PendingIntent per key (request code = key.hashCode()). */
class AndroidAlarmApi(private val ctx: Context, private val am: AlarmManager) : AlarmApi {
    override fun canScheduleExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()

    override fun setExactAndAllowWhileIdle(key: String, triggerAtMs: Long) =
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent(key))

    override fun setAndAllowWhileIdle(key: String, triggerAtMs: Long) =
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent(key))

    override fun set(key: String, triggerAtMs: Long) =
        am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent(key))

    override fun cancel(key: String) = am.cancel(pendingIntent(key))

    private fun pendingIntent(key: String): PendingIntent {
        val intent = Intent(ReminderScheduler.ACTION_FIRE)
            .setClass(ctx, ReminderReceiver::class.java)
            .putExtra(ReminderScheduler.EXTRA_KEY, key)
        return PendingIntent.getBroadcast(
            ctx, key.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** Armed keys in a private SharedPreferences file, one string-set entry. */
class PrefsArmedKeyStore(ctx: Context) : ArmedKeyStore {
    private val prefs: SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): Set<String> = prefs.getStringSet(KEY, emptySet())?.toSet() ?: emptySet()

    override fun write(keys: Set<String>) {
        prefs.edit().putStringSet(KEY, HashSet(keys)).apply()
    }

    override fun markChecked(atMs: Long) {
        prefs.edit().putLong(KEY_CHECKED, atMs).apply()
    }

    override fun lastCheckedAt(): Long = prefs.getLong(KEY_CHECKED, 0L)

    override fun alarmAt(): Long = prefs.getLong(KEY_ALARM_AT, 0L)

    override fun writeAlarmAt(atMs: Long) {
        prefs.edit().putLong(KEY_ALARM_AT, atMs).apply()
    }

    private companion object {
        const val PREFS = "questa_reminders"
        const val KEY = "armed_keys"
        const val KEY_CHECKED = "last_checked_at"
        const val KEY_ALARM_AT = "alarm_at"
    }
}
