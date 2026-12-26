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
    val taskType: String? = null,
    val title: String? = null,
    val streak: Int? = null,
    /** The task's value AFTER the event: below 0 = still in the red, so long neglected. */
    val value: Double? = null,
    /** A tally-only habit: no strikes. */
    val logOnly: Boolean = false,
    /** A daily confirmed the morning after: it strikes for the day before. */
    val late: Boolean = false,
)

/** Why a strike is stronger than the plain one. */
enum class StrikeNote(val id: String, val label: String) {
    STREAK("streak", "7-day streak"),
    NEGLECTED("neglected", "long avoided"),
    VOW("vow", "your chosen task, doubled");

    companion object {
        fun of(id: String): StrikeNote? = entries.firstOrNull { it.id == id }
    }
}

/** What one task event did to a Shade. */
data class Strike(
    val eventKey: String,
    val localDay: Int,
    val taskId: String,
    val title: String,
    val strikes: Int,
    val at: Long,
    val todo: Boolean = false,
    val notes: Set<StrikeNote> = emptySet(),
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

    const val HABIT_STRIKES = 1
    const val HABIT_TAPS_A_DAY = 3
    const val DAILY_STRIKES = 2
    const val TODO_STRIKES = 3
    const val FULL_LANTERN_STRIKES = 3
    const val STREAK_DAYS = 7
    const val ALLY_BONUS = 1

    /** The n-th different task of a day that brings a road find. */
    const val FIND_AT = 3

    /** Task counts of a day that may give an ember. */
    private val EMBER_AT = listOf(1, 4, 7)

    /** A Shade takes this many of the user's usual days. */
    private const val SHADE_DAYS = 3
    private val SHADE_HEALTH = 12..60
    private const val SHADE_HEALTH_NEW = 15
    const val PACE_DAYS = 14

    // ------------------------------------------------------------ dice

    /** Two dice from a stored seed (SplitMix64), the same on every device and Kotlin version. */
    fun dice(seed: Long): Pair<Int, Int> {
        var state = seed
        fun next(): Long {
            state += -0x61c8864680b583ebL
            return mix(state)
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

    /** The last step of SplitMix64: spreads every bit over the whole number. */
    fun mix(value: Long): Long {
        var z = value
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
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

    /** [leans] as in the choices: a virtue stands for the class [book] has for it. */
    fun suggestClass(book: SagaBook, leans: List<String>): String? = suggestClass(
        leans.mapNotNull { lean -> if (Virtue.of(lean) == null) lean else book.classes.firstOrNull { it.virtue == lean }?.id },
    )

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

    /** How many more different tasks until the next ember today; null = no more today. */
    fun tasksToNextEmber(tasksToday: Int, embersToday: Int): Int? =
        if (embersToday >= DAILY_CAP) null else EMBER_AT.firstOrNull { it > tasksToday }?.minus(tasksToday)

    // ------------------------------------------------------------ strikes

    /**
     * Turns events into new strikes. Idempotent: a known event adds nothing, so the whole log can
     * be read again. A habit counts for its first [HABIT_TAPS_A_DAY] taps a day, a daily once a
     * day, a to-do once ever; undoing and redoing adds nothing. [vow] = the task that counts double.
     */
    fun strikes(
        events: List<EmberEvent>,
        existing: List<Strike>,
        fromDay: Int,
        zone: ZoneId,
        vow: String? = null,
    ): List<Strike> {
        val keys = existing.mapTo(HashSet()) { it.eventKey }
        val perDay = HashMap<Pair<Int, String>, Int>()
        val todosDone = HashSet<String>()
        existing.forEach {
            perDay.merge(it.localDay to it.taskId, 1, Int::plus)
            if (it.todo) todosDone += it.taskId
        }
        val added = mutableListOf<Strike>()
        for (e in events.sortedBy { it.timestamp }) {
            if (!counts(e) || e.logOnly || e.key in keys) continue
            val booked = dayOf(e.timestamp, zone)
            val day = if (e.late) dayStamp(date(booked).minusDays(1)) else booked
            if (day < fromDay) continue
            val taskId = e.taskId!!
            val before = perDay[day to taskId] ?: 0
            val habit = e.kind != "complete"
            val todo = !habit && e.taskType == "todo"
            if (before >= (if (habit) HABIT_TAPS_A_DAY else 1) || (todo && !todosDone.add(taskId))) continue

            val notes = LinkedHashSet<StrikeNote>()
            var n = when {
                habit -> HABIT_STRIKES
                todo -> TODO_STRIKES
                else -> DAILY_STRIKES
            }
            if (!habit && !todo && (e.streak ?: 0) >= STREAK_DAYS) {
                n++
                notes += StrikeNote.STREAK
            }
            if (before == 0 && (e.value ?: 0.0) < 0) {
                n++
                notes += StrikeNote.NEGLECTED
            }
            if (taskId == vow) {
                n *= 2
                notes += StrikeNote.VOW
            }
            perDay[day to taskId] = before + 1
            keys += e.key
            added += Strike(e.key, day, taskId, e.title?.ifBlank { null } ?: "A task", n, e.timestamp, todo, notes)
        }
        return added
    }

    /** The health of a new Shade: [SHADE_DAYS] usual days, from the active days in [history]. */
    fun shadeHealth(history: List<Strike>): Int {
        if (history.isEmpty()) return SHADE_HEALTH_NEW
        val days = history.map { it.localDay }.toSet().size
        return Math.round(history.sumOf { it.strikes } * SHADE_DAYS / days.toFloat()).coerceIn(SHADE_HEALTH)
    }

    /** Strikes left over from the last Shade help against the next, for up to half its health. */
    fun carryOver(excess: Int, health: Int): Int = excess.coerceIn(0, health / 2)

    /** The strike that felled the Shade, or null while it stands. */
    fun fellingStrike(health: Int, carried: Int, strikes: List<Strike>): Strike? {
        var sum = carried
        return strikes.firstOrNull { sum += it.strikes; sum >= health }
    }
}
