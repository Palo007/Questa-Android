package com.example.saga.shared

import com.example.saga.SagaEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor

/**
 * The game object that phone and web share. Pure Kotlin. Lists stay in the order of the
 * canonical text (see [sorted]). The extra maps hold keys a later version added.
 */

/** Number of the story text this app knows. */
const val LANTERN_CONTENT = 1L

data class LanternGame(
    val gameId: String,
    val zone: String,
    val startDay: Int,
    val strikeFrom: Long,
    val story: LanternStory,
    val content: Long = LANTERN_CONTENT,
    val epoch: Long = 0,
    val saved: Long = 0,
    /** Time of the last fall to 0 HP, and of the fall whose scene was played. */
    val comeback: Pair<Long, Long> = 0L to 0L,
    val days: List<LanternDay> = emptyList(),
    val strikes: List<LanternRow> = emptyList(),
    /** Day and find id. */
    val finds: List<Pair<Int, String>> = emptyList(),
    val links: List<LanternLink> = emptyList(),
    val taskLinks: List<LanternLink> = emptyList(),
    val gear: List<GearRow> = emptyList(),
    /** Slot and worn item id ("" = taken off), or a look and its number. */
    val hero: List<LanternLink> = emptyList(),
    val extra: JsonObject = NO_EXTRA,
)

data class LanternStory(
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
    /** Word key and what the user wrote. */
    val words: List<Pair<String, String>> = emptyList(),
    val extra: JsonObject = NO_EXTRA,
)

data class LanternOpen(
    val scene: String,
    val kind: String,
    /** Signed 64-bit number as text. */
    val seed: String,
    val answered: Boolean,
    val extra: JsonObject = NO_EXTRA,
)

data class LanternChoice(
    val scene: String,
    val choice: String,
    val at: Long,
    val tier: String? = null,
    val dice: Pair<Long, Long>? = null,
    val bonus: Long = 0,
    val target: Long = 0,
    val skill: Boolean = false,
    val ally: String? = null,
    val extra: JsonObject = NO_EXTRA,
)

data class LanternShade(
    val stage: Long,
    val health: Long,
    val carried: Long = 0,
    /** Task id and title. */
    val vow: Pair<String, String>? = null,
    val fellBy: String? = null,
    val extra: JsonObject = NO_EXTRA,
)

/** One active day. [tasks] = task id and virtue ("" = the class virtue). */
data class LanternDay(val day: Int, val back: Boolean, val tasks: List<Pair<String, String>>)

data class LanternRow(val day: Int, val task: String, val stage: Long, val strikes: Long, val taps: Long)

data class LanternLink(val key: String, val virtue: String, val at: Long)

/** One owned item. [stage] = the stage whose Shade left it, 0 = bought. */
data class GearRow(val item: String, val virtue: String, val level: Long, val at: Long, val stage: Long)

val NO_EXTRA = JsonObject(emptyMap())

sealed interface LanternParse {
    data class Ok(val game: LanternGame) : LanternParse
    data object Newer : LanternParse
    data object Damaged : LanternParse
}

private val ZONE_NAME = Regex("[A-Z][A-Za-z_]+(/[A-Z][A-Za-z0-9_+-]*)+")

/** "UTC" or an Area/Place name the system knows; every other name = [device]. */
fun lanternZone(name: String, device: ZoneId): ZoneId {
    if (name != "UTC" && !ZONE_NAME.matches(name)) return device
    return runCatching { ZoneId.of(name) }.getOrDefault(device)
}

fun startOfDay(day: Int, zone: ZoneId): Long = SagaEngine.date(day).atStartOfDay(zone).toInstant().toEpochMilli()

fun newGame(now: Long, zone: String, dev: String, gameId: String): LanternGame {
    val id = ZoneId.of(zone)
    val day = SagaEngine.dayOf(now, id)
    return LanternGame(gameId = gameId, zone = zone, startDay = day, strikeFrom = startOfDay(day, id), story = LanternStory(dev = dev))
}

