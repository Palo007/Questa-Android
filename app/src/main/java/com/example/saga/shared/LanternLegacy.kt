package com.example.saga.shared

import com.example.saga.SagaEngine
import com.example.saga.Virtue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.ZoneId

/**
 * The phone's old save files (version 1 and 2) and database rows as the shared game: first its version 1, then [up].
 * The classes mirror the old tables, so the migration can fill them from rows.
 */
object LanternLegacy {

    @Serializable
    data class State(
        val startDay: Int,
        val embersSpent: Int = 0,
        val classId: String? = null,
        val prologueWalked: Int = 0,
        val walked: Int = 0,
        val openSceneId: String? = null,
        val openKind: String? = null,
        val openSeed: Long = 0,
        val openResultId: Long? = null,
        val comebackPending: Boolean = false,
        val welcomePending: Boolean = false,
        val skillUsedStage: Int = 0,
        val wordsJson: String = "{}",
        val tagLinksJson: String = "{}",
        val strikeDay: Int = 0,
        val allyUsedStage: Int = 0,
        val taskLinksJson: String = "{}",
    )

    @Serializable
    data class Credit(val localDay: Int, val taskId: String, val embers: Int, val virtue: String? = null)

    @Serializable
    data class Choice(
        val sceneId: String,
        val choiceId: String,
        val at: Long,
        val seq: Long = 0,
        val tier: String? = null,
        val die1: Int = 0,
        val die2: Int = 0,
        val bonus: Int = 0,
        val target: Int = 0,
        val skillUsed: Boolean = false,
        val allyTitle: String? = null,
    )

    @Serializable
    data class Memory(val memoryId: String, val seq: Long = 0)

    @Serializable
    data class Item(val itemId: String, val seq: Long = 0)

    @Serializable
    data class StrikeRecord(
        val localDay: Int,
        val taskId: String,
        val strikes: Int,
        val at: Long,
        val stage: Int = 0,
    )

    @Serializable
    data class Shade(
        val stage: Int,
        val health: Int,
        val carried: Int = 0,
        val vowTaskId: String? = null,
        val vowTitle: String? = null,
        val fellBy: String? = null,
    )

    @Serializable
    data class Find(val localDay: Int, val findId: String)

    @Serializable
    data class Rows(
        val state: State,
        val credits: List<Credit> = emptyList(),
        val choices: List<Choice> = emptyList(),
        val memories: List<Memory> = emptyList(),
        val items: List<Item> = emptyList(),
        val strikes: List<StrikeRecord> = emptyList(),
        val shades: List<Shade> = emptyList(),
        val finds: List<Find> = emptyList(),
    )

    @Serializable
    private data class Head(val format: String, val version: Int)

    private val json = Json { ignoreUnknownKeys = true }

    /** Null when [text] is no save file of version 1 or 2. */
    fun parse(text: String): Rows? = if (hasRawControl(text)) null else runCatching {
        val head = json.decodeFromString(Head.serializer(), text)
        if (head.format != "lantern-road-save" || head.version < 1 || head.version > 2) null
        else json.decodeFromString(Rows.serializer(), text)
    }.getOrNull()

    /** Null when [text] can't be read as a save file. */
    fun toGame(text: String, zone: String, now: Long, dev: String, gameId: String): LanternGame? {
        val rows = parse(text) ?: return null
        return runCatching { toGame(rows, zone, now, dev, gameId) }.getOrNull()
    }

    fun toGame(rows: Rows, zone: String, now: Long, dev: String, gameId: String): LanternGame =
        up(toGameV1(rows, zone, now, dev, gameId))

    fun toGameV1(rows: Rows, zone: String, now: Long, dev: String, gameId: String): LanternGameV1 {
        val s = rows.state
        val id = ZoneId.of(zone)
        val strikeDay = if (s.strikeDay != 0) s.strikeDay else SagaEngine.dayOf(now, id)
        return LanternGameV1(
            gameId = gameId,
            zone = zone,
            startDay = s.startDay,
            strikeFrom = startOfDay(strikeDay, id),
            story = story(rows, dev),
            saved = now,
            comeback = (if (s.comebackPending) now else 0L) to 0L,
            days = days(rows.credits),
            strikes = strikeRows(rows.strikes, rows.shades, id),
            finds = rows.finds.map { it.localDay to it.findId }.distinctBy { it.first },
            links = links(s.tagLinksJson),
            taskLinks = links(s.taskLinksJson),
        )
    }

