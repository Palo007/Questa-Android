package com.example.saga.shared

import com.example.saga.SagaEngine
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId

/** Two copies of the game into one. Pure: no clock. */

enum class MergeMode { SYNC, FIRST, IMPORT }

fun merge(own: LanternGame, other: LanternGame, mode: MergeMode): LanternGame {
    val higher = when {
        mode != MergeMode.SYNC || own.epoch == other.epoch -> null
        own.epoch > other.epoch -> own
        else -> other
    }
    val start = higher ?: earlierStart(own, other)
    val story = higher?.story ?: joinedStory(own.story, other.story)
    return join(own, other).copy(
        story = story,
        startDay = start.startDay,
        zone = start.zone,
        strikeFrom = higher?.strikeFrom ?: minOf(own.strikeFrom, other.strikeFrom),
        strikes = higher?.strikes ?: joinRows(own.strikes, other.strikes),
        epoch = when (mode) {
            MergeMode.SYNC -> maxOf(own.epoch, other.epoch)
            MergeMode.FIRST -> other.epoch
            MergeMode.IMPORT -> own.epoch
        },
        gameId = if (mode == MergeMode.IMPORT) own.gameId else other.gameId,
    ).sorted()
}

/** The greater story with the class of the last rebirth, whichever of the two had it. */
private fun joinedStory(a: LanternStory, b: LanternStory): LanternStory {
    val story = if (compareStory(a, b) >= 0) a else b
    val last = listOfNotNull(a.reborn, b.reborn).maxWithOrNull(compareBy({ it.first }, { it.second })) ?: return story
    return story.copy(classId = last.second, reborn = last)
}

/**
 * The class of the character's rebirth at that time, when the story does not know of it yet; else the same game.
 * The story itself goes on. Without a class it is chosen at the end of the prologue.
 */
fun rebirth(game: LanternGame, classId: String, at: Long): LanternGame {
    val story = game.story
    if (story.classId == null || (story.reborn?.first ?: -1L) >= at) return game
    return game.copy(story = story.copy(classId = classId, reborn = at to classId))
}

/** Which story got further: the sign of [a] compared with [b], up to the scene rank. */
fun progress(a: LanternGame, b: LanternGame): Int = compareProgress(a.story, b.story).coerceIn(-1, 1)

/**
 * The story of [copy] replaces the one of [own]. [newId] is the gameId when there is no own game.
 * The caller notes "pending" when connected.
 */
fun replaceWith(own: LanternGame?, copy: LanternGame, now: Long, newId: String, deviceZone: ZoneId): LanternGame {
    val joined = if (own == null) copy else join(own, copy)
    val start = if (own == null) copy else earlierStart(own, copy)
    val today = SagaEngine.dayOf(now, lanternZone(start.zone, deviceZone))
    val yesterday = SagaEngine.dayStamp(SagaEngine.date(today).minusDays(1))
    return joined.copy(
        story = copy.story,
        startDay = start.startDay,
        zone = start.zone,
        strikeFrom = now,
        strikes = copy.strikes.map { if (it.day >= yesterday) it.copy(taps = 0) else it },
        epoch = own?.epoch ?: copy.epoch,
        gameId = own?.gameId ?: newId,
        saved = now,
    ).sorted()
}

/** The parts that are united the same way whichever story wins. */
private fun join(a: LanternGame, b: LanternGame): LanternGame = a.copy(
    content = maxOf(a.content, b.content),
    saved = maxOf(a.saved, b.saved),
    comeback = maxOf(a.comeback.first, b.comeback.first) to maxOf(a.comeback.second, b.comeback.second),
    days = joinBy(a.days, b.days, { it.day }) { x, y ->
        // "" sorts first, so a named virtue wins.
        LanternDay(x.day, x.back || y.back, joinBy(x.tasks, y.tasks, { it.first }) { s, t -> if (s.second >= t.second) s else t })
    },
    finds = joinBy(a.finds, b.finds, { it.first }) { x, y -> if (x.second <= y.second) x else y },
    links = joinLinks(a.links, b.links),
    taskLinks = joinLinks(a.taskLinks, b.taskLinks),
    gear = joinBy(a.gear, b.gear, { it.item }) { x, y ->
        // The later row's virtue; the greater level (it was paid for) and stage (that Shade's pick is taken) stay.
        val last = if (compareValuesBy(x, y, { it.at }, { it.virtue }) >= 0) x else y
        last.copy(level = maxOf(x.level, y.level), stage = maxOf(x.stage, y.stage))
    },
    hero = joinLinks(a.hero, b.hero),
    extra = joinExtra(a.extra, b.extra),
)

private fun <T, K> joinBy(a: List<T>, b: List<T>, key: (T) -> K, both: (T, T) -> T): List<T> {
    val all = LinkedHashMap<K, T>()
    for (item in a + b) {
        val k = key(item)
        val had = all[k]
        all[k] = if (had == null) item else both(had, item)
    }
    return all.values.toList()
}

private fun joinRows(a: List<LanternRow>, b: List<LanternRow>): List<LanternRow> =
    joinBy(a, b, { Triple(it.day, it.task, it.stage) }) { x, y ->
        x.copy(strikes = maxOf(x.strikes, y.strikes), taps = maxOf(x.taps, y.taps))
    }

private fun joinLinks(a: List<LanternLink>, b: List<LanternLink>): List<LanternLink> =
    joinBy(a, b, { it.key }) { x, y ->
        if (x.at > y.at || (x.at == y.at && x.virtue >= y.virtue)) x else y
    }

private fun joinExtra(a: JsonObject, b: JsonObject): JsonObject {
    val all = LinkedHashMap<String, JsonElement>(a)
    for ((key, value) in b) {
        val had = all[key]
        if (had == null || canonValue(value) > canonValue(had)) all[key] = value
    }
    return JsonObject(all)
}

private fun earlierStart(a: LanternGame, b: LanternGame): LanternGame = when {
    a.startDay != b.startDay -> if (a.startDay < b.startDay) a else b
    else -> if (a.zone <= b.zone) a else b
}

private fun sceneRank(s: LanternStory): Int {
    val open = s.open ?: return 1
    return if (open.answered) 0 else 2
}

private fun fallen(s: LanternStory): Int = s.shades.count { it.fellBy != null }

private fun compareProgress(a: LanternStory, b: LanternStory): Int = compareValuesBy(
    a, b,
    { it.walked },
    { fallen(it) },
    { it.prologueWalked },
    { it.classId != null },
    { it.choices.size },
    { sceneRank(it) },
)

private fun compareStory(a: LanternStory, b: LanternStory): Int {
    val byProgress = compareProgress(a, b)
    if (byProgress != 0) return byProgress
    val byTime = compareValuesBy(a, b, { it.at }, { it.dev })
    return if (byTime != 0) byTime else canonStory(a).compareTo(canonStory(b))
}
