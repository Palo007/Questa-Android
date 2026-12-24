package com.example.reminders

import android.content.Context
import android.content.SharedPreferences

/**
 * What this phone remembers about its own reminder checks. Never synced and not in the backup (see
 * res/xml/backup_rules.xml): a merge can take `lastFiredKey` back to an older value, these notes stay.
 */
interface ReminderMemory {
    /** Local clock reading ([ReminderEngine.wallMs]) of the last complete check; null = none yet. */
    fun lastCheck(): Long?
    /** Notes `<taskId>#<reminder>|<fireKey>` of the slots shown here. */
    fun fired(): Set<String>
    fun addFired(note: String)
    /** A complete check: its clock reading and the notes to keep. */
    fun checked(wallMs: Long, keep: Set<String>)
}

class PrefsReminderMemory(ctx: Context) : ReminderMemory {
    private val prefs: SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun lastCheck(): Long? = if (prefs.contains(KEY_CHECKED)) prefs.getLong(KEY_CHECKED, 0L) else null

    override fun fired(): Set<String> = prefs.getStringSet(KEY_FIRED, emptySet())?.toSet() ?: emptySet()

    // commit, not apply: the process may end right after the notification.
    override fun addFired(note: String) {
        prefs.edit().putStringSet(KEY_FIRED, HashSet(fired() + note)).commit()
    }

    override fun checked(wallMs: Long, keep: Set<String>) {
        prefs.edit().putLong(KEY_CHECKED, wallMs).putStringSet(KEY_FIRED, HashSet(keep)).commit()
    }

    internal companion object {
        const val PREFS = "questa_reminder_memory"
        private const val KEY_CHECKED = "checked_wall_ms"
        private const val KEY_FIRED = "fired_slots"
    }
}
