package com.example.saga.shared

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Two copies of the game into one. Pure: no clock. */

enum class MergeMode { SYNC, FIRST, IMPORT }

fun merge(own: LanternGame, other: LanternGame, mode: MergeMode): LanternGame {
    val higher = when {
        mode != MergeMode.SYNC || own.epoch == other.epoch -> null
        own.epoch > other.epoch -> own
        else -> other
    }
    val start = higher ?: minOf(own, other, compareBy({ it.startDay }, { it.zone }))
    return LanternGame(
        gameId = if (mode == MergeMode.IMPORT) own.gameId else other.gameId,
        epoch = when (mode) {
            MergeMode.SYNC -> maxOf(own.epoch, other.epoch)
            MergeMode.FIRST -> other.epoch
            MergeMode.IMPORT -> own.epoch
        },
        saved = maxOf(own.saved, other.saved),
        zone = start.zone,
        startDay = start.startDay,
        comeback = maxOf(own.comeback.first, other.comeback.first) to maxOf(own.comeback.second, other.comeback.second),
        heroClass = higher?.heroClass
            ?: maxOf(own.heroClass, other.heroClass, compareBy({ it.rebornAt }, { it.steps }, { it.id })),
        active = maxOf(own.active, other.active, compareBy({ it.at }, { it.pack })),
        days = joinBy(own.days, other.days, { it.day }) { x, y ->
            // "" sorts first, so a named virtue wins.
            LanternDay(x.day, x.back || y.back, joinBy(x.tasks, y.tasks, { it.first }) { s, t -> if (s.second >= t.second) s else t })
        },
        strikeFrom = higher?.strikeFrom ?: minOf(own.strikeFrom, other.strikeFrom),
        strikes = higher?.strikes
            ?: joinBy(own.strikes, other.strikes, { it.day to it.task }) { x, y -> x.copy(hits = joinHits(x.hits, y.hits)) },
        links = joinLinks(own.links, other.links),
        taskLinks = joinLinks(own.taskLinks, other.taskLinks),
        packs = joinPacks(own, other, mode),
        hero = joinLinks(own.hero, other.hero),
        extra = joinExtra(own.extra, other.extra),
    ).sorted()
}

/** The class of the character's rebirth at that time, when the game does not know of it yet; else the same game. */
fun rebirth(game: LanternGame, classId: String, at: Long): LanternGame {
    val had = game.heroClass
    if (had.id.isEmpty() || had.rebornAt >= at) return game
    return game.copy(heroClass = LanternClass(classId, at, 0))
}

/** Which of two stories of one pack got further: the sign of [a] compared with [b], up to the scene rank. */
fun progress(a: LanternStory?, b: LanternStory?): Int = nullsFirst(BY_PROGRESS).compare(a, b).coerceIn(-1, 1)

// ------------------------------------------------------------ packs

private val BY_PROGRESS: Comparator<LanternStory> =
    compareBy({ it.walked }, { fallen(it) }, { it.prologueWalked }, { it.choices.size }, { sceneRank(it) })

/** Ends in the full text, so different stories never tie. */
private val BY_TAIL: Comparator<LanternStory> = compareBy({ it.at }, { it.dev }, { canonStory(it) })

private val IN_SYNC: Comparator<LanternStory> =
    compareBy<LanternStory>({ it.epoch }, { it.run }).then(BY_PROGRESS).then(BY_TAIL)

/** An older backup of the same game does not undo a restart. */
private val IN_ONE_GAME: Comparator<LanternStory> =
    compareBy<LanternStory> { it.run }.then(BY_PROGRESS).thenBy { it.epoch }.then(BY_TAIL)

private val IN_TWO_GAMES: Comparator<LanternStory> =
    BY_PROGRESS.thenBy { it.epoch }.thenBy { it.run }.then(BY_TAIL)

