package com.example.launcher

import com.example.data.local.dao.ShortcutHabitRow
import com.example.data.local.entities.QuickLogMode

/** One habit for the launcher shortcuts; [dirs] is empty when it has none. */
data class QuickLogHabit(val id: String, val title: String, val dirs: List<Int>)

/** Which shortcuts a habit gets (app.js `quickLogMode`). */
object QuickLogMeta {
    /** +1 for 'up'/'both' unless `t.up === false`, -1 for 'down'/'both' unless `t.down === false`. */
    fun dirs(t: ShortcutHabitRow): List<Int> {
        val m = t.quickLog ?: QuickLogMode.OFF
        val out = ArrayList<Int>(2)
        if ((m == QuickLogMode.UP || m == QuickLogMode.BOTH) && t.up != false) out.add(1)
        if ((m == QuickLogMode.DOWN || m == QuickLogMode.BOTH) && t.down != false) out.add(-1)
        return out
    }

    /** Habits with an id, in list order. */
    fun habits(rows: List<ShortcutHabitRow>): List<QuickLogHabit> =
        rows.filter { it.id.isNotEmpty() }.map { QuickLogHabit(it.id, it.title, dirs(it)) }
}
