package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.example.data.boot.BootGate
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.RoundDevice
import com.example.data.sync.SyncDataStore
import com.example.data.sync.SyncKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

private val ZONE: ZoneId = ZoneId.of("Europe/Bratislava")
private fun at(d: Int, h: Int, mi: Int = 0, s: Int = 0): Long =
    LocalDateTime.of(2026, 9, d, h, mi, s).atZone(ZONE).toInstant().toEpochMilli()

abstract class TapTestBase {
    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected lateinit var dev: RoundDevice
    protected val repo get() = dev.repository

    @Before fun tapSetUp() = runBlocking {
        dev = RoundDevice(context, "dev-tap")
        dev.syncDataStore.saveLocalDeviceId("dev-tap")
        BootGate.resetForTest(CoroutineScope(Dispatchers.Default), { at(25, 12) }, ZONE)
        repo.insertTask(TaskEntity(id = "h1", type = "habit", title = "Water", difficulty = "easy", updatedAt = 1L, createdAt = com.example.data.clock.PhysicalClock.nowMs()))
        repo.insertTask(TaskEntity(id = "d1", type = "daily", title = "Read", updatedAt = 1L, createdAt = com.example.data.clock.PhysicalClock.nowMs()))
    }

    @After fun tapTearDown() { dev.close(); com.example.data.boot.restoreRealBootClock() }

    protected fun rec(id: String, habit: String = "h1", dir: Int = 1, ts: Long = at(25, 9)) =
        TapRecord(id = id, habitId = habit, dir = dir, ts = ts, tzOffsetMin = 120, src = "android-shortcut")

    protected suspend fun h1() = repo.getTaskByIdSync("h1")!!
    protected suspend fun tapEvents() = repo.allLogs.first().filter { it.kind == "habitTap" }
}

