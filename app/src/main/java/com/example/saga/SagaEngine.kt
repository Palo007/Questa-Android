package com.example.saga

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The rules of The Lantern Road. Pure Kotlin, like [com.example.data.RpgEngine]: no clock, no
 * Android, no database. Nothing here ever changes XP, gold, HP or a task.
 */

enum class Virtue(val id: String, val label: String) {
    MIGHT("might", "Might"),
    WIT("wit", "Wit"),
    GRIT("grit", "Grit"),
    HEART("heart", "Heart");

    companion object {
        fun of(id: String?): Virtue? = entries.firstOrNull { it.id == id }
    }
}

enum class Tier(val id: String, val label: String) {
    TRIUMPH("triumph", "Triumph"),
    COST("cost", "At a cost"),
    SETBACK("setback", "Setback");

    companion object {
        fun of(id: String?): Tier? = entries.firstOrNull { it.id == id }
    }
}

/** Chances in percent; the three always add up to 100. */
data class Odds(val triumph: Int, val cost: Int, val setback: Int)

/** What the conditions can see of the hero. */
data class HeroFacts(
    val cls: String? = null,
    val virtues: Map<Virtue, Int> = emptyMap(),
    val memories: Set<String> = emptySet(),
    val items: Set<String> = emptySet(),
)

/** A task event that may earn an ember. [key] identifies the event itself (its uid). */
data class EmberEvent(
    val key: String,
    val timestamp: Long,
    val kind: String,
    val taskId: String?,
    val direction: Int? = null,
)

/**
 * One task counted on one local day (`yyyymmdd`). Unique per (localDay, taskId).
 * [virtue] = what the task's linked tag feeds, null = the class virtue.
 */
data class Credit(
    val localDay: Int,
    val taskId: String,
    val eventKey: String,
    val embers: Int,
    val virtue: String? = null,
)

object SagaEngine {
    val TARGETS = listOf(7, 9, 11, 13)
    const val SKILL_BONUS = 2
    const val VIRTUE_MAX = 3
    const val CREDITS_PER_VIRTUE_POINT = 12
    const val CLASS_START = 2
    const val DAILY_CAP = 3
    const val GIFT_EMBERS = 1

    /** A gap of this many missed days opens the welcome-back scene. */
    const val WELCOME_BACK_AFTER = 3

    // ------------------------------------------------------------ dice

