package com.example.saga.shared

import com.example.saga.EmberEvent
import com.example.saga.SagaBook
import com.example.saga.SagaEngine
import com.example.saga.Strike
import java.time.ZoneId

/** Turns task events into days, strikes and finds. Pure: the clock and chance come in [CountContext]. */

data class LanternStage(val number: Long, val scenes: List<String>, val shade: Boolean)

class CountContext(
    val events: List<EmberEvent>,
    /** Events of the [SagaEngine.PACE_DAYS] days before today. */
    val history: List<EmberEvent>,
    val now: Long,
    /** The device's zone, used when the game's is unknown. */
    val zone: ZoneId,
    val pausedDays: Set<Int>,
    val pausedNow: Boolean,
    /** See [virtueFor]; "" = none. */
    val virtueOf: (taskId: String) -> String,
    /** From the book of the game's active story; null = no active story, or no book on this device. */
    val stages: List<LanternStage>?,
    /** Find ids in book order, null like [stages]. */
    val finds: List<String>?,
    val random: () -> Long,
    /** When all dailies due today were done, or null. */
    val fullLantern: Long?,
    val fitShade: Boolean,
)

data class CountReport(
    val embers: Int,
    val strikes: Long,
    val fell: Boolean,
    val find: Boolean,
    val fullLantern: Boolean,
    val newestAt: Long,
)

data class CountResult(val game: LanternGame, val report: CountReport)

private const val FULL_LANTERN_TITLE = "Every daily of the day"
private const val NO_TITLE = "A task"

/** The virtue of the task's own link, else of the first of its tags that has one. */
fun virtueFor(game: LanternGame, taskId: String, tagIds: List<String>): String {
    val own = game.taskLinks.firstOrNull { it.key == taskId }?.virtue.orEmpty()
    if (own.isNotEmpty()) return own
    return tagIds.firstNotNullOfOrNull { tag -> game.links.firstOrNull { it.key == tag && it.virtue.isNotEmpty() }?.virtue }.orEmpty()
}

// ------------------------------------------------------------ playing

/** [id] = its name in the shared test files. */
enum class CanPlay(val id: String) { OK("ok"), OFF("off"), NO_FILES("noFiles"), UPDATE("update") }

/** [book] and its [content] number are those of the pack on this device; no book = no files. */
fun canPlay(game: LanternGame, pack: String, book: SagaBook?, content: Long): CanPlay {
    val row = game.pack(pack)
    if (row == null || !row.on) return CanPlay.OFF
    // On without a story: the install of its files gives it one.
    val story = row.story
    if (book == null || story == null) return CanPlay.NO_FILES
    val known = content >= story.content && story.walked <= book.road.size &&
        (story.open == null || book.scene(story.open.scene) != null)
    return if (known) CanPlay.OK else CanPlay.UPDATE
}

// ------------------------------------------------------------ embers

fun embersOf(day: LanternDay): Int {
    val n = day.tasks.size
    if (n == 0) return 0
    var embers = 1
    if (n >= 4) embers++
    if (n >= 7) embers++
    if (day.back) embers++
    return minOf(embers, SagaEngine.DAILY_CAP)
}

private fun countedDays(game: LanternGame): List<LanternDay> = game.days.filter { it.day >= game.startDay }

fun earned(game: LanternGame): Int = SagaEngine.GIFT_EMBERS + countedDays(game).sumOf { embersOf(it) }

fun balance(game: LanternGame): Long = maxOf(0L, earned(game) - spent(game))

/** Number of tasks per virtue; "" = the class virtue. */
fun virtueCounts(game: LanternGame): Map<String, Int> =
    countedDays(game).flatMap { it.tasks }.groupingBy { it.second }.eachCount()

// ------------------------------------------------------------ count

/** What the strikes of one count hit: a Shade of the active story, or nothing. */
private class Aim(val target: String, val run: Long, val vow: String?)

/** Hits of this run count for no story, so a later install does not get old strikes. */
private const val DEAD_RUN = -1L

