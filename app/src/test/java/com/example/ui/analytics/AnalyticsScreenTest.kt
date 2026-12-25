package com.example.ui.analytics

import android.app.Application
import android.content.Context
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.RpgRepository
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.sync.SyncDataStore
import com.example.ui.freshMainDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executor

/** WP-8.20 (PX-110): the tab renders Opti's labels, sections and empty states, and the builder opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AnalyticsScreenTest {

    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private lateinit var db: AppDatabase
    private lateinit var repo: RpgRepository
    private lateinit var vm: AnalyticsViewModel
    private var clock = AnalyticsGoldenTest.now

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val same = Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries()
            .setQueryExecutor(same).setTransactionExecutor(same).build()
        repo = RpgRepository(
            db.characterDao(), db.taskDao(), db.rewardDao(), db.eventLogDao(), db.tagDao(), db.deviceDao(),
            db.charHistoryDao(), db.tombstoneDao(), db.customViewDao(), db.snapshotExtrasDao(), db.metricsExtrasDao(),
            SyncDataStore(ctx), hlc = DefaultHlcClock(0L) { }
        )
        runBlocking {
            AnalyticsGoldenTest.tasks.forEach { repo.insertTask(it) }
            AnalyticsGoldenTest.tags.forEach { repo.insertTag(it) }
        }
        vm = AnalyticsViewModel(repo, InMemoryAnPrefsStore(), nowMs = { clock }, zone = { AnalyticsGoldenTest.zone })
    }

    @After
    fun tearDown() {
        vm.viewModelScope.cancel()
        db.close()
        AppBootQuiesce.quiesce()
    }

    @Test
    fun `header, default views, details and the view builder`() {
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithText("📊 Analytics").assertExists()
        listOf("7d", "30d", "90d", "180d", "1y", "All").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithTag("an_range_lbl").assertExists()
        rule.onNodeWithText("📐 Custom views (6/20)").assertExists()
        rule.onNodeWithText("Overview").assertExists()
        rule.onAllNodesWithText("summary").assertCountEquals(2)
        rule.onAllNodesWithText("HABITS").assertCountEquals(1)
        rule.onNodeWithText("Completions / day").performScrollTo()
        rule.onNodeWithText("completed · by day · line").assertExists()
        rule.onNodeWithTag("an_add_view").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("New view").assertExists()
        rule.onNodeWithText("Preview").assertExists()
        rule.onNodeWithText("Reps metric").assertExists()
    }

    @Test
    fun `full activity detail opens with Opti's sections`() {
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(1)
        rule.onNodeWithTag("an_details").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Kliky — totals over time").assertExists()
        rule.onNodeWithText("+ add").assertExists()
        rule.onNodeWithText("Streak leaderboard").performScrollTo()
        rule.onNodeWithText("🔥 10").assertExists()
        rule.onNodeWithText("Recently created").performScrollTo().assertExists()
        check(rule.onAllNodesWithText("Activity heatmap").fetchSemanticsNodes().isNotEmpty())
        check(rule.onAllNodesWithTag("an_heat").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `the feed is gone and the activity link passes the analytics window`() {
        var got: com.example.ui.activity.ActivityRange? = null
        rule.setContent { AnalyticsScreen(vm, onSeeActivity = { got = it }) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_event_details").assertDoesNotExist()
        rule.onNodeWithTag("an_list").performScrollToIndex(2)
        rule.onNodeWithText("See activity for this period →").assertExists()
        rule.onNodeWithTag("an_see_activity").performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(vm.window(noFloor = true).first, got?.fromMs)
        // the window ends now: the end stays open so later events show (review MAJOR-1)
        org.junit.Assert.assertEquals(null, got?.toMs)
    }

    @Test
    fun `the activity link on All opens the All range`() {
        var got: com.example.ui.activity.ActivityRange? = null
        rule.setContent { AnalyticsScreen(vm, onSeeActivity = { got = it }) }
        rule.waitUntil(10_000) { vm.data.value.loaded } // before that selectSnap does nothing
        vm.selectSnap("all")
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(2)
        rule.onNodeWithTag("an_see_activity").performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(com.example.ui.activity.ActivityRange(), got)
    }

    /** Taps down the right edge until the tip of the last point shows (its height depends on the data). */
    private fun pinLast(tag: String, tipText: String) {
        for (i in 0..20) {
            rule.onNodeWithTag(tag).performTouchInput { click(Offset(right, top + (height - 1f) * i / 20f)) }
            rule.waitForIdle()
            if (rule.onAllNodesWithText(tipText, substring = true).fetchSemanticsNodes().isNotEmpty()) return
        }
        throw AssertionError("no tip on $tag")
    }

    @Test
    fun `a pinned tip goes away when the line gets fewer points`() {
        fun chart(n: Int) = SeriesChart(List(n) { DayVal(it.toLong(), 1.0) }, false, "#50b5e9", 80, List(n) { "tip $it." })
        var c by mutableStateOf(chart(90))
        rule.setContent { Box(Modifier.width(300.dp)) { SparkChart(c) } }
        pinLast("an_spark", "tip 89.")
        c = chart(8)
        rule.waitForIdle()
        rule.onAllNodesWithText("tip ", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a pinned tip goes away when the bars get fewer`() {
        var n by mutableStateOf(90)
        rule.setContent { Box(Modifier.width(300.dp)) { BarsChart(List(n) { "bar $it." }, List(n) { 1.0 }) } }
        pinLast("an_bars", "bar 89.")
        n = 8
        rule.waitForIdle()
        rule.onAllNodesWithText("bar ", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a bar that does not count reps does not say reps`() {
        rule.setContent { Box(Modifier.width(300.dp)) { BarsChart(listOf("bar 0."), listOf(1.0), unit = "") } }
        pinLast("an_bars", "bar 0.")
        rule.onAllNodesWithText("reps", substring = true).assertCountEquals(0)
    }

    @Test
    fun `the note says what Updated means`() {
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(1)
        rule.onNodeWithTag("an_details").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("you last used or edited the item then (a tap or a tick counts too)", substring = true).assertExists()
    }

    @Test
    fun `new data in the middle of a slider drag does not lose the commit`() {
        val now = AnalyticsGoldenTest.now
        var geom by mutableStateOf(AnalyticsCalc.SliderGeom(now - 100 * AnalyticsCalc.DAY, now, now))
        var range by mutableStateOf(0..50)
        var commits = 0
        rule.setContent { Box(Modifier.width(300.dp)) { RangeSlider(range, geom, { range = it }, { commits++ }, Modifier.width(300.dp)) } }
        // the left handle is in the middle; the touch slop is 16 dp, the handle is caught within 24 dp
        rule.onNodeWithTag("an_slider").performTouchInput { down(center); moveBy(Offset(-20.dp.toPx(), 0f)); moveBy(Offset(-20.dp.toPx(), 0f)) }
        rule.waitForIdle()
        geom = geom.copy(now = now + 1000, mx = now + 1000)
        rule.waitForIdle()
        rule.onNodeWithTag("an_slider").performTouchInput { moveBy(Offset(-20.dp.toPx(), 0f)); up() }
        rule.waitForIdle()
        assertEquals(1, commits)
        check(range.last > 50) { "the left handle moved: $range" }
    }

    @Test
    fun `a long view name leaves the edit button in place`() {
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitUntil(10_000) { vm.data.value.loaded }
        rule.runOnUiThread { vm.saveView(ViewDraft(name = "x".repeat(80))) }
        rule.waitUntil(10_000) { rule.waitForIdle(); vm.data.value.views.size == 7 } // the write needs the main looper
        rule.waitForIdle()
        rule.onAllNodesWithText("edit")[6].performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(10.dp).performClick()
        rule.waitForIdle()
        assertEquals("x".repeat(80), vm.viewDraft.value?.name)
    }

    @Test
    fun `Back in the metric editor goes back to the view builder`() {
        vm.viewDraft.value = ViewDraft(name = "My view")
        vm.builderMetric.value = MetricDraft(name = "Half")
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_metric_editor").assertExists()
        rule.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertNull(vm.builderMetric.value)
        assertEquals("My view", vm.viewDraft.value?.name)
        rule.onNodeWithTag("an_view_name").assertIsDisplayed()
    }

    @Test
    fun `a half typed metric is still there after a change of the tab`() {
        var open by mutableStateOf(true)
        rule.setContent { if (open) AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(1)
        rule.onNodeWithTag("an_details").performClick()
        rule.onNodeWithText("+ add").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("an_metric_name").performScrollTo().performTextInput("Half")
        rule.waitForIdle()
        open = false
        rule.waitForIdle()
        open = true
        rule.waitForIdle()
        assertNotNull(vm.inlineMetric.value)
        assertEquals("Half", vm.inlineMetric.value?.name)
    }

    @Test
    fun `the first metric is lit when the active one is gone`() {
        vm.viewModelScope.cancel()
        vm = AnalyticsViewModel(repo, InMemoryAnPrefsStore(AnPrefs(activeMetric = "gone")), nowMs = { clock }, zone = { AnalyticsGoldenTest.zone })
        rule.setContent { AnalyticsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(1)
        rule.onNodeWithTag("an_details").performClick()
        rule.waitForIdle()
        rule.onNode(hasText("Kliky") and isSelected()).assertExists()
    }

    @Test
    fun `coming back on the next day renews the range`() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { AnalyticsScreen(vm) } }
        rule.waitForIdle()
        fun label(ms: Long) = "→ " + AnalyticsCalc.fmtDate(ms, AnalyticsGoldenTest.zone)
        rule.onNodeWithText(label(clock), substring = true).assertExists()
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        clock += AnalyticsCalc.DAY
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        rule.onNodeWithText(label(clock), substring = true).assertExists()
    }

    @Test
    fun `the end of the page stays in place when the phone takes its bottom bar away for a moment`() {
        var height by mutableStateOf(800)
        rule.setContent { Box(Modifier.requiredSize(400.dp, height.dp)) { AnalyticsScreen(vm) } }
        rule.waitUntil(10_000) { vm.data.value.loaded }
        rule.waitForIdle()
        rule.onNodeWithTag("an_list").performScrollToIndex(2)
        fun place() = rule.runOnIdle { }.let {
            rule.onNodeWithTag("an_see_activity").fetchSemanticsNode().positionInRoot.y - rule.onNodeWithTag("an_list").fetchSemanticsNode().positionInRoot.y
        }
        val end = place()
        height = 847 // HyperOS does this when it changes between light and dark mode
        assertTrue(place() > end)
        height = 800
        assertEquals(end, place(), 0.5f)
    }
}