fun LanternGame.sorted(): LanternGame = copy(
    story = story.copy(shades = story.shades.sortedBy { it.stage }, words = story.words.sortedBy { it.first }),
    days = days.sortedBy { it.day }.map { d -> d.copy(tasks = d.tasks.sortedBy { it.first }) },
    strikes = strikes.sortedWith(compareBy<LanternRow> { it.day }.thenBy { it.task }.thenBy { it.stage }),
    finds = finds.sortedBy { it.first },
    links = links.sortedBy { it.key },
    taskLinks = taskLinks.sortedBy { it.key },
    gear = gear.sortedBy { it.item },
    hero = hero.sortedBy { it.key },
)

/** Equal apart from the time of saving. */
fun same(a: LanternGame, b: LanternGame): Boolean = canon(a.copy(saved = 0)) == canon(b.copy(saved = 0))

// ------------------------------------------------------------ canonical text

fun canon(game: LanternGame): String = canonText(toJson(game))

fun canonStory(story: LanternStory): String = canonText(storyJson(story))

/** Canonical text of any value: unknown objects in UTF-16 order, whole numbers plain. */
fun canonValue(value: JsonElement): String = canonText(ordered(value))

fun toJson(g: LanternGame): JsonObject = obj(
    g.extra,
    "v" to num(1),
    "content" to num(g.content),
    "gameId" to str(g.gameId),
    "epoch" to num(g.epoch),
    "saved" to num(g.saved),
    "zone" to str(g.zone),
    "startDay" to num(g.startDay),
    "comeback" to arr(num(g.comeback.first), num(g.comeback.second)),
    "story" to storyJson(g.story),
    "days" to list(g.days) { d ->
        arr(num(d.day), num(if (d.back) 1 else 0), list(d.tasks) { arr(str(it.first), str(it.second)) })
    },
    "strikeFrom" to num(g.strikeFrom),
    "strikes" to list(g.strikes) { arr(num(it.day), str(it.task), num(it.stage), num(it.strikes), num(it.taps)) },
    "finds" to list(g.finds) { arr(num(it.first), str(it.second)) },
    "links" to list(g.links, ::linkJson),
    "taskLinks" to list(g.taskLinks, ::linkJson),
    // Left out when empty: the text of a game without them stays as it was.
    *listOfNotNull(
        g.gear.takeIf { it.isNotEmpty() }?.let { rows ->
            "gear" to list(rows) { arr(str(it.item), str(it.virtue), num(it.level), num(it.at), num(it.stage)) }
        },
        g.hero.takeIf { it.isNotEmpty() }?.let { "hero" to list(it, ::linkJson) },
    ).toTypedArray(),
)

private fun storyJson(s: LanternStory): JsonObject = obj(
    s.extra,
    "at" to num(s.at),
    "dev" to str(s.dev),
    "classId" to str(s.classId),
    // Only there after a rebirth.
    *listOfNotNull(s.reborn?.let { "reborn" to arr(num(it.first), str(it.second)) }).toTypedArray(),
    "prologueWalked" to num(s.prologueWalked),
    "walked" to num(s.walked),
    "spent" to num(s.spent),
    "skillUsedStage" to num(s.skillUsedStage),
    "allyUsedStage" to num(s.allyUsedStage),
    "welcome" to JsonPrimitive(s.welcome),
    "open" to (s.open?.let {
        obj(it.extra, "scene" to str(it.scene), "kind" to str(it.kind), "seed" to str(it.seed), "answered" to JsonPrimitive(it.answered))
    } ?: JsonNull),
    "choices" to list(s.choices) { c ->
        obj(
            c.extra,
            "scene" to str(c.scene),
            "choice" to str(c.choice),
            "tier" to str(c.tier),
            "dice" to (c.dice?.let { arr(num(it.first), num(it.second)) } ?: JsonNull),
            "bonus" to num(c.bonus),
            "target" to num(c.target),
            "skill" to JsonPrimitive(c.skill),
            "ally" to str(c.ally),
            "at" to num(c.at),
        )
    },
    "shades" to list(s.shades) { h ->
        obj(
            h.extra,
            "stage" to num(h.stage),
            "health" to num(h.health),
            "carried" to num(h.carried),
            "vow" to (h.vow?.let { arr(str(it.first), str(it.second)) } ?: JsonNull),
            "fellBy" to str(h.fellBy),
        )
    },
    "memories" to list(s.memories, ::str),
    "items" to list(s.items, ::str),
    "words" to list(s.words) { arr(str(it.first), str(it.second)) },
)

