package com.example.launcher

import com.example.data.LocalTapQueue
import com.example.data.TapResult
import com.example.data.TapTestBase
import com.example.data.boot.BootGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** A launcher tap made before the day has started counts as soon as the gate opens, once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickLogDrainWorkerTest : TapTestBase() {
    private val zone = ZoneId.of("Europe/Bratislava")
    private val now = LocalDateTime.of(2026, 9, 25, 12, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun tapBeforeTheDayStarts_isAppliedWhenTheGateOpens_once() = runBlocking {
        val q = LocalTapQueue(dev.syncDataStore, repo, { zone }, { now })
        BootGate.bootStartDay(configured = true, barrierDone = true)
        assertEquals(TapResult.GATED, q.enqueue(rec("t")))
        var drains = 0
        val opened = QuickLogDrainWorker.drainUntilOpen({
            if (++drains == 3) BootGate.onFirstRoundSettled(null)
            q.drain(now).map { it.second }
        }, pauseMs = 1L)
        assertTrue(opened)
        assertEquals(3, drains)
        assertEquals(1, h1().cUp)
        assertTrue(QuickLogDrainWorker.drainUntilOpen({ q.drain(now).map { it.second } }, pauseMs = 1L))
        assertEquals(1, h1().cUp)
    }

    @Test fun gateThatStaysClosed_givesUp_soTheWorkerCanTryLater() = runBlocking {
        assertFalse(QuickLogDrainWorker.drainUntilOpen({ listOf(TapResult.GATED) }, tries = 3, pauseMs = 1L))
    }
}
