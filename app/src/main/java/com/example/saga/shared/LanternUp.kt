package com.example.saga.shared

import kotlinx.serialization.json.JsonObject

/** Version 1 of the game, up to Questa 1.11: one story, no packs. Only to read it and turn it into version 2. */
data class LanternGameV1(
    val gameId: String,
    val zone: String,
    val startDay: Int,
    val strikeFrom: Long,
    val story: LanternStoryV1,
    val content: Long = 1,
    val epoch: Long = 0,
    val saved: Long = 0,
    val comeback: Pair<Long, Long> = 0L to 0L,
    val days: List<LanternDay> = emptyList(),
    val strikes: List<LanternRowV1> = emptyList(),
    val finds: List<Pair<Int, String>> = emptyList(),
    val links: List<LanternLink> = emptyList(),
    val taskLinks: List<LanternLink> = emptyList(),
    val gear: List<GearRow> = emptyList(),
    val hero: List<LanternLink> = emptyList(),
    val extra: JsonObject = NO_EXTRA,
)

data class LanternStoryV1(
    val dev: String,
    val at: Long = 0,
    val classId: String? = null,
    /** Time and class of the last rebirth; null = never. */
    val reborn: Pair<Long, String>? = null,
    val prologueWalked: Long = 0,
    val walked: Long = 0,
    val spent: Long = 0,
    val skillUsedStage: Long = 0,
    val allyUsedStage: Long = 0,
    val welcome: Boolean = false,
    val open: LanternOpen? = null,
    val choices: List<LanternChoice> = emptyList(),
    val shades: List<LanternShade> = emptyList(),
    val memories: List<String> = emptyList(),
    val items: List<String> = emptyList(),
    val words: List<Pair<String, String>> = emptyList(),
    val extra: JsonObject = NO_EXTRA,
)

data class LanternRowV1(val day: Int, val task: String, val stage: Long, val strikes: Long, val taps: Long)

/** Version 1 to 2. No clock, so every device gets the same. Embers, damage and covered taps stay as they were. */
fun up(v1: LanternGameV1): LanternGame {
    val s = v1.story
    // Strikes of rows whose taps are all taken by other rows of that task.
    val carried = HashMap<Long, Long>()
    val rows = v1.strikes.groupBy { it.day to it.task }.map { (key, rows) ->
        val hits = mutableListOf<LanternHit>()
        for (row in rows.sortedWith(compareBy({ it.taps }, { it.stage }))) {
            val free = minOf(row.taps, MAX_HITS.toLong()) - hits.size
            if (free <= 0) {
                carried[row.stage] = (carried[row.stage] ?: 0L) + row.strikes
                continue
            }
            val vow = s.shades.firstOrNull { it.stage == row.stage }?.vow?.first
            var each = if (row.task.isNotEmpty() && row.task == vow) 2L else 1L
            if (row.strikes < each * (free - 1)) each = 1
            if (row.strikes < free - 1) each = 0
            val first = row.strikes - each * (free - 1)
            for (i in 0 until free) hits += LanternHit(if (i == 0L) first else each, row.stage.toString(), 0)
        }
        LanternRow(key.first, key.second, hits)
    }
    val story = LanternStory(
        epoch = v1.epoch,
        run = 0,
        content = v1.content,
        at = s.at,
        dev = s.dev,
        prologueWalked = s.prologueWalked,
        walked = s.walked,
        spent = s.spent,
        skillUsedStage = s.skillUsedStage,
        allyUsedStage = s.allyUsedStage,
        welcome = s.welcome,
        open = s.open,
        choices = s.choices,
        shades = s.shades.map { it.copy(carried = it.carried + (carried[it.stage] ?: 0L)) },
        memories = s.memories,
        items = s.items,
        words = s.words,
        extra = unknownIn2(s.extra, STORY_KEYS),
    )
    return LanternGame(
        gameId = v1.gameId,
        zone = v1.zone,
        startDay = v1.startDay,
        strikeFrom = v1.strikeFrom,
        packs = listOf(
            LanternPack(LANTERN_ROAD, name = LanternName(1, "The Lantern Road"), gear = v1.gear, finds = v1.finds, story = story),
        ),
        epoch = v1.epoch,
        saved = v1.saved,
        comeback = v1.comeback,
        heroClass = LanternClass(s.classId.orEmpty(), s.reborn?.first ?: 0L, s.walked),
        days = v1.days,
        strikes = rows,
        links = v1.links,
        taskLinks = v1.taskLinks,
        hero = v1.hero,
        extra = unknownIn2(v1.extra, GAME_KEYS),
    ).sorted()
}

/** A key that version 1 did not know but version 2 does is dropped: its value is not checked. */
private fun unknownIn2(extra: JsonObject, known: Array<String>) = JsonObject(extra.filterKeys { it !in known })
