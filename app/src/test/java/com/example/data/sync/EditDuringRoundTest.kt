package com.example.data.sync

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.RewardEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.auth.DropboxConfigRule
import com.example.data.sync.merge.OptiSnapshotMerger
import com.example.data.sync.merge.SnapshotMerger
import com.example.ui.analytics.AnalyticsViewModel
import com.example.ui.analytics.MetricDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The user taps while a round writes its result. The tap must count on top of what the round
 * brought. When it wrote the rows it had read before, the other device's gold was gone, everywhere.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditDuringRoundTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fake = FakeDropboxServer()
    private val client = DropboxService.client
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val devices = mutableListOf<RoundDevice>()

    @get:Rule val config = DropboxConfigRule()
    @get:Rule val files = TemporaryFolder()

    /** Runs while device a's round holds its transaction. */
    private var tap: (suspend () -> Unit)? = null
    private var tapping: Job? = null

    @Before fun setUp() { DropboxService.client = fake.asClient() }

    @After fun tearDown() {
        DropboxService.client = client
        FakeDropboxServer.restoreInterlockPolicy()
        SyncLock.resetForTest()
        devices.forEach { it.close() }
    }

    private fun device(id: String, merger: SnapshotMerger) =
        RoundDevice(context, id, merger, dbFile = files.newFile("$id.db").also { it.delete() }).also { devices += it }

    private fun tapDuringRound(expectedGold: Double, act: suspend RoundDevice.() -> Unit) = runBlocking {
        val opti = OptiSnapshotMerger()
        val a = device("dev-a", SnapshotMerger { base, local, remote, ctx, sink ->
            tap?.let { t -> tap = null; tapping = scope.launch { t() }; Thread.sleep(400) } // the tap has read by now, or waits
            opti.merge(base, local, remote, ctx, sink)
        })
        val b = device("dev-b", opti)
        a.link(); b.link()
        a.db.characterDao().insertCharacter(CharacterEntity(name = "h", gold = 100.0, hp = 20.0, updatedAt = 1000))
        a.db.taskDao().insertTask(TaskEntity(id = "t1", type = "todo", title = "old", difficulty = "easy", updatedAt = 1000, createdAt = 1000))
        a.db.taskDao().insertTask(TaskEntity(id = "h1", type = "habit", title = "Walk", difficulty = "easy", updatedAt = 1000, createdAt = 1000))
        a.db.rewardDao().insertReward(RewardEntity(id = "r1", title = "Tea", cost = 10.0, updatedAt = 1000, createdAt = 1000))
        a.repository.stampLocalSaved(); b.seedBase("none", "{}")
        a.manager.sync(); b.manager.sync()

        val c = b.db.characterDao().getCharacterSync()!!
        b.db.characterDao().updateCharacter(c.copy(gold = c.gold + 50, updatedAt = b.hlc.now()))
        b.repository.stampLocalSaved()
        b.manager.sync()

        tap = { a.act() }
        a.manager.sync()
        delay(1); tapping!!.join()
        assertEquals("both gains count", expectedGold, a.db.characterDao().getCharacterSync()!!.gold, 0.001)
    }

    private fun reward(value: Double = 0.0) = com.example.data.RpgEngine.completionReward("easy", value).gold

    @Test fun completeTask() = tapDuringRound(150 + reward()) { repository.completeTask("t1") }
    @Test fun habitUp() = tapDuringRound(150 + reward()) { repository.scoreHabitUp("h1") }
    @Test fun habitDown() = tapDuringRound(150.0) { repository.scoreHabitDown("h1") }
    @Test fun buyReward() = tapDuringRound(140.0) { repository.buyReward("r1") }
    @Test fun buyPotion() = tapDuringRound(150 - com.example.data.RpgEngine.SHOP_ITEMS.first { it.id == "potion" }.cost.toDouble()) { repository.buyPotion("potion") }
    @Test fun uncompleteTask() = tapDuringRound(150.0) { repository.completeTask("t1"); repository.uncompleteTask("t1") }
}

/** The custom metrics are one list in one row: saving one must not drop the one a round brings. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SaveMetricDuringRoundTest {
    @get:Rule val files = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun bothMetricsStay() = runBlocking {
        val d = RoundDevice(ApplicationProvider.getApplicationContext(), "dev-m", dbFile = files.newFile("m.db").also { it.delete() })
        val repo = d.repository
        repo.saveMetricsExtrasJson("""[{"id":"m1","name":"Old","keyword":"old"}]""")
        val vm = AnalyticsViewModel(repo)
        try {
            val inside = CompletableDeferred<Unit>()
            val round = scope.launch {
                repo.inTransaction {
                    repo.saveMetricsExtrasJson("""[{"id":"m1","name":"Old","keyword":"old"},{"id":"m2","name":"PC","keyword":"pc"}]""")
                    inside.complete(Unit)
                    delay(400) // saveMetric has read by now, or waits
                }
            }
            inside.await()
            assertTrue(vm.saveMetric(MetricDraft(name = "Phone", keyword = "phone")))
            round.join(); vm.awaitWrites()
            val names = SerializationEngine.parseJsonArray(repo.getMetricsExtrasJson()!!).map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(listOf("Old", "PC", "Phone"), names)
        } finally {
            vm.viewModelScope.cancel(); scope.cancel(); d.close()
        }
    }
}