private fun linkJson(l: LanternLink): JsonElement = arr(str(l.key), str(l.virtue), num(l.at))

private fun num(n: Number): JsonElement = JsonPrimitive(n)

private fun str(s: String?): JsonElement = JsonPrimitive(s)

private fun arr(vararg items: JsonElement): JsonElement = JsonArray(items.toList())

private fun <T> list(items: List<T>, one: (T) -> JsonElement): JsonElement = JsonArray(items.map(one))

/** Known keys as given, then the unknown ones in UTF-16 order. */
private fun obj(extra: JsonObject, vararg known: Pair<String, JsonElement>): JsonObject {
    val all = LinkedHashMap<String, JsonElement>()
    all.putAll(known)
    for (key in extra.keys.sorted()) if (key !in all) all[key] = ordered(extra.getValue(key))
    return JsonObject(all)
}

private fun ordered(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.keys.sorted().associateWith { ordered(value.getValue(it)) })
    is JsonArray -> JsonArray(value.map { ordered(it) })
    is JsonPrimitive -> wholeNumber(value)?.let { JsonPrimitive(it) } ?: value
}

private fun canonText(value: JsonElement): String = StringBuilder().also { it.value(value) }.toString()

private fun StringBuilder.value(e: JsonElement) {
    when (e) {
        is JsonObject -> {
            append('{')
            e.entries.forEachIndexed { i, (key, v) ->
                if (i > 0) append(',')
                quoted(key)
                append(':')
                value(v)
            }
            append('}')
        }
        is JsonArray -> {
            append('[')
            e.forEachIndexed { i, v ->
                if (i > 0) append(',')
                value(v)
            }
            append(']')
        }
        is JsonPrimitive -> if (e.isString) quoted(e.content) else append(e.content)
    }
}

/** As JavaScript's JSON.stringify writes a string. */
private fun StringBuilder.quoted(s: String) {
    append('"')
    for ((i, c) in s.withIndex()) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\b' -> append("\\b")
            c.code == 12 -> append("\\f")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' || isLoneSurrogate(s, i) -> append('\\').append('u').append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
    }
    append('"')
}

private fun isLoneSurrogate(s: String, i: Int): Boolean {
    val c = s[i]
    return when {
        c.isHighSurrogate() -> i + 1 >= s.length || !s[i + 1].isLowSurrogate()
        c.isLowSurrogate() -> i == 0 || !s[i - 1].isHighSurrogate()
        else -> false
    }
}

// ------------------------------------------------------------ parse

private const val MAX_NUMBER = 9007199254740991L
private const val MAX_TIME = 8640000000000000L
private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
private val SEED = Regex("0|-?[1-9][0-9]*")

private class Broken : Exception()

private fun broken(): Nothing = throw Broken()

/** The value of a whole number within 2^53, read as its nearest double like JavaScript does, or null. */
private fun wholeNumber(e: JsonElement): Long? {
    if (e !is JsonPrimitive || e.isString || !NUMBER.matches(e.content)) return null
    val n = e.content.toDouble()
    if (n != floor(n) || abs(n) > MAX_NUMBER) return null
    return n.toLong()
}

/**
 * Null where the web's JSON.parse fails. The parser here also takes raw control characters in
 * strings, unquoted words and numbers like 01.
 */
fun strictJson(text: String): JsonElement? {
    if (hasRawControl(text)) return null
    return runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { strict(it) }
}

private fun strict(e: JsonElement): Boolean = when (e) {
    JsonNull -> true
    is JsonObject -> e.values.all { strict(it) }
    is JsonArray -> e.all { strict(it) }
    is JsonPrimitive -> e.isString || e.content == "true" || e.content == "false" || NUMBER.matches(e.content)
}

