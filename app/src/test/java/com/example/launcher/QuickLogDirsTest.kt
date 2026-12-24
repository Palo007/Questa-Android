package com.example.launcher

import com.example.data.local.dao.ShortcutHabitRow
import com.example.data.local.entities.QuickLogMode
import org.junit.Assert.assertEquals
import org.junit.Test

class QuickLogDirsTest {
    private fun habit(mode: QuickLogMode?, up: Boolean? = true, down: Boolean? = true, id: String = "h") =
        ShortcutHabitRow(id = id, title = "T", quickLog = mode, up = up, down = down)

    @Test fun directionsFollowTheSettingAndTheButtonsOfTheHabit() {
        assertEquals(emptyList<Int>(), QuickLogMeta.dirs(habit(null)))
        assertEquals(listOf(1), QuickLogMeta.dirs(habit(QuickLogMode.UP)))
        assertEquals(listOf(-1), QuickLogMeta.dirs(habit(QuickLogMode.DOWN)))
        assertEquals(listOf(1, -1), QuickLogMeta.dirs(habit(QuickLogMode.BOTH)))
        assertEquals(listOf(1), QuickLogMeta.dirs(habit(QuickLogMode.BOTH, down = false)))
        assertEquals(emptyList<Int>(), QuickLogMeta.dirs(habit(QuickLogMode.DOWN, down = false)))
        assertEquals("not set counts as on", listOf(1, -1), QuickLogMeta.dirs(habit(QuickLogMode.BOTH, up = null, down = null)))
    }

    @Test fun onlyHabitsWithAnIdAreListed() {
        val list = QuickLogMeta.habits(listOf(habit(QuickLogMode.UP), habit(null, id = "off"), habit(QuickLogMode.UP, id = "")))
        assertEquals(listOf("h", "off"), list.map { it.id })
        assertEquals(listOf(listOf(1), emptyList()), list.map { it.dirs })
    }
}
