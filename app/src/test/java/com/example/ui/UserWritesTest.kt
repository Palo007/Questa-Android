package com.example.ui

import com.example.data.boot.BootGate
import com.example.data.clock.PhysicalClock
import com.example.data.local.entities.RewardEntity
import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** The view model: what the user writes is kept, and the saved view state is read once. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserWritesTest : RyaTestBase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stopWatching() = scope.cancel()

    private suspend fun waitFor(cond: suspend () -> Boolean) {
        var n = 0
        while (!cond() && n++ < 60) delay(50)
        assertTrue("waited 3 s", cond())
    }

    private suspend fun add(id: String, type: String, done: Boolean = false, orderIndex: Long = 0) =
        repo.insertTask(TaskEntity(id = id, type = type, title = id, done = done, orderIndex = orderIndex, updatedAt = 1L, createdAt = PhysicalClock.nowMs()))

    private suspend fun shown(vm: MainViewModel, count: Int) {
        vm.allTasks.launchIn(scope)
        waitFor { vm.allTasks.value.size == count }
    }

    /** The delayed saves run on the clock of the Main test dispatcher. */
    private fun passSaveDelay() = UnconfinedTestDispatcher().scheduler.advanceTimeBy(UI_SAVE_DELAY_MS + 1)

    // ---- the saved view state ----

    @Test fun `a later write of the settings file does not change the view`() = runBlocking {
        val vm = newVm()
        vm.savedScroll(ScrollTab.HABITS) // the one read is done
        vm.setSearchQuery("new")
        vm.setSelectedTab(2)
        dev.syncDataStore.saveUiSearchQuery("old")
        dev.syncDataStore.saveUiSelectedTab(1)
        delay(300)
        assertEquals("new", vm.searchQuery.value)
        assertEquals(2, vm.selectedTab.value)
    }

    @Test fun `the search text is saved once typing stops`() = runBlocking {
        val vm = newVm()
        vm.savedScroll(ScrollTab.HABITS)
        suspend fun onDisk() = UiStatePrefs.from(dev.syncDataStore.dataStore.data.first()).searchQuery
        vm.setSearchQuery("a")
        vm.setSearchQuery("ab")
        delay(200)
        assertEquals("", onDisk())
        passSaveDelay()
        waitFor { onDisk() == "ab" }
    }

    @Test fun `a scroll position is there after a restart`() = runBlocking {
        val vm = newVm()
        vm.savedScroll(ScrollTab.DAILIES)
        vm.setScroll(ScrollTab.DAILIES, ScrollPosition(7, 3))
        assertEquals("after a tab change", ScrollPosition(7, 3), vm.savedScroll(ScrollTab.DAILIES))
        passSaveDelay()
        waitFor { UiStatePrefs.from(dev.syncDataStore.dataStore.data.first()).scroll[ScrollTab.DAILIES] == ScrollPosition(7, 3) }
        clearVm(0)
        val next = newVm()
        assertEquals(ScrollPosition(7, 3), next.savedScroll(ScrollTab.DAILIES))
        assertEquals(ScrollPosition(), next.savedScroll(ScrollTab.TODOS))
    }

    // ---- writes ----

    @Test fun `a new task is written with its log entry although the app closes`() = runBlocking {
        seedChar(lastCron = "20260925")
        val vm = newVm()
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val busy = launch(Dispatchers.Default) { repo.inTransaction { held.complete(Unit); release.await() } }
        held.await()
        vm.createTask(type = "todo", title = "Kept")
        clearVm(0)
        release.complete(Unit)
        busy.join()
        waitFor { repo.getAllTasksSync().any { it.title == "Kept" } }
        val id = repo.getAllTasksSync().single().id
        assertTrue(repo.allLogs.first().any { it.taskId == id })
    }

    @Test fun `a write that fails is told and ends nothing`() = runBlocking {
        seedChar(lastCron = "20260925")
        val vm = newVm()
        val toasts = collectToasts(vm)
        val db = dev.db.openHelper.writableDatabase
        db.execSQL("CREATE TRIGGER no_task BEFORE INSERT ON tasks BEGIN SELECT RAISE(ABORT, 'no'); END")
        vm.createTask(type = "todo", title = "Lost")
        waitFor { toasts.isNotEmpty() }
        assertEquals(listOf(SAVE_FAILED_TOAST), toasts.settled())
        db.execSQL("DROP TRIGGER no_task")
        vm.createTask(type = "todo", title = "Next")
        waitFor { repo.getAllTasksSync().map { it.title } == listOf("Next") }
    }

    @Test fun `saving a task that is gone says so`() = runBlocking {
        val vm = newVm()
        val toasts = collectToasts(vm)
        vm.saveEditedTask(TaskEntity(id = "gone", type = "todo", title = "x", createdAt = 1L, updatedAt = 1L))
        waitFor { toasts.isNotEmpty() }
        assertEquals(listOf(TASK_GONE_TOAST), toasts.settled())
        assertNull(task("gone"))
    }

    /** The burst shows XP and gold, so the card shows no text; nor does it say "Not due today". */
    @Test fun `two quick taps on a due daily give one burst and no text on the card`() = runBlocking {
        seedChar(lastCron = "20260925")
        seedDaily("d1")
        val vm = newVm()
        shown(vm, 1)
        val said = CopyOnWriteArrayList<String>()
        val bursts = CopyOnWriteArrayList<MainViewModel.RewardBurst>()
        vm.floatingFeedbacks.onEach { said += it.message }.launchIn(scope)
        vm.rewardBursts.onEach { bursts += it }.launchIn(scope)
        vm.completeTask("d1", applyDueTodayGate = true)
        vm.completeTask("d1", applyDueTodayGate = true)
        waitFor { bursts.isNotEmpty() }
        assertEquals(emptyList<String>(), said.settled())
        assertEquals(1, bursts.size)
    }

    @Test fun `a plus shows the burst only, a minus the lost HP on the card`() = runBlocking {
        seedChar(lastCron = "20260925")
        add("h1", "habit")
        val vm = newVm()
        val said = CopyOnWriteArrayList<String>()
        val bursts = CopyOnWriteArrayList<MainViewModel.RewardBurst>()
        vm.floatingFeedbacks.onEach { said += it.message }.launchIn(scope)
        vm.rewardBursts.onEach { bursts += it }.launchIn(scope)
        vm.scoreHabitUp("h1")
        waitFor { bursts.isNotEmpty() }
        assertEquals(emptyList<String>(), said.settled())
        vm.scoreHabitDown("h1")
        waitFor { said.isNotEmpty() }
        assertTrue(said.single().endsWith(" HP"))
        assertEquals(1, bursts.size)
    }

    @Test fun `after midnight a to-do that the filter hides is not held back`() = runBlocking {
        seedChar()
        seedDaily("d1", done = true)
        add("t1", "todo", done = true) // the "active" filter hides it
        val vm = newVm()
        val toasts = collectToasts(vm)
        BootGate.bootStartDay(configured = false, barrierDone = true)
        awaitRolled(); awaitDayMutex()
        shown(vm, 1)
        now = at(26, 0, 5)
        vm.uncompleteTask("t1")
        waitFor { !task("t1")!!.done }
        assertFalse(NEW_DAY_TOAST in toasts.settled())
    }

    // ---- order ----

    @Test fun `moving a to-do up passes the neighbour on the screen, not a hidden one`() = runBlocking {
        seedChar(lastCron = "20260925")
        add("t1", "todo", orderIndex = 0)
        add("t2", "todo", done = true, orderIndex = 1)
        add("t3", "todo", orderIndex = 2)
        val vm = newVm()
        shown(vm, 2)
        vm.reorderTask("t3", moveUp = true)
        waitFor { repo.getAllTasksSync().map { it.id } == listOf("t3", "t2", "t1") }
    }

    @Test fun `rewards are sorted by the last change`() = runBlocking {
        for ((id, changed) in listOf("a" to 10L, "b" to 30L, "c" to 20L))
            repo.insertReward(RewardEntity(id = id, title = id, cost = 1.0, createdAt = 1L, updatedAt = changed))
        val vm = newVm()
        vm.savedScroll(ScrollTab.REWARDS)
        vm.allRewards.launchIn(scope)
        vm.setRewardSort("updated-desc")
        waitFor { vm.allRewards.value.map { it.id } == listOf("b", "c", "a") }
        vm.setRewardSort("updated-asc")
        waitFor { vm.allRewards.value.map { it.id } == listOf("a", "c", "b") }
    }

    @Test fun `a new order writes nothing but the order`() = runBlocking {
        for ((i, id) in listOf("a", "b").withIndex()) {
            add(id, "habit", orderIndex = i.toLong())
            repo.insertReward(RewardEntity(id = id, title = id, cost = 1.0, orderIndex = i.toLong(), createdAt = 1L, updatedAt = 1L))
        }
        val db = dev.db.openHelper.writableDatabase
        for (table in listOf("tasks", "rewards"))
            db.execSQL("CREATE TRIGGER only_order_$table BEFORE UPDATE OF title ON $table BEGIN SELECT RAISE(ABORT, 'title'); END")
        // A reward was saved as a whole row, by INSERT OR REPLACE.
        db.execSQL("CREATE TRIGGER only_order_insert BEFORE INSERT ON rewards BEGIN SELECT RAISE(ABORT, 'row'); END")
        val vm = newVm()
        vm.persistTaskOrder(listOf("b", "a"))
        vm.persistRewardOrder(listOf("b", "a"))
        waitFor { repo.getAllTasksSync().map { it.id } == listOf("b", "a") }
        waitFor { repo.getAllRewardsSync().map { it.id } == listOf("b", "a") }
    }
}
