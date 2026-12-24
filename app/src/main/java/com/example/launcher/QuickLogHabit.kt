package com.example.launcher

import com.example.data.local.entities.QuickLogMode
import com.example.data.local.entities.TaskEntity

/** One habit for the launcher shortcuts. [quickLog] = at least one direction. */
data class QuickLogHabit(val id: String, val title: String, val quickLog: Boolean, val dirs: List<Int>)

/** Which shortcuts a habit gets (app.js `quickLogMode`). */
object QuickLogMeta {
    /** +1 for 'up'/'both' unless `t.up === false`, -1 for 'down'/'both' unless `t.down === false`. */
    fun dirs(t: TaskEntity): List<Int> {
        val m = t.quickLog ?: QuickLogMode.OFF
        val out = ArrayList<Int>(2)
        if ((m == QuickLogMode.UP || m == QuickLogMode.BOTH) && t.up != false) out.add(1)
        if ((m == QuickLogMode.DOWN || m == QuickLogMode.BOTH) && t.down != false) out.add(-1)
        return out
    }

    /** Habits with an id, in list order. */
    fun habits(tasks: List<TaskEntity>): List<QuickLogHabit> =
        tasks.filter { it.type == "habit" && it.id.isNotEmpty() }
            .map { t -> dirs(t).let { d -> QuickLogHabit(t.id, t.title, d.isNotEmpty(), d) } }
}
