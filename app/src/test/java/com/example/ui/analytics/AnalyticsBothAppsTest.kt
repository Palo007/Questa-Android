package com.example.ui.analytics

import com.example.data.RpgRepository
import com.example.data.local.entities.SyncPrefsEntity
import com.example.data.sync.SerializationEngine
import com.example.data.sync.SyncDataStore
import com.example.ui.analytics.AnalyticsGoldenTest.Companion.s
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/**
 * Numbers that this app and the web app must show alike. The test data (analytics/both-apps.json)
 * is the same file as the web app's tests/fixtures/analytics-both-apps.json
 * (tests/analytics-both-apps.test.js).
 */
class AnalyticsBothAppsTest {
    private val fx: JsonObject = Json.parseToJsonElement(
        listOf("src/test/resources/analytics/both-apps.json", "app/src/test/resources/analytics/both-apps.json").map(::File).first { it.isFile }.readText()
    ).jsonObject
    private val want = fx.getValue("expected").jsonObject
    private val zone = ZoneId.of(fx.s("tz")!!)
    private val now = fx.getValue("now").jsonPrimitive.long
    private val from = fx.getValue("from").jsonPrimitive.long
    private val to = fx.getValue("to").jsonPrimitive.long
    private val tasks = fx.getValue("tasks").jsonArray.map { SerializationEngine.parseTaskEntity(it.jsonObject) }
    private val data = AnData(
        tasks = tasks,
        tags = fx.getValue("tags").jsonArray.map { SerializationEngine.parseTagEntity(it.jsonObject) },
        metrics = fx.getValue("metrics").jsonArray.map { AnalyticsCalc.parseMetric(it.jsonObject) },
        events = AnalyticsCalc.allEvents(tasks),
        pausedDays = fx.getValue("pausedDays").jsonArray.map { it.jsonPrimitive.int },
    )
    private val push = data.metrics.first { it.id == "push" }

    private fun day(ms: Long) = AnalyticsCalc.fmtDate(ms, zone)
    private fun pairs(a: JsonArray) = a.map { r -> r.jsonArray[0].jsonPrimitive.content to r.jsonArray[1].jsonPrimitive.double }

    @Test
    fun `range - 0 days back is a choice, only null means 90`() {
        want.getValue("windows").jsonArray.map { it.jsonObject }.forEach { w ->
            val p = AnPrefs(fromOff = w.getValue("fromOff").jsonPrimitive.intOrNull, toOff = w.getValue("toOff").jsonPrimitive.int, snap = null)
            assertEquals("fromOff ${p.fromOff}", w.getValue("from").jsonPrimitive.long to w.getValue("to").jsonPrimitive.long,
                AnalyticsCalc.window(p, 0L, now, noFloor = true))
        }
    }

    @Test
    fun `activity days - also days with reps from the rep sheet, not a mere correction`() {
        val days = want.getValue("activityDays").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(days, AnalyticsCalc.activitySeries(data.events, push, from, to, zone).map(::day))
        val m = AnalyticsCalc.milestones(data.events, push, now, zone)
        assertEquals(days.size, m.activityDays)
        assertEquals(want.getValue("repDays").jsonPrimitive.int, m.repDays)
    }

    @Test
    fun `heatmap - reps without taps weigh 1`() {
        assertEquals(want.getValue("intensity").jsonObject.mapValues { it.value.jsonPrimitive.double },
            AnalyticsCalc.intensity(data.events, from, to, zone).mapKeys { day(it.key) })
    }

    @Test
    fun `adherence - a day that was not due is not missed`() {
        assertEquals(
            want.getValue("adherence").jsonArray.map { r -> Triple(r.jsonArray[0].jsonPrimitive.content, r.jsonArray[1].jsonPrimitive.int, r.jsonArray[2].jsonPrimitive.int) },
            AnalyticsCalc.adherence(data.events, from, to, zone).map { Triple(day(it.d), it.done, it.tot) })
    }

    @Test
    fun `views - reps, metric, deleted tags, streaks and open items`() {
        want.getValue("views").jsonArray.map { it.jsonObject }.forEach { o ->
            val v = AnView("v", "v", o.s("source")!!, o.s("group")!!, "bar", metricId = o.s("metricId"))
            val b = if (v.source in listOf("incomplete", "streaks", "tagcount")) AnalyticsCalc.snapshotHistoryBucket(v, data, from, to, now, zone)
                else AnalyticsCalc.bucket(AnalyticsCalc.sourceEvents(v, data, AnPrefs()), v.group, from, to, data.tags, zone)
            val got = when (b) {
                is AnBucket.Day -> b.series.map { day(it.d) to it.v }
                is AnBucket.Cat -> b.rows.map { it.label to it.v }
            }
            assertEquals("${v.source} by ${v.group}", pairs(o.getValue("rows").jsonArray), got)
        }
    }

    @Test
    fun `a bar says reps only when it counts reps and has the color of its tag`() {
        fun bars(source: String, group: String) =
            AnalyticsCalc.renderView(AnView("v", "v", source, group, "bar"), data, AnPrefs(), from, to, now, zone) as ViewBody.Bars
        assertEquals("reps", bars("reps", "tag").unit)
        assertEquals("reps", bars("metric", "day").unit)
        listOf("completed", "created", "streaks", "tagcount").forEach { assertEquals(it, "", bars(it, "day").unit) }
        assertEquals("📊 a\n3", AnalyticsCalc.barTip("a", 3.0, java.util.Locale.US, ""))
        val colors = bars("reps", "tag").rows.map { it.color }
        assertEquals(cssColor("#48b677"), barColor(colors, 0, cssColor("var(--accent)")))
        assertEquals(cssColor("var(--accent)"), barColor(emptyList(), 0, cssColor("var(--accent)")))
    }
}

/** The view model hands the paused days to the calculations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AnalyticsPausedDaysTest : AnalyticsVmTestBase() {
    @Test
    fun `the paused days reach the analytics data`() = runBlocking {
        repo = RpgRepository(
            db.characterDao(), db.taskDao(), db.rewardDao(), db.eventLogDao(), db.tagDao(), db.deviceDao(),
            db.charHistoryDao(), db.tombstoneDao(), db.customViewDao(), db.snapshotExtrasDao(), db.metricsExtrasDao(),
            SyncDataStore(ApplicationProvider.getApplicationContext()), database = db, hlc = hlc,
        )
        repo.writeSyncPrefs(SyncPrefsEntity(paused = false, pausedDays = listOf(20260919), pausedAt = null, extraJson = null))
        val d = withTimeout(10_000) { newVm().data.first { it.loaded } }
        assertEquals(listOf(20260919), d.pausedDays)
    }
}