/** Only the active story takes strikes and finds; days and embers count always. */
fun count(game: LanternGame, ctx: CountContext): CountResult {
    val zone = lanternZone(game.zone, ctx.zone)
    val events = prepared(ctx.events)
    val days = countDays(game, events, ctx, zone)

    val pack = game.activePack()
    val story = pack?.story
    val shade = if (pack == null || story == null) null else currentShade(game, pack.id, story, ctx, zone)
    val stage = shade?.stage ?: 0L
    val aim = if (pack == null || story == null) Aim("0", DEAD_RUN, null) else Aim(ref(pack.id, stage), story.run, shade?.vow?.first)

    val struck = newStrikes(events.filter { it.timestamp >= game.strikeFrom && !it.logOnly }, game.strikes, aim, zone)
    var rows = struck.rows
    var added = struck.added

    val lantern = fullLantern(game, ctx.fullLantern, rows, zone)
    if (lantern != null) {
        rows = rows.filter { it.day != lantern.localDay || it.task != "" } +
            LanternRow(lantern.localDay, "", listOf(LanternHit(lantern.strikes.toLong(), aim.target, aim.run)))
        added = added + lantern
    }

    var fell = false
    var finds = emptyList<Pair<Int, String>>()
    var counted = game.copy(days = days.days, strikes = rows)
    if (pack != null && story != null) {
        var shades = story.shades
        if (shade != null) shades = shades.filter { it.stage != shade.stage } + shade
        counted = counted.withPack(pack.copy(story = story.copy(shades = shades)))
        if (shade != null && shade.fellBy == null) {
            val total = damage(counted, pack.id, stage)
            if (total >= shade.health) {
                val title = fellingTitle(shade, total, added, rows, aim, events)
                shades = shades.map { if (it.stage == stage) it.copy(fellBy = title) else it }
                fell = true
            }
        }
        finds = newFinds(game, pack, days.days, ctx, zone)
        val played = story.copy(shades = shades, welcome = story.welcome || days.welcome)
        counted = counted.withPack(pack.copy(finds = pack.finds + finds, story = played))
    }

    counted = counted.sorted()
    val result = if (same(game, counted)) game else counted.copy(saved = ctx.now)
    val report = CountReport(
        embers = earned(counted) - earned(game),
        strikes = added.sumOf { it.strikes.toLong() },
        fell = fell,
        find = finds.isNotEmpty(),
        fullLantern = lantern != null,
        newestAt = maxOf(days.newestAt, struck.newestAt),
    )
    return CountResult(result, report)
}

/** The events that count, in a fixed order; copies of one event are one. */
private fun prepared(events: List<EmberEvent>): List<EmberEvent> = events
    .filter {
        !it.taskId.isNullOrEmpty() &&
            (it.kind == "complete" || ((it.kind == "habitTap" || it.kind == "habitReps") && (it.direction ?: 0) > 0))
    }
    .sortedWith(compareBy<EmberEvent> { it.timestamp }.thenBy { it.kind }.thenBy { it.taskId.orEmpty() }.thenBy { it.key })
    .distinctBy { listOf(it.timestamp, it.kind, it.taskId, Integer.signum(it.direction ?: 0)) }

private class Days(val days: List<LanternDay>, val welcome: Boolean, val newestAt: Long)

private fun countDays(game: LanternGame, events: List<EmberEvent>, ctx: CountContext, zone: ZoneId): Days {
    val byDay = LinkedHashMap<Int, LanternDay>()
    game.days.forEach { byDay[it.day] = it }
    var welcome = false
    var newestAt = 0L
    for (e in events) {
        val day = SagaEngine.dayOf(e.timestamp, zone)
        if (day < game.startDay) continue
        val task = e.taskId.orEmpty()
        val had = byDay[day]
        if (had != null && had.tasks.any { it.first == task }) continue
        var back = had?.back ?: false
        if (had == null || had.tasks.isEmpty()) {
            val active = byDay.values.filter { it.day >= game.startDay && it.tasks.isNotEmpty() }
            val previous = active.filter { it.day < day }.maxOfOrNull { it.day }
            val missed = if (previous == null || ctx.pausedNow) 0 else SagaEngine.missedDays(previous, day, ctx.pausedDays)
            back = back || missed > 0
            val returned = active.none { it.day > day }
            if (returned && missed >= SagaEngine.WELCOME_BACK_AFTER && game.heroClass.id.isNotEmpty()) welcome = true
        }
        byDay[day] = LanternDay(day, back, had?.tasks.orEmpty() + (task to ctx.virtueOf(task)))
        newestAt = maxOf(newestAt, e.timestamp)
    }
    return Days(byDay.values.toList(), welcome, newestAt)
}