/** WP-8.6 card: ApplyHabitTapOutcomesTest (6 rows), app.js:2436-2459 plus the consumer's uid check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApplyHabitTapOutcomesTest : TapTestBase() {
    @Test fun row1_sameDay_applied_countersRise_eventCarriesUidTsSrc() = runBlocking {
        val r = rec("a")
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(r, at(25, 12), ZONE) { false })
        assertEquals(1, h1().cUp)
        val e = tapEvents().single()
        assertEquals("inbox-a", e.uid)
        assertEquals(r.ts, e.timestamp)
        assertEquals("dev-tap", e.dev)
        assertTrue(e.payloadJson!!.contains("\"src\":\"android-shortcut\""))
    }

    @Test fun row2_earlierDay_eventOnly_lateUnscored_countersUnchanged() = runBlocking {
        val r = rec("b", ts = at(24, 21))
        assertEquals(TapResult.EVENT_ONLY, repo.applyHabitTap(r, at(25, 12), ZONE) { false })
        assertEquals(0, h1().cUp + h1().cDown)
        val e = tapEvents().single()
        assertEquals("inbox-b", e.uid)
        assertTrue(e.payloadJson!!.contains("\"late\":true"))
        assertTrue(e.payloadJson!!.contains("\"scored\":false"))
    }

    @Test fun row3_unknownHabitOrDir_unknown() = runBlocking {
        assertEquals(TapResult.UNKNOWN, repo.applyHabitTap(rec("c", habit = "nope"), at(25, 12), ZONE) { false })
        assertEquals(TapResult.UNKNOWN, repo.applyHabitTap(rec("c2", habit = "d1"), at(25, 12), ZONE) { false })
        assertEquals(TapResult.UNKNOWN, repo.applyHabitTap(rec("c3", dir = 0), at(25, 12), ZONE) { false })
        assertTrue(tapEvents().isEmpty())
    }

    @Test fun row4_gateClosed_gated_bootGateIsTheDefault() = runBlocking {
        BootGate.bootStartDay(configured = true, barrierDone = true)
        assertTrue(BootGate.blocksInput())
        assertEquals(TapResult.GATED, repo.applyHabitTap(rec("d"), at(25, 12), ZONE))
        assertEquals(0, h1().cUp)
        BootGate.onFirstRoundSettled(null)
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(rec("d"), at(25, 12), ZONE))
    }

    @Test fun row5_applyFailure_error_neverAThrow() = runBlocking {
        val broken: () -> Boolean = { throw IllegalStateException("gate read failed") }
        // A gate read that throws is treated as gated (Opti: catch -> gated = true).
        assertEquals(TapResult.GATED, repo.applyHabitTap(rec("e"), at(25, 12), ZONE, broken))
        // Any failure inside the apply (here: the event table is gone) is ERROR (Opti: catch(e) -> 'error').
        dev.db.openHelper.writableDatabase.execSQL("DROP TABLE event_logs")
        assertEquals(TapResult.ERROR, repo.applyHabitTap(rec("e2"), at(25, 12), ZONE) { false })
    }

    @Test fun row5b_countersDidNotRise_error_rollsBack_soTheRetryScores() = runBlocking {
        // review 26 minor (a): the event must not stay behind on ERROR, or the retry would be
        // ALREADY_APPLIED and the tap would be dropped without a tapError.
        val noRise: suspend (TaskEntity, Int, String, Long, String, String) -> TaskEntity = { t, d, u, ts, s, dv ->
            repo.scoreHabitTapped(t, d, u, ts, s, dv)
            t // counters "did not rise"
        }
        assertEquals(TapResult.ERROR, repo.applyHabitTapWith(rec("g"), at(25, 12), ZONE, { false }, noRise))
        assertTrue("no event, so no uid stored", tapEvents().isEmpty())
        assertEquals("the partial score is rolled back", 0, h1().cUp)
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(rec("g"), at(25, 12), ZONE) { false })
        assertEquals(1, h1().cUp)
        assertEquals(1, tapEvents().size)
    }

    @Test fun row6_duplicateUid_alreadyApplied_scoredOnce_evenConcurrently() = runBlocking {
        val r = rec("f")
        val results = (1..4).map { async(Dispatchers.Default) { repo.applyHabitTap(r, at(25, 12), ZONE) { false } } }.awaitAll()
        assertEquals(1, results.count { it == TapResult.APPLIED })
        assertEquals(3, results.count { it == TapResult.ALREADY_APPLIED })
        assertEquals(1, h1().cUp)
        assertEquals(1, tapEvents().size)
    }
}

/** F28: a tap before the answer to "what about yesterday?" counts for the new period, and the cron keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TapBeforeTheCronTest : TapTestBase() {
    private suspend fun seed(freq: String?) {
        repo.insertCharacter(repo.getCharacterSync().copy(lastCron = "20260924"))
        repo.insertTask(h1().copy(cUp = 4, resetFreq = freq))
    }

    @Test fun dailyCounter_startsAtTheTap_andSurvivesTheCron() = runBlocking {
        seed(null)
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(rec("p1"), at(25, 12), ZONE) { false })
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(rec("p2"), at(25, 12), ZONE) { false })
        assertEquals("yesterday's 4 are not in it", 2, h1().cUp)
        assertTrue(repo.runCron(at(25, 13)))
        assertEquals("the cron leaves today's taps", 2, h1().cUp)
        assertTrue(repo.runCron(at(26, 13)))
        assertEquals("the next day resets as always", 0, h1().cUp)
    }

    @Test fun weeklyCounter_inTheSameWeek_goesOn() = runBlocking {
        seed("weekly") // 24 and 25 September 2026: Thursday, Friday
        assertEquals(TapResult.APPLIED, repo.applyHabitTap(rec("w1"), at(25, 12), ZONE) { false })
        assertEquals(5, h1().cUp)
        assertTrue(repo.runCron(at(25, 13)))
        assertEquals(5, h1().cUp)
    }
}

/** WP-8.6 card: NearMidnightTapTest (D23: the day is judged on the PHYSICAL clock, not the HLC). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NearMidnightTapTest : TapTestBase() {
    @Test fun hlcSixtySecondsAhead_tapAt235930_isApplied_notEventOnly() = runBlocking {
        val tap = at(25, 23, 59, 30)
        val physicalNow = tap + 10_000L // 23:59:40, same local day
        // A device whose HLC is 60 s ahead, i.e. already past midnight.
        val ahead = RoundDevice(context, "dev-mid", hlcSeed = physicalNow + 60_000L)
        try {
            assertTrue(ahead.hlc.lastIssued.value > at(26, 0))
            ahead.repository.insertTask(TaskEntity(id = "h1", type = "habit", title = "Water", updatedAt = 1L, createdAt = com.example.data.clock.PhysicalClock.nowMs()))
            assertEquals(TapResult.APPLIED, ahead.repository.applyHabitTap(rec("m", ts = tap), physicalNow, ZONE) { false })
            assertEquals(1, ahead.repository.getTaskByIdSync("h1")!!.cUp)
        } finally {
            ahead.close()
        }
    }
}

/** WP-8.6 card: LocalTapQueueTest (GATED kept, ERROR retried 3 times then dropped). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalTapQueueTest : TapTestBase() {
    @Test fun gatedIsKept_thenAppliedWhenTheGateOpens() = runBlocking {
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) })
        BootGate.bootStartDay(configured = true, barrierDone = true)
        assertEquals(TapResult.GATED, q.enqueue(rec("g")))
        assertEquals(listOf("g"), q.pending().map { it.id })
        BootGate.onFirstRoundSettled(null)
        val drained = q.drain(at(25, 12))
        assertEquals(TapResult.APPLIED, drained.single().second)
        assertTrue(q.pending().isEmpty())
        assertEquals(1, h1().cUp)
    }

    @Test fun errorIsRetriedThreeTimes_thenDroppedWithADiagEvent() = runBlocking {
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) }, apply = { _, _ -> TapResult.ERROR })
        val bad = rec("x")
        assertEquals(TapResult.ERROR, q.enqueue(bad))
        assertEquals(1, q.pending().size)
        assertEquals(TapResult.ERROR, q.drain(at(25, 12, 10)).single().second)
        assertEquals(1, q.pending().size)
        assertEquals(TapResult.ERROR, q.drain(at(25, 12, 20)).single().second)
        assertTrue("dropped after 3 attempts", q.pending().isEmpty())
        assertEquals(1, repo.allLogs.first().count { it.kind == "tapError" && it.synthetic })
    }

    /** Every tap and every round drains: with a full storage three tries passed in a second. */
    @Test fun triesInQuickSuccession_countAsOne() = runBlocking {
        var storageFull = true
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) },
            apply = { r, n -> if (storageFull) TapResult.ERROR else repo.applyHabitTap(r, n, ZONE) { false } })
        q.enqueue(rec("x"), at(25, 12))
        for (s in 1..4) q.drain(at(25, 12, 0, s))
        assertEquals("still waiting", 1, q.pending().size)
        storageFull = false
        assertEquals(TapResult.APPLIED, q.drain(at(25, 12, 1)).single().second)
        assertEquals(1, h1().cUp)
    }

    @Test fun anUnreadableList_isKeptAside_andTheNextTapCounts() = runBlocking {
        val broken = "[{\"rec\":{\"id\":\"old\""
        dev.syncDataStore.updatePendingTaps { broken }
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) }, apply = { r, n -> repo.applyHabitTap(r, n, ZONE) { false } })
        assertEquals(TapResult.APPLIED, q.enqueue(rec("new")))
        assertEquals(1, h1().cUp)
        assertEquals(broken, dev.syncDataStore.dataStore.data.first()[SyncKeys.PENDING_TAPS_UNREADABLE])
        q.drain(at(25, 12))
        assertEquals("told once", 1, repo.allLogs.first().count { it.kind == "tapError" && it.synthetic })
    }

    @Test fun appliedEventOnlyUnknownAlreadyApplied_areDropped() = runBlocking {
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) })
        assertEquals(TapResult.APPLIED, q.enqueue(rec("1")))
        assertEquals(TapResult.EVENT_ONLY, q.enqueue(rec("2", ts = at(24, 8))))
        assertEquals(TapResult.UNKNOWN, q.enqueue(rec("3", habit = "none")))
        repo.applyHabitTap(rec("4"), at(25, 12), ZONE) { false }
        assertEquals(TapResult.ALREADY_APPLIED, q.enqueue(rec("4")))
        assertTrue(q.pending().isEmpty())
    }

    @Test fun sameIdEnqueuedTwice_isQueuedOnce() = runBlocking {
        val q = LocalTapQueue(dev.syncDataStore, repo, { ZONE }, { at(25, 12) })
        BootGate.bootStartDay(configured = true, barrierDone = true)
        q.enqueue(rec("dup")); q.enqueue(rec("dup"))
        assertEquals(1, q.pending().size)
    }
}