private fun joinPacks(own: LanternGame, other: LanternGame, mode: MergeMode): List<LanternPack> {
    val theirs = other.packs.associateBy { it.id }
    return own.packs.map { a -> theirs[a.id]?.let { b -> joinPack(own, a, other, b, mode) } ?: a } +
        other.packs.filter { own.pack(it.id) == null }
}

private fun joinPack(own: LanternGame, a: LanternPack, other: LanternGame, b: LanternPack, mode: MergeMode): LanternPack {
    val oneGame = mode == MergeMode.SYNC || own.gameId == other.gameId
    // It was forgotten on one side: nothing of the other side counts.
    if (oneGame && a.gen != b.gen) return if (a.gen > b.gen) a else b
    val gen = maxOf(a.gen, b.gen)
    return LanternPack(
        id = a.id,
        gen = gen,
        burnt = maxOf(a.burnt, b.burnt),
        on = if (a.onAt == b.onAt) a.on || b.on else if (a.onAt > b.onAt) a.on else b.on,
        onAt = maxOf(a.onAt, b.onAt),
        name = maxOf(a.name, b.name, BY_NAME),
        gear = joinBy(a.gear, b.gear, { it.item }) { x, y ->
            // The later row's virtue; the greater level (it was paid for) and stage (that Shade's pick is taken) stay.
            val last = if (compareValuesBy(x, y, { it.at }, { it.virtue }) >= 0) x else y
            last.copy(level = maxOf(x.level, y.level), stage = maxOf(x.stage, y.stage))
        },
        finds = joinBy(a.finds, b.finds, { it.first }) { x, y -> if (x.second <= y.second) x else y },
        story = when {
            mode == MergeMode.SYNC || (mode == MergeMode.FIRST && oneGame) -> greater(a.story, b.story, IN_SYNC)
            oneGame -> greater(a.story, b.story, IN_ONE_GAME)?.copy(epoch = greatestEpoch(a, b))
            else -> storyOfTwoGames(own, a, other, b, gen)
        },
        extra = joinExtra(a.extra, b.extra),
    )
}

private fun storyOfTwoGames(own: LanternGame, a: LanternPack, other: LanternGame, b: LanternPack, gen: Long): LanternStory? {
    val story = greater(a.story, b.story, IN_TWO_GAMES) ?: return null
    val run = maxOf(gen * RUNS_PER_GEN, a.story?.run ?: 0L, b.story?.run ?: 0L)
    val ours = story.takeIf { it.run >= run }
        // The rows of both games are united, so its damage moves into the Shades.
        ?: folded(if (story === a.story) own else other, a.id, story).copy(run = run + 1)
    return ours.copy(epoch = greatestEpoch(a, b))
}

private fun greatestEpoch(a: LanternPack, b: LanternPack): Long = maxOf(a.story?.epoch ?: 0L, b.story?.epoch ?: 0L)

private fun greater(a: LanternStory?, b: LanternStory?, order: Comparator<LanternStory>): LanternStory? =
    if (a == null || b == null) a ?: b else maxOf(a, b, order)

private fun sceneRank(s: LanternStory): Int {
    val open = s.open ?: return 1
    return if (open.answered) 0 else 2
}

private fun fallen(s: LanternStory): Int = s.shades.count { it.fellBy != null }

// ------------------------------------------------------------ lists

private fun <T, K> joinBy(a: List<T>, b: List<T>, key: (T) -> K, both: (T, T) -> T): List<T> {
    val all = LinkedHashMap<K, T>()
    for (item in a + b) {
        val k = key(item)
        val had = all[k]
        all[k] = if (had == null) item else both(had, item)
    }
    return all.values.toList()
}

/** Each tap keeps its stronger hit, so it strikes in one story only. */
private fun joinHits(a: List<LanternHit>, b: List<LanternHit>): List<LanternHit> = List(maxOf(a.size, b.size)) { i ->
    val x = a.getOrNull(i)
    val y = b.getOrNull(i)
    if (x == null || y == null) (x ?: y)!! else maxOf(x, y, compareBy({ it.strikes }, { it.target }, { it.run }))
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
