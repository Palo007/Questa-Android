package com.example.ui.analytics

import com.example.data.local.entities.TaskEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * CR-KT-006 parity: the chart zero-fill is the PWA's `anFillDays` (Opti 5cab7e9, at 3581f49):
 * from max(window-start day, first event day) to the day of `to`, capped at 3700 days, and only
 * on the "reps per day" and "by week/month" charts. Expected values come from the PWA's real
 * code run under node (`analytics/gen_fill_goldens.js` -> `fill_goldens.json`).
 */
class AnalyticsFillParityTest {
    private val zone = ZoneId.of("Europe/Bratislava")
    private val g: JsonObject by lazy {
        val f = listOf(File("src/test/resources/analytics/fill_goldens.json"), File("app/src/test/resources/analytics/fill_goldens.json")).first { it.isFile }
        Json.parseToJsonElement(f.readText()).jsonObject
    }
    private fun cases() = g.getValue("cases").jsonArray.map { it.jsonObject }
    private fun case(name: String) = cases().first { it.getValue("name").jsonPrimitive.content == name }
    private fun JsonObject.l(k: String) = getValue(k).jsonPrimitive.long
    private fun dayVals(a: JsonArray) = a.map { DayVal(it.jsonObject.l("d"), it.jsonObject.getValue("v").jsonPrimitive.double) }
    private fun labelVals(a: JsonArray) = a.map { LabelVal(it.jsonObject.getValue("label").jsonPrimitive.content, it.jsonObject.getValue("v").jsonPrimitive.double) }
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun `golden file was generated in the PWA's zone with the 3700-day cap`() {
        assertEquals("Europe/Bratislava", g.getValue("tz").jsonPrimitive.content)
        assertEquals(3700, g.getValue("maxDays").jsonPrimitive.int)
        assertEquals(3700, AnalyticsCalc.FILL_MAX_DAYS)
    }

    @Test
    fun `fillDays equals PWA anFillDays for every case`() {
        for (c in cases()) {
            val name = c.getValue("name").jsonPrimitive.content
            val act = AnalyticsCalc.fillDays(dayVals(c.getValue("series").jsonArray), c.l("from"), c.l("to"), zone)
            assertEquals(name, dayVals(c.getValue("fill").jsonArray), act)
        }
    }

    @Test
    fun `breakdown equals PWA anBreakdown (fill days, then bucket) for every case`() {
        for (c in cases()) {
            val name = c.getValue("name").jsonPrimitive.content
            val s = dayVals(c.getValue("series").jsonArray)
            assertEquals("$name week", labelVals(c.getValue("week").jsonArray), AnalyticsCalc.breakdownOf(s, c.l("from"), c.l("to"), "week", zone))
            assertEquals("$name month", labelVals(c.getValue("month").jsonArray), AnalyticsCalc.breakdownOf(s, c.l("from"), c.l("to"), "month", zone))
        }
    }

    @Test
    fun `fill starts at the first event day, not the window start`() {
        val c = case("startsAtFirstEvent_springDst")
        val f = AnalyticsCalc.fillDays(dayVals(c.getValue("series").jsonArray), c.l("from"), c.l("to"), zone)
        assertEquals(day(2026, 3, 20), f.first().d)
        assertEquals(day(2026, 4, 5), f.last().d)
        assertEquals(17, f.size) // 20 Mar .. 5 Apr across the 29 Mar DST change
        assertTrue(day(2026, 3, 29) in f.map { it.d })
    }

    @Test
    fun `empty series stays empty`() {
        assertEquals(emptyList<DayVal>(), AnalyticsCalc.fillDays(emptyList(), day(2026, 9, 1), day(2026, 9, 20), zone))
        assertEquals(emptyList<LabelVal>(), AnalyticsCalc.breakdownOf(emptyList(), day(2026, 9, 1), day(2026, 9, 20), "week", zone))
    }

    @Test
    fun `fill is capped at 3700 days and drops older reps from the breakdown`() {
        val c = case("capAt3700Days")
        val s = dayVals(c.getValue("series").jsonArray)
        val f = AnalyticsCalc.fillDays(s, c.l("from"), c.l("to"), zone)
        assertEquals(3701, f.size)
        assertEquals(2.0, f.sumOf { it.v }, 0.0) // only the 2026-09-19 point is inside the cap
        assertEquals(2.0, AnalyticsCalc.breakdownOf(s, c.l("from"), c.l("to"), "month", zone).sumOf { it.v }, 0.0)
    }

    @Test
    fun `breakdown's first bucket is the first event's week, zero weeks only after it`() {
        val c = case("autumnDst")
        val s = dayVals(c.getValue("series").jsonArray)
        val w = AnalyticsCalc.breakdownOf(s, c.l("from"), c.l("to"), "week", zone)
        // first event Sat 2026-10-24 -> week of Mon 2026-10-19 (window starts 2026-10-01)
        assertEquals(listOf("2026-10-19", "2026-10-26", "2026-11-02"), w.map { it.label })
        assertEquals(listOf(1.0, 2.0, 6.0), w.map { it.v })
    }

    // ---- charts that the PWA leaves sparse --------------------------------------------------------

    private fun ms(y: Int, m: Int, d: Int, h: Int = 12) = LocalDate.of(y, m, d).atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
    private val from = ms(2026, 9, 1, 0)
    private val to = ms(2026, 9, 20, 23)
    private fun task(id: String, created: Long) = TaskEntity(id = id, type = "todo", title = id, createdAt = created, updatedAt = created)
    private val data = AnData(tasks = listOf(task("a", ms(2026, 9, 3)), task("b", ms(2026, 9, 5)), task("c", ms(2026, 9, 5, 18)), task("d", ms(2026, 9, 10))))

    @Test
    fun `custom view line and bar on a day bucket stay sparse like PWA renderView`() {
        val line = AnalyticsCalc.renderView(AnView("v1", "Created", "created", "day", "line"), data, AnPrefs(), from, to, to, zone, Locale.US) as ViewBody.Line
        assertEquals(listOf(day(2026, 9, 3), day(2026, 9, 5), day(2026, 9, 10)), line.chart.series.map { it.d })
        val bar = AnalyticsCalc.renderView(AnView("v1", "Created", "created", "day", "bar"), data, AnPrefs(), from, to, to, zone, Locale.US) as ViewBody.Bars
        assertEquals(listOf("2026-09-03", "2026-09-05", "2026-09-10"), bar.rows.map { it.label })
    }

    @Test
    fun `custom view week bars stay sparse like PWA anBucket`() {
        val v = AnView(id = "v2", name = "Created", source = "created", group = "week", chart = "bar")
        val rows = (AnalyticsCalc.renderView(v, data, AnPrefs(), from, to, to, zone, Locale.US) as ViewBody.Bars).rows
        assertEquals(listOf("2026-08-31", "2026-09-07"), rows.map { it.label })
        assertEquals(listOf(3.0, 1.0), rows.map { it.v })
    }
}
