package com.example.data.local

import com.example.data.local.entities.ChecklistItem
import com.example.data.local.entities.TaskHistoryPoint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One entry that cannot be read emptied the whole list, and the next tap saved and synced it empty. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConvertersTest {
    private val c = Converters()

    @Test fun oneUnreadableEntry_costsOnlyItself() {
        val history = c.fromTaskHistoryList(listOf(TaskHistoryPoint(date = 1, value = 1.0), TaskHistoryPoint(date = 2, value = 2.0)))
        assertEquals(listOf(1L, 2L), c.toTaskHistoryList(history).map { it.date })
        assertEquals(listOf(1L, 2L), c.toTaskHistoryList(history.dropLast(1) + ",5,{\"date\":{}}]").map { it.date })
        val steps = c.fromChecklist(listOf(ChecklistItem(id = "a", text = "x", done = false)))
        assertEquals(listOf("a"), c.toChecklist(steps.dropLast(1) + ",\"odd\"]").map { it.id })
        assertEquals(listOf("g"), c.toStringList("[\"g\",{}]"))
        assertEquals(emptyList<String>(), c.toStringList("no list"))
    }
}