// ------------------------------------------------------------ Shades

/**
 * The Shade of the stage the hero is in, new or measured again where that is allowed.
 * Without the book: the last one this story met.
 */
private fun currentShade(game: LanternGame, pack: String, story: LanternStory, ctx: CountContext, zone: ZoneId): LanternShade? {
    val stages = ctx.stages ?: return story.shades.maxByOrNull { it.stage }
    val road = stages.flatMap { it.scenes }
    val roadId = road.getOrNull(story.walked.coerceAtMost(road.size.toLong()).toInt()) ?: return null
    val stage = stages.firstOrNull { roadId in it.scenes } ?: return null
    if (!stage.shade) return null
    val known = story.shades.firstOrNull { it.stage == stage.number }
    if (known != null) {
        val target = ref(pack, stage.number)
        val untouched = known.fellBy == null && known.carried == 0L &&
            game.strikes.none { row -> row.hits.any { it.target == target && it.run == story.run } }
        return if (ctx.fitShade && untouched) known.copy(health = usualHealth(ctx, zone)) else known
    }
    if (story.open?.kind == "road" && roadId == stage.scenes.last()) return null
    val health = usualHealth(ctx, zone)
    val before = story.shades.filter { it.stage < stage.number }.maxByOrNull { it.stage }
    val excess = if (before == null) 0L else damage(game, pack, before.stage) - before.health
    val carried = SagaEngine.carryOver(excess.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), health.toInt())
    return LanternShade(stage = stage.number, health = health, carried = carried.toLong())
}

/** Health for a Shade that appears today, from the days before today. */
private fun usualHealth(ctx: CountContext, zone: ZoneId): Long {
    val today = SagaEngine.date(SagaEngine.dayOf(ctx.now, zone))
    val firstDay = SagaEngine.dayStamp(today.minusDays(SagaEngine.PACE_DAYS.toLong()))
    val history = prepared(ctx.history).filter { !it.logOnly }
    val strikes = newStrikes(history, emptyList(), Aim("0", DEAD_RUN, null), zone).added.filter { it.localDay >= firstDay }
    return SagaEngine.shadeHealth(strikes).toLong()
}

private fun fellingTitle(
    shade: LanternShade,
    total: Long,
    added: List<Strike>,
    rows: List<LanternRow>,
    aim: Aim,
    events: List<EmberEvent>,
): String {
    var sum = total - added.sumOf { it.strikes.toLong() }
    // Already enough before these strikes: none of them crossed the health.
    if (sum < shade.health) {
        for (s in added) {
            sum += s.strikes
            if (sum >= shade.health) return s.title
        }
    }
    val tasks = rows.filter { row -> row.hits.any { it.target == aim.target && it.run == aim.run } }
        .mapTo(HashSet()) { it.task }
    val latest = events.lastOrNull { it.taskId in tasks }
    return when {
        latest != null -> titleOf(latest)
        "" in tasks -> FULL_LANTERN_TITLE
        else -> NO_TITLE
    }
}

// ------------------------------------------------------------ strikes

/** The same characters count as blank in the web app. */
private fun isBlankChar(c: Char): Boolean = c in '\t'..'\r' || c == ' ' || c.code == 0xFEFF ||
    c.code == 0x2028 || c.code == 0x2029 || c.category == CharCategory.SPACE_SEPARATOR

private fun titleOf(e: EmberEvent): String = e.title?.takeUnless { it.all(::isBlankChar) } ?: NO_TITLE

/** One hit per tap: the taps a row has hits for never strike again. [added] = one entry per counted tap, in the order of day and task. */
private class Struck(val rows: List<LanternRow>, val added: List<Strike>, val newestAt: Long)