/** One action of the user marks the local save once, after the commit; a rolled back one never. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SaveIsMarkedOnceTest : TapTestBase() {
    private val file = File.createTempFile("ds_count", ".preferences_pb").also { it.delete() }

    /** Counts the edits that move localSavedAt: each one writes the whole settings file. */
    private class Counting(private val real: DataStore<Preferences>) : DataStore<Preferences> {
        @Volatile var marks = 0
        override val data get() = real.data
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = real.updateData { old ->
            val next = transform(old)
            if (next[SyncDataStore.LOCAL_SAVED_AT] != old[SyncDataStore.LOCAL_SAVED_AT]) marks++
            next
        }
    }

    private val store = Counting(PreferenceDataStoreFactory.create(produceFile = { file }))
    private val counted by lazy {
        val db = dev.db
        RpgRepository(
            db.characterDao(), db.taskDao(), db.rewardDao(), db.eventLogDao(), db.tagDao(), db.deviceDao(),
            db.charHistoryDao(), db.tombstoneDao(), db.customViewDao(), db.snapshotExtrasDao(), db.metricsExtrasDao(),
            SyncDataStore(context, store), db, dev.hlc
        )
    }

    @After fun deleteFile() { file.delete() }

    @Test fun aTap_marksOnce_aRolledBackTap_never() = runBlocking {
        counted.getCharacterSync()
        store.marks = 0
        assertEquals(TapResult.APPLIED, counted.applyHabitTap(rec("a"), at(25, 12), ZONE) { false })
        assertEquals(1, store.marks)
        assertEquals(TapResult.EVENT_ONLY, counted.applyHabitTap(rec("b", ts = at(24, 8)), at(25, 12), ZONE) { false })
        assertEquals(2, store.marks)
        val noRise: suspend (TaskEntity, Int, String, Long, String, String) -> TaskEntity = { t, d, u, ts, s, dv ->
            counted.scoreHabitTapped(t, d, u, ts, s, dv)
            t
        }
        assertEquals(TapResult.ERROR, counted.applyHabitTapWith(rec("c"), at(25, 12), ZONE, { false }, noRise))
        assertEquals("nothing was saved", 2, store.marks)
    }

    @Test fun manyRowsInOneUserEdit_markOnce() = runBlocking {
        store.marks = 0
        counted.userEdit {
            counted.getAllTasksSync().forEachIndexed { i, t -> counted.updateTask(t.copy(orderIndex = 10L + i)) }
            true
        }
        assertEquals(1, store.marks)
        counted.userEdit { false }
        assertEquals("nothing written, nothing marked", 1, store.marks)
    }
}