/** JSON allows no raw control character inside a string, but the parser here takes it. */
internal fun hasRawControl(text: String): Boolean {
    var inString = false
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (inString && c < ' ') return true
        if (inString && c == '\\') i++ else if (c == '"') inString = !inString
        i++
    }
    return false
}

fun parseLantern(text: String): LanternParse {
    if (hasRawControl(text)) return LanternParse.Damaged
    val value = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return LanternParse.Damaged
    return parseLantern(value)
}

fun parseLantern(value: JsonElement): LanternParse {
    if (value !is JsonObject) return LanternParse.Damaged
    if (above(value["v"], 1) || above(value["content"], LANTERN_CONTENT)) return LanternParse.Newer
    return try {
        LanternParse.Ok(readGame(value).sorted())
    } catch (_: Broken) {
        LanternParse.Damaged
    }
}

private fun above(e: JsonElement?, limit: Long): Boolean =
    e is JsonPrimitive && !e.isString && NUMBER.matches(e.content) && e.content.toDouble() > limit

private fun readGame(o: JsonObject): LanternGame {
    if (o.count("v") != 1L) broken()
    val comeback = o.value("comeback").tuple(2)
    return LanternGame(
        content = o.count("content"),
        gameId = o.text("gameId"),
        epoch = o.count("epoch"),
        saved = o.value("saved").time(),
        zone = o.text("zone"),
        startDay = o.value("startDay").day(),
        comeback = comeback[0].time() to comeback[1].time(),
        story = readStory(o.value("story").obj()),
        days = o.each("days") { readDay(it) }.unique { it.day },
        strikeFrom = o.value("strikeFrom").time(),
        strikes = o.each("strikes") {
            val r = it.tuple(5)
            LanternRow(r[0].day(), r[1].text(), r[2].count(), r[3].count(), r[4].count())
        }.unique { Triple(it.day, it.task, it.stage) },
        finds = o.each("finds") { it.tuple(2).let { f -> f[0].day() to f[1].text() } }.unique { it.first },
        links = o.each("links") { readLink(it) }.unique { it.key },
        taskLinks = o.each("taskLinks") { readLink(it) }.unique { it.key },
        gear = o.eachIfAny("gear") { readGear(it) }.unique { it.item },
        hero = o.eachIfAny("hero") { readLink(it) }.unique { it.key },
        extra = o.without(
            "v", "content", "gameId", "epoch", "saved", "zone", "startDay", "comeback", "story",
            "days", "strikeFrom", "strikes", "finds", "links", "taskLinks", "gear", "hero",
        ),
    )
}

private fun readDay(e: JsonElement): LanternDay {
    val d = e.tuple(3)
    val back = d[1].count()
    if (back > 1) broken()
    return LanternDay(d[0].day(), back == 1L, d[2].list().map { readPair(it) }.unique { it.first })
}

private fun readPair(e: JsonElement): Pair<String, String> = e.tuple(2).let { it[0].text() to it[1].text() }

private fun readLink(e: JsonElement): LanternLink = e.tuple(3).let { LanternLink(it[0].text(), it[1].text(), it[2].time()) }

private fun readGear(e: JsonElement): GearRow {
    val r = e.tuple(5)
    val level = r[2].count()
    if (level < 1) broken()
    return GearRow(r[0].text(), r[1].text(), level, r[3].time(), r[4].count())
}

private fun readStory(o: JsonObject) = LanternStory(
    at = o.value("at").time(),
    dev = o.text("dev"),
    classId = o.textOrNull("classId"),
    reborn = o["reborn"]?.tuple(2)?.let { it[0].time() to it[1].text() },
    prologueWalked = o.count("prologueWalked"),
    walked = o.count("walked"),
    spent = o.count("spent"),
    skillUsedStage = o.count("skillUsedStage"),
    allyUsedStage = o.count("allyUsedStage"),
    welcome = o.flag("welcome"),
    open = o.value("open").let { if (it is JsonNull) null else readOpen(it.obj()) },
    choices = o.each("choices") { readChoice(it.obj()) },
    shades = o.each("shades") { readShade(it.obj()) }.unique { it.stage },
    memories = o.each("memories") { it.text() }.distinct(),
    items = o.each("items") { it.text() }.distinct(),
    words = o.each("words") { readPair(it) }.unique { it.first },
    extra = o.without(
        "at", "dev", "classId", "reborn", "prologueWalked", "walked", "spent", "skillUsedStage", "allyUsedStage",
        "welcome", "open", "choices", "shades", "memories", "items", "words",
    ),
)

