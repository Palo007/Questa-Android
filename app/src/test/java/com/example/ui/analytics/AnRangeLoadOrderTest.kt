package com.example.ui.analytics

import com.example.data.local.entities.TaskEntity
import com.example.data.local.entities.TaskHistoryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The saved slider range must survive a cold start: Opti runs normRange() only inside layout(), after
 * the data is loaded. normalize() on the still-empty placeholder AnData (90-day span) must not clamp it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnRangeLoadOrderTest : AnalyticsVmTestBase() {

    private val scheduler = TestCoroutineScheduler()

    /** Holds the VM's flows until [TestCoroutineScheduler.advanceUntilIdle], like a cold start before Room emits. */
    private fun pauseMain() = Dispatchers.setMain(StandardTestDispatcher(scheduler))

    private fun oldTask(daysAgo: Int) = TaskEntity(
        id = "t1", type = "habit", title = "Pushups", createdAt = clock - daysAgo * AnalyticsCalc.DAY, updatedAt = clock,
        history = listOf(TaskHistoryPoint(date = clock - daysAgo * AnalyticsCalc.DAY, value = 1.0, scoredUp = 1)),
    )

    @Test
    fun `normalize before data loads keeps a saved range longer than 90 days`() {
        runBlocking { repo.insertTask(oldTask(400)) }
        store.save(AnPrefs(fromOff = 365, toOff = 0, snap = "365d"))
        pauseMain()
        newVm()
        assertTrue("precondition: inputs not emitted yet", vm.data.value.events.isEmpty())

        vm.normalize()
        assertEquals(365, store.load().fromOff)
        assertEquals(365, vm.prefs.value.fromOff)

        scheduler.advanceUntilIdle()
        assertFalse("data loaded", vm.data.value.events.isEmpty())
        vm.normalize()
        scheduler.advanceUntilIdle()
        assertEquals(365, store.load().fromOff)
        assertEquals("365d", store.load().snap)
    }

    // a hand-set range (no chip): a chip keeps its own days, see the next test
    @Test
    fun `normalize after load with no events still clamps to the 90-day span`() {
        store.save(AnPrefs(fromOff = 365, toOff = 0, snap = null))
        pauseMain()
        newVm()
        scheduler.advanceUntilIdle()
        assertTrue(vm.data.value.events.isEmpty())

        vm.normalize()
        assertEquals(90, store.load().fromOff)
    }

    @Test
    fun `the 1y chip keeps its 365 days with little data, and a value stored too short is repaired`() {
        runBlocking { repo.insertTask(oldTask(30)) }
        store.save(AnPrefs(fromOff = 30, toOff = 0, snap = "365d")) // as older versions stored it
        newVm()
        runBlocking { vm.data.first { it.loaded && it.events.isNotEmpty() } }
        vm.normalize()
        assertEquals(365, store.load().fromOff)

        runBlocking { repo.insertTask(oldTask(400).copy(id = "t2")); vm.data.first { it.events.size == 2 } }
        vm.normalize()
        assertEquals("365d", store.load().snap)
        assertEquals(clock - 365 * AnalyticsCalc.DAY, vm.window().first)
    }
}