    /** Two dice from a stored seed (SplitMix64), the same on every device and Kotlin version. */
    fun dice(seed: Long): Pair<Int, Int> {
        var state = seed
        fun next(): Long {
            state += -0x61c8864680b583ebL
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
        fun die(): Int {
            // Reject the top of the range so all six faces are equally likely.
            while (true) {
                val v = next() ushr 1
                val limit = Long.MAX_VALUE - Long.MAX_VALUE % 6
                if (v < limit) return (v % 6).toInt() + 1
            }
        }
        return die() to die()
    }

    /** Reach the target = triumph; miss by 1 to 3 = at a cost; miss by more = setback. */
    fun tier(total: Int, target: Int): Tier = when {
        total >= target -> Tier.TRIUMPH
        target - total <= 3 -> Tier.COST
        else -> Tier.SETBACK
    }

    /** Ways out of 36 for triumph, cost and setback. */
    fun ways(target: Int, bonus: Int): Triple<Int, Int, Int> {
        var t = 0
        var c = 0
        var s = 0
        for (a in 1..6) for (b in 1..6) when (tier(a + b + bonus, target)) {
            Tier.TRIUMPH -> t++
            Tier.COST -> c++
            Tier.SETBACK -> s++
        }
        return Triple(t, c, s)
    }

    /** [ways] as whole percentages, rounded so that they add up to 100. */
    fun odds(target: Int, bonus: Int): Odds {
        val w = ways(target, bonus).toList()
        val floor = w.map { it * 100 / 36 }.toMutableList()
        val byRemainder = w.indices.sortedByDescending { w[it] * 100 % 36 }
        for (i in 0 until 100 - floor.sum()) floor[byRemainder[i]] = floor[byRemainder[i]] + 1
        return Odds(floor[0], floor[1], floor[2])
    }

    // ------------------------------------------------------------ hero

    /**
     * Virtue values 0..3. [credited] = how many credits fed each virtue id; the key null holds
     * the credits of tasks with no linked tag, which feed the class virtue.
     */
    fun virtues(classVirtue: Virtue?, credited: Map<String?, Int>): Map<Virtue, Int> =
        Virtue.entries.associateWith { v ->
            val own = v == classVirtue
            val count = (credited[v.id] ?: 0) + if (own) credited[null] ?: 0 else 0
            val start = if (own) CLASS_START else 0
            minOf(VIRTUE_MAX, start + count / CREDITS_PER_VIRTUE_POINT)
        }

    fun meets(c: Condition?, hero: HeroFacts): Boolean {
        if (c == null) return true
        if (c.cls != null && c.cls != hero.cls) return false
        if (c.memory != null && c.memory !in hero.memories) return false
        if (c.notMemory != null && c.notMemory in hero.memories) return false
        if (c.item != null && c.item !in hero.items) return false
        val v = Virtue.of(c.virtue)
        if (v != null && (hero.virtues[v] ?: 0) < c.min) return false
        return true
    }

    /** The class the prologue answers speak for most; a tie goes to the later answer. */
    fun suggestClass(leans: List<String>): String? {
        val counts = leans.groupingBy { it }.eachCount()
        val best = counts.values.maxOrNull() ?: return null
        return leans.last { counts[it] == best }
    }

    // ------------------------------------------------------------ story order

    /** The scene really played at road position [id]: its stand-in when the condition fails. */
    fun resolve(book: SagaBook, id: String, hero: HeroFacts): Scene? {
        val s = book.scene(id) ?: return null
        return if (meets(s.requires, hero)) s else s.otherwise?.let(book::scene)
    }

    // ------------------------------------------------------------ embers

    fun dayOf(timestamp: Long, zone: ZoneId): Int = dayStamp(Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate())

    fun dayStamp(d: LocalDate): Int = d.year * 10_000 + d.monthValue * 100 + d.dayOfMonth

    fun date(stamp: Int): LocalDate = LocalDate.of(stamp / 10_000, stamp / 100 % 100, stamp % 100)

    fun counts(e: EmberEvent): Boolean = !e.taskId.isNullOrEmpty() && when (e.kind) {
        "complete" -> true
        "habitTap", "habitReps" -> e.direction == 1
        else -> false
    }

    /** Days strictly between two active days that were neither active nor paused. */
    fun missedDays(previous: Int, day: Int, paused: Set<Int>): Int {
        var d = date(previous).plusDays(1)
        val end = date(day)
        var missed = 0
        // Counting past WELCOME_BACK_AFTER changes nothing, so a long absence stays cheap.
        while (d.isBefore(end) && missed < WELCOME_BACK_AFTER) {
            if (dayStamp(d) !in paused) missed++
            d = d.plusDays(1)
        }
        return missed
    }

    /** New credits, and the longest run of missed days that one of them ended. */
    data class CreditResult(val added: List<Credit>, val missedBefore: Int)

    /**
     * Turns events into new credits. Idempotent: a known event or a known (day, task) adds
     * nothing, so the whole log can be read again. Days before [startDay] give nothing.
     * [pausedNow] = the app is paused, so today's gap is not counted against anyone.
     * The n-th task of a day gives: 1st 1 ember (2 after a missed day), 4th +1, 7th +1, cap 3.
     */
    fun credit(
        events: List<EmberEvent>,
        existing: List<Credit>,
        startDay: Int,
        pausedDays: Set<Int>,
        zone: ZoneId,
        pausedNow: Boolean = false,
        virtueOf: (taskId: String) -> String? = { null },
    ): CreditResult {
        val keys = existing.mapTo(HashSet()) { it.eventKey }
        val byDay = HashMap<Int, MutableList<Credit>>()
        existing.forEach { byDay.getOrPut(it.localDay) { mutableListOf() }.add(it) }
        val added = mutableListOf<Credit>()
        var longestMiss = 0
        for (e in events.sortedBy { it.timestamp }) {
            if (!counts(e) || e.key in keys) continue
            val day = dayOf(e.timestamp, zone)
            if (day < startDay) continue
            val today = byDay.getOrPut(day) { mutableListOf() }
            val taskId = e.taskId!!
            if (today.any { it.taskId == taskId }) continue
            var embers = 0
            when (today.size + 1) {
                1 -> {
                    val previous = byDay.keys.filter { it < day && byDay.getValue(it).isNotEmpty() }.maxOrNull()
                    val missed = if (previous == null || pausedNow) 0 else missedDays(previous, day, pausedDays)
                    // A late event from another device is no return: a later day was already active.
                    val returned = byDay.none { (d, credits) -> d > day && credits.isNotEmpty() }
                    if (returned) longestMiss = maxOf(longestMiss, missed)
                    embers = if (missed > 0) 2 else 1
                }
                4, 7 -> embers = 1
            }
            val room = DAILY_CAP - today.sumOf { it.embers }
            val c = Credit(day, taskId, e.key, embers.coerceIn(0, maxOf(0, room)), virtueOf(taskId))
            today.add(c)
            added.add(c)
            keys.add(e.key)
        }
        return CreditResult(added, longestMiss)
    }
}