private fun readOpen(o: JsonObject): LanternOpen {
    val seed = o.text("seed")
    if (!SEED.matches(seed) || seed.toLongOrNull() == null) broken()
    return LanternOpen(o.text("scene"), o.text("kind"), seed, o.flag("answered"), o.without("scene", "kind", "seed", "answered"))
}

private fun readChoice(o: JsonObject): LanternChoice {
    val dice = o.value("dice")
    return LanternChoice(
        scene = o.text("scene"),
        choice = o.text("choice"),
        tier = o.textOrNull("tier"),
        dice = if (dice is JsonNull) null else dice.tuple(2).let { it[0].count() to it[1].count() },
        bonus = o.count("bonus"),
        target = o.count("target"),
        skill = o.flag("skill"),
        ally = o.textOrNull("ally"),
        at = o.value("at").time(),
        extra = o.without("scene", "choice", "tier", "dice", "bonus", "target", "skill", "ally", "at"),
    )
}

private fun readShade(o: JsonObject): LanternShade {
    val vow = o.value("vow")
    return LanternShade(
        stage = o.count("stage"),
        health = o.count("health"),
        carried = o.count("carried"),
        vow = if (vow is JsonNull) null else readPair(vow),
        fellBy = o.textOrNull("fellBy"),
        extra = o.without("stage", "health", "carried", "vow", "fellBy"),
    )
}

private fun JsonObject.value(key: String): JsonElement = this[key] ?: broken()

private fun JsonObject.count(key: String): Long = value(key).count()

private fun JsonObject.text(key: String): String = value(key).text()

private fun JsonObject.textOrNull(key: String): String? = value(key).let { if (it is JsonNull) null else it.text() }

private fun JsonObject.flag(key: String): Boolean {
    val e = value(key) as? JsonPrimitive ?: broken()
    if (e.isString || (e.content != "true" && e.content != "false")) broken()
    return e.content == "true"
}

private fun <T> JsonObject.each(key: String, one: (JsonElement) -> T): List<T> = value(key).list().map(one)

/** Without the key: empty. */
private fun <T> JsonObject.eachIfAny(key: String, one: (JsonElement) -> T): List<T> =
    if (key in this) each(key, one) else emptyList()

/** The keys that are not [known]; their values must be real JSON. */
private fun JsonObject.without(vararg known: String): JsonObject {
    val rest = filterKeys { it !in known }
    rest.values.forEach { checkJson(it) }
    return JsonObject(rest)
}

private fun checkJson(e: JsonElement) {
    when (e) {
        is JsonObject -> e.values.forEach { checkJson(it) }
        is JsonArray -> e.forEach { checkJson(it) }
        is JsonNull -> Unit
        is JsonPrimitive -> if (!e.isString && e.content != "true" && e.content != "false" && !NUMBER.matches(e.content)) broken()
    }
}

/** A whole number, 0 or more. */
private fun JsonElement.count(): Long = wholeNumber(this)?.takeIf { it >= 0 } ?: broken()

private fun JsonElement.time(): Long = count().takeIf { it <= MAX_TIME } ?: broken()

private fun JsonElement.text(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: broken()

private fun JsonElement.day(): Int {
    val n = count()
    if (n < 10_000_101L || n > 99_991_231L) broken()
    val day = n.toInt()
    if (runCatching { SagaEngine.date(day) }.isFailure) broken()
    return day
}

private fun JsonElement.obj(): JsonObject = this as? JsonObject ?: broken()

private fun JsonElement.list(): List<JsonElement> = this as? JsonArray ?: broken()

private fun JsonElement.tuple(size: Int): List<JsonElement> = list().also { if (it.size != size) broken() }

private fun <T, K> List<T>.unique(key: (T) -> K): List<T> {
    if (mapTo(HashSet<K>()) { key(it) }.size != size) broken()
    return this
}