    private fun story(rows: Rows, dev: String): LanternStoryV1 {
        val s = rows.state
        val choices = rows.choices.sortedBy { it.seq }.map { choice(it) }
        return LanternStoryV1(
            at = choices.lastOrNull()?.at ?: 0L,
            dev = dev,
            classId = s.classId,
            prologueWalked = s.prologueWalked.toLong(),
            walked = s.walked.toLong(),
            spent = s.embersSpent.toLong(),
            skillUsedStage = s.skillUsedStage.toLong(),
            allyUsedStage = s.allyUsedStage.toLong(),
            welcome = s.welcomePending,
            open = s.openSceneId?.let { LanternOpen(it, s.openKind.orEmpty(), s.openSeed.toString(), s.openResultId != null) },
            choices = choices,
            shades = rows.shades.map { h ->
                LanternShade(
                    stage = h.stage.toLong(),
                    health = h.health.toLong(),
                    carried = h.carried.toLong(),
                    vow = h.vowTaskId?.let { it to h.vowTitle.orEmpty() },
                    fellBy = h.fellBy,
                )
            },
            memories = rows.memories.sortedBy { it.seq }.map { it.memoryId }.distinct(),
            items = rows.items.sortedBy { it.seq }.map { it.itemId }.distinct(),
            words = map(s.wordsJson).toList(),
        )
    }

    private fun choice(c: Choice): LanternChoice {
        if (c.tier == null) return LanternChoice(c.sceneId, c.choiceId, c.at)
        return LanternChoice(
            scene = c.sceneId,
            choice = c.choiceId,
            at = c.at,
            tier = c.tier,
            dice = c.die1.toLong() to c.die2.toLong(),
            bonus = c.bonus.toLong(),
            target = c.target.toLong(),
            skill = c.skillUsed,
            ally = c.allyTitle?.ifEmpty { null },
        )
    }

    private fun days(credits: List<Credit>): List<LanternDay> = credits.groupBy { it.localDay }.map { (day, rows) ->
        LanternDay(day, rows.any { it.embers >= 2 }, rows.distinctBy { it.taskId }.map { it.taskId to Virtue.of(it.virtue)?.id.orEmpty() })
    }

    /** Old rows booked a late habit tap (base 1) a day early: it goes to the day of its time. */
    private fun movedLate(s: StrikeRecord, vows: Map<Int, String?>, zone: ZoneId): StrikeRecord {
        val habit = s.strikes == if (vows[s.stage] == s.taskId) 2 else 1
        if (!habit) return s
        val next = SagaEngine.dayStamp(SagaEngine.date(s.localDay).plusDays(1))
        return if (SagaEngine.dayOf(s.at, zone) == next) s.copy(localDay = next) else s
    }

    /** One row per day, task and stage. Taps = the running number of that day and task. */
    private fun strikeRows(strikes: List<StrikeRecord>, shades: List<Shade>, zone: ZoneId): List<LanternRowV1> {
        val vows = shades.associate { it.stage to it.vowTaskId }
        val taps = HashMap<Pair<Int, String>, Long>()
        val rows = LinkedHashMap<Triple<Int, String, Int>, LanternRowV1>()
        for (s in strikes.map { movedLate(it, vows, zone) }.sortedBy { it.at }) {
            val n = (taps[s.localDay to s.taskId] ?: 0L) + 1
            taps[s.localDay to s.taskId] = n
            val key = Triple(s.localDay, s.taskId, s.stage)
            val sum = (rows[key]?.strikes ?: 0L) + s.strikes
            rows[key] = LanternRowV1(s.localDay, s.taskId, s.stage.toLong(), sum, n)
        }
        return rows.values.toList()
    }

    /** Words for virtues this app does not know are left out. */
    private fun links(text: String): List<LanternLink> =
        map(text).filterValues { Virtue.of(it) != null }.map { (key, virtue) -> LanternLink(key, virtue, 0) }

    private fun map(text: String): Map<String, String> = if (hasRawControl(text)) emptyMap() else
        runCatching { json.decodeFromString<Map<String, String>>(text) }.getOrDefault(emptyMap())
}