private fun newStrikes(
    events: List<EmberEvent>,
    rows: List<LanternRow>,
    aim: Aim,
    zone: ZoneId,
): Struck {
    val groups = events.groupBy { e ->
        val booked = SagaEngine.dayOf(e.timestamp, zone)
        val late = e.late && e.kind == "complete"
        val day = if (late) SagaEngine.dayStamp(SagaEngine.date(booked).minusDays(1)) else booked
        day to e.taskId.orEmpty()
    }
    // Maps, not a search through all rows for each task and day.
    val all = LinkedHashMap<Pair<Int, String>, LanternRow>()
    rows.forEach { all[it.day to it.task] = it }
    val tasks = rows.mapTo(HashSet()) { it.task }
    val added = mutableListOf<Strike>()
    var newestAt = 0L
    for (key in groups.keys.sortedWith(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second })) {
        val (day, task) = key
        val group = groups.getValue(key)
        val habit = group.first().kind != "complete"
        val want = minOf(group.size, if (habit) SagaEngine.HABIT_TAPS_A_DAY else 1)
        val had = all[key]?.hits.orEmpty()
        val todo = !habit && group.first().taskType == "todo"
        if (had.size >= want || (todo && task in tasks)) continue
        val hits = had.toMutableList()
        for (i in had.size until want) {
            val e = group[i]
            val n = strikesOf(e, habit, todo, first = i == 0) * (if (task == aim.vow) 2 else 1)
            hits += LanternHit(n.toLong(), aim.target, aim.run)
            added.add(Strike(e.key, day, task, titleOf(e), n, e.timestamp))
            newestAt = maxOf(newestAt, e.timestamp)
        }
        all[key] = LanternRow(day, task, hits)
        tasks.add(task)
    }
    return Struck(all.values.toList(), added, newestAt)
}

private fun strikesOf(e: EmberEvent, habit: Boolean, todo: Boolean, first: Boolean): Int {
    var n = when {
        habit -> SagaEngine.HABIT_STRIKES
        todo -> SagaEngine.TODO_STRIKES
        else -> SagaEngine.DAILY_STRIKES
    }
    if (!habit && !todo && (e.streak ?: 0) >= SagaEngine.STREAK_DAYS) n++
    if (first && (e.value ?: 0.0) < 0) n++
    return n
}

/** The bonus for a day on which every due daily was done, once a day. */
private fun fullLantern(game: LanternGame, at: Long?, rows: List<LanternRow>, zone: ZoneId): Strike? {
    if (at == null || at < game.strikeFrom) return null
    val day = SagaEngine.dayOf(at, zone)
    if (rows.any { it.day == day && it.task == "" && it.hits.isNotEmpty() }) return null
    return Strike("", day, "", FULL_LANTERN_TITLE, SagaEngine.FULL_LANTERN_STRIKES, at)
}

// ------------------------------------------------------------ finds

/** One find for each day with enough tasks, over all packs; always one of the story's found least often. */
private fun newFinds(
    game: LanternGame,
    pack: LanternPack,
    days: List<LanternDay>,
    ctx: CountContext,
    zone: ZoneId,
): List<Pair<Int, String>> {
    val known = ctx.finds.orEmpty()
    if (known.isEmpty()) return emptyList()
    val from = maxOf(game.startDay, SagaEngine.dayOf(game.strikeFrom, zone), SagaEngine.dayOf(game.active.at, zone))
    val had = game.packs.flatMapTo(HashSet()) { p -> p.finds.map { it.first } }
    val times = HashMap<String, Int>()
    pack.finds.forEach { times[it.second] = (times[it.second] ?: 0) + 1 }
    return days.filter { it.day >= from && it.tasks.size >= SagaEngine.FIND_AT && it.day !in had }
        .map { it.day }
        .sorted()
        .map { day ->
            val least = known.minOf { times[it] ?: 0 }
            val pool = known.filter { (times[it] ?: 0) == least }
            val pick = pool[Math.floorMod(ctx.random(), pool.size.toLong()).toInt()]
            times[pick] = least + 1
            day to pick
        }
}
