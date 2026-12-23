package com.example.saga

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SagaEngineTest {

    private val utc = ZoneId.of("UTC")

    private fun at(day: Int, hour: Int = 12, minute: Int = 0, zone: ZoneId = utc): Long {
        val d = SagaEngine.date(day)
        return LocalDateTime.of(d.year, d.monthValue, d.dayOfMonth, hour, minute).atZone(zone).toInstant().toEpochMilli()
    }

    private var n = 0
    private fun event(day: Int, task: String, kind: String = "complete", direction: Int? = null, hour: Int = 12) =
        EmberEvent("e${n++}", at(day, hour), kind, task, direction)

    private fun run(
        events: List<EmberEvent>,
        existing: List<Credit> = emptyList(),
        start: Int = 20260101,
        paused: Set<Int> = emptySet(),
        pausedNow: Boolean = false,
    ) = SagaEngine.credit(events, existing, start, paused, utc, pausedNow)

    // ---- odds, exact values for 2d6

    @Test fun ways_match_the_36_throws() {
        assertEquals(Triple(21, 12, 3), SagaEngine.ways(7, 0))
        assertEquals(Triple(21, 12, 3), SagaEngine.ways(9, 2))
        assertEquals(Triple(0, 6, 30), SagaEngine.ways(13, 0))
        assertEquals(Triple(26, 9, 1), SagaEngine.ways(11, 5))
        assertEquals(Triple(36, 0, 0), SagaEngine.ways(7, 5))
        assertEquals(Triple(10, 16, 10), SagaEngine.ways(9, 0))
    }

    @Test fun percentages_always_add_up_to_100() {
        for (t in SagaEngine.TARGETS) for (b in 0..5) {
            val o = SagaEngine.odds(t, b)
            assertEquals("target $t bonus $b", 100, o.triumph + o.cost + o.setback)
        }
        assertEquals(Odds(28, 44, 28), SagaEngine.odds(9, 0))
        assertEquals(Odds(100, 0, 0), SagaEngine.odds(7, 5))
    }

    @Test fun tier_edges() {
        assertEquals(Tier.TRIUMPH, SagaEngine.tier(9, 9))
        assertEquals(Tier.COST, SagaEngine.tier(8, 9))
        assertEquals(Tier.COST, SagaEngine.tier(6, 9))
        assertEquals(Tier.SETBACK, SagaEngine.tier(5, 9))
    }

    @Test fun dice_are_fixed_by_the_seed() {
        assertEquals(4 to 1, SagaEngine.dice(0))
        assertEquals(3 to 4, SagaEngine.dice(1))
        assertEquals(1 to 4, SagaEngine.dice(42))
        assertEquals(1 to 4, SagaEngine.dice(-7))
        val faces = (0L until 6000L).map { SagaEngine.dice(it).first }.groupingBy { it }.eachCount()
        assertEquals((1..6).toSet(), faces.keys)
        assertTrue(faces.values.all { it in 850..1150 })
    }

    // ---- virtues, conditions, class

    @Test fun virtues_grow_every_12_credits_and_stop_at_3() {
        val v = SagaEngine.virtues(Virtue.WIT, mapOf(null to 11, "wit" to 1, "might" to 25, "grit" to 100))
        assertEquals(3, v[Virtue.WIT]) // 2 + 12/12
        assertEquals(2, v[Virtue.MIGHT])
        assertEquals(3, v[Virtue.GRIT])
        assertEquals(0, v[Virtue.HEART])
        assertEquals(2, SagaEngine.virtues(Virtue.HEART, emptyMap())[Virtue.HEART])
    }

    @Test fun conditions() {
        val hero = HeroFacts("Mage", mapOf(Virtue.WIT to 2), setOf("fox"), setOf("key"))
        assertTrue(SagaEngine.meets(null, hero))
        assertTrue(SagaEngine.meets(Condition(cls = "Mage", memory = "fox", item = "key", virtue = "wit", min = 2), hero))
        assertEquals(false, SagaEngine.meets(Condition(cls = "Bard"), hero))
        assertEquals(false, SagaEngine.meets(Condition(notMemory = "fox"), hero))
        assertEquals(false, SagaEngine.meets(Condition(virtue = "wit", min = 3), hero))
    }

    @Test fun suggested_class_prefers_the_later_answer_on_a_tie() {
        assertEquals("Mage", SagaEngine.suggestClass(listOf("Mage", "Bard", "Mage")))
        assertEquals("Ranger", SagaEngine.suggestClass(listOf("Mage", "Bard", "Ranger")))
        assertNull(SagaEngine.suggestClass(emptyList()))
    }

    // ---- embers

    @Test fun first_fourth_and_seventh_task_give_one_and_the_day_stops_at_3() {
        val r = run((1..10).map { event(20260110, "t$it", hour = it) })
        assertEquals(listOf(1, 0, 0, 1, 0, 0, 1, 0, 0, 0), r.added.map { it.embers })
    }

    @Test fun only_complete_and_upward_habit_events_count() {
        val d = 20260110
        val events = listOf(
            event(d, "a", "uncomplete"), event(d, "b", "habitTap", -1), event(d, "c", "habitReps", -1),
            event(d, "d", "miss"), event(d, "e", "create"), event(d, "f", "habitTap", 1), event(d, "g", "habitReps", 1),
        )
        assertEquals(listOf("f", "g"), run(events).added.map { it.taskId })
    }

    @Test fun uncomplete_and_redo_adds_nothing_and_takes_nothing() {
        val d = 20260110
        val first = run(listOf(event(d, "a")))
        val again = run(listOf(event(d, "a", "uncomplete", hour = 13), event(d, "a", hour = 14)), first.added)
        assertEquals(1, first.added.sumOf { it.embers })
        assertTrue(again.added.isEmpty())
    }

    @Test fun reading_the_same_log_again_adds_nothing() {
        val events = listOf(event(20260110, "a"), event(20260111, "a"))
        val r = run(events)
        assertEquals(2, r.added.size)
        assertTrue(run(events, r.added).added.isEmpty())
    }

    @Test fun comeback_gives_two_inside_the_cap() {
        val first = run(listOf(event(20260110, "a")))
        assertEquals(1, run(listOf(event(20260111, "a")), first.added).added.single().embers)
        val back = run((1..7).map { event(20260112, "t$it", hour = it) }, first.added)
        assertEquals(listOf(2, 0, 0, 1, 0, 0, 0), back.added.map { it.embers })
        assertEquals(1, back.missedBefore)
    }

    @Test fun paused_days_are_not_missed_days() {
        val first = run(listOf(event(20260110, "a")))
        val r = run(listOf(event(20260113, "a")), first.added, paused = setOf(20260111, 20260112))
        assertEquals(1, r.added.single().embers)
        assertEquals(0, r.missedBefore)
        val now = run(listOf(event(20260113, "a")), first.added, pausedNow = true)
        assertEquals(1, now.added.single().embers)
    }

    @Test fun midnight_and_time_zone_decide_the_day() {
        val late = EmberEvent("x", at(20260110, 23, 59), "complete", "a")
        val early = EmberEvent("y", at(20260111, 0, 1), "complete", "a")
        assertEquals(listOf(20260110, 20260111), run(listOf(late, early)).added.map { it.localDay })
        val tokyo = ZoneId.of("Asia/Tokyo")
        val r = SagaEngine.credit(listOf(late, early), emptyList(), 20260101, emptySet(), tokyo)
        assertEquals(listOf(20260111), r.added.map { it.localDay })
    }

    @Test fun nothing_before_the_start_day() {
        val r = run(listOf(event(20260109, "old"), event(20260110, "new")), start = 20260110)
        assertEquals(listOf("new"), r.added.map { it.taskId })
        assertEquals("the first counted day is no comeback", 1, r.added.single().embers)
    }

    @Test fun linked_virtue_is_recorded_on_the_credit() {
        val r = SagaEngine.credit(listOf(event(20260110, "gym")), emptyList(), 20260101, emptySet(), utc) { "might" }
        assertEquals("might", r.added.single().virtue)
    }

    @Test fun missed_days_stops_counting_once_it_no_longer_matters() {
        assertEquals(0, SagaEngine.missedDays(20260110, 20260111, emptySet()))
        assertEquals(SagaEngine.WELCOME_BACK_AFTER, SagaEngine.missedDays(20200101, SagaEngine.dayStamp(LocalDate.of(2026, 1, 1)), emptySet()))
    }

    // ---- strikes

    private fun done(day: Int, task: String, type: String, streak: Int? = null, value: Double? = null, hour: Int = 12) =
        event(day, task, hour = hour).copy(taskType = type, title = "T $task", streak = streak, value = value)

    private fun plus(day: Int, task: String, value: Double? = null, log: Boolean = false, direction: Int = 1) =
        event(day, task, "habitTap", direction).copy(taskType = "habit", value = value, logOnly = log)

    private fun strike(events: List<EmberEvent>, existing: List<Strike> = emptyList(), vow: String? = null) =
        SagaEngine.strikes(events, existing, 20260110, utc, vow)

    @Test fun each_kind_of_task_strikes_by_its_own_weight() {
        val s = strike(listOf(plus(20260110, "h"), done(20260110, "d", "daily", streak = 6), done(20260110, "t", "todo")))
        assertEquals(mapOf("h" to 1, "d" to 2, "t" to 3), s.associate { it.taskId to it.strikes })
        assertEquals(3, strike(listOf(done(20260110, "d", "daily", streak = 7))).single().strikes)
    }

    @Test fun a_habit_strikes_three_times_a_day_and_minus_or_tally_never() {
        assertEquals(3, strike(List(5) { plus(20260110, "h") }).size)
        assertEquals(4, strike(List(5) { plus(20260110, "h") } + plus(20260111, "h")).size)
        assertTrue(strike(listOf(plus(20260110, "h", direction = -1), plus(20260110, "l", log = true))).isEmpty())
    }

    @Test fun a_neglected_task_strikes_harder_once_a_day_and_the_vow_doubles() {
        assertEquals(listOf(2, 1), strike(listOf(plus(20260110, "h", value = -3.0), plus(20260110, "h", value = -2.0))).map { it.strikes })
        val s = strike(listOf(done(20260110, "d", "daily", streak = 9, value = -0.5)), vow = "d").single()
        assertEquals(8, s.strikes)
        assertEquals(setOf(StrikeNote.STREAK, StrikeNote.NEGLECTED, StrikeNote.VOW), s.notes)
    }

    @Test fun redoing_adds_nothing_and_a_todo_counts_once_ever() {
        val first = strike(listOf(done(20260110, "d", "daily"), done(20260110, "t", "todo")))
        val again = listOf(done(20260110, "d", "daily", hour = 13), done(20260110, "t", "todo", hour = 13), done(20260111, "t", "todo"))
        assertTrue(strike(again, first).isEmpty())
        assertEquals(1, strike(listOf(done(20260111, "d", "daily")), first).size)
    }

    @Test fun strikes_start_on_their_day_and_reading_twice_changes_nothing() {
        val events = listOf(done(20260109, "d", "daily"), done(20260110, "d", "daily"), plus(20260110, "h"))
        val s = strike(events)
        assertEquals(2, s.size)
        assertTrue(strike(events, s).isEmpty())
    }

    @Test fun a_shade_fits_the_usual_pace() {
        assertEquals(15, SagaEngine.shadeHealth(emptyList()))
        fun days(n: Int, perDay: Int) = (0 until n).map { Strike("k$it", 20260101 + it, "t", "t", perDay, 0) }
        assertEquals(12, SagaEngine.shadeHealth(days(5, 1)))
        assertEquals(24, SagaEngine.shadeHealth(days(5, 8)))
        assertEquals(60, SagaEngine.shadeHealth(days(5, 40)))
        assertEquals(12, SagaEngine.carryOver(50, 24))
        assertEquals(0, SagaEngine.carryOver(-3, 24))
    }

    @Test fun the_felling_strike_is_the_one_that_reaches_the_health() {
        val s = listOf("a", "b", "c").mapIndexed { i, t -> Strike(t, 20260101, t, t, 2, i.toLong()) }
        assertEquals("b", SagaEngine.fellingStrike(4, 0, s)?.taskId)
        assertEquals("a", SagaEngine.fellingStrike(4, 2, s)?.taskId)
        assertNull(SagaEngine.fellingStrike(7, 0, s))
    }

    @Test fun next_ember_counts_different_tasks() {
        assertEquals(1, SagaEngine.tasksToNextEmber(0, 0))
        assertEquals(2, SagaEngine.tasksToNextEmber(2, 1))
        assertEquals(3, SagaEngine.tasksToNextEmber(4, 2))
        assertNull(SagaEngine.tasksToNextEmber(5, 3))
    }
}
