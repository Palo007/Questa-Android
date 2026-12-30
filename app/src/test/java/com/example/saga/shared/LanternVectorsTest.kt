package com.example.saga.shared

import com.example.saga.EmberEvent
import com.example.saga.SagaEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

private fun JsonObject.at(key: String): JsonElement = getValue(key)
private fun JsonObject.obj(key: String) = at(key).jsonObject
private fun JsonObject.list(key: String) = at(key).jsonArray
private fun JsonObject.str(key: String) = at(key).jsonPrimitive.content
private fun JsonObject.long(key: String) = at(key).jsonPrimitive.long
private fun JsonObject.flag(key: String) = at(key).jsonPrimitive.boolean
private val JsonElement.orNull: JsonPrimitive? get() = if (this is JsonNull) null else jsonPrimitive

/**
 * Every case of the version 1 vector files that the web app runs too. All games go through [up]; the version 2 rules
 * have their own files, see [PacksVectorsTest].
 */
class LanternVectorsTest {

    private fun game(e: JsonElement): LanternGame = (parseLantern(e) as LanternParse.Ok).game

    private fun cases(file: String): List<JsonObject> {
        val text = javaClass.getResourceAsStream("/lantern/$file.json")!!.readBytes().toString(Charsets.UTF_8)
        return Json.parseToJsonElement(text).jsonObject.list("cases").map { it.jsonObject }
    }

    private fun run(file: String, check: (case: JsonObject, input: JsonObject, out: JsonElement) -> Unit) {
        val all = cases(file)
        val failed = all.mapNotNull { case ->
            runCatching { check(case, case.obj("in"), case.at("out")) }.exceptionOrNull()?.let { "${case.str("name")}: $it" }
        }
        assertEquals("$file: ${failed.size} of ${all.size} failed", "", failed.joinToString("\n"))
    }

    @Test
    fun canonCases() = run("canon") { _, input, out ->
        val parsed = input["text"]?.let { parseLantern(it.jsonPrimitive.content) } ?: parseLantern(input.at("game"))
        val result = when (parsed) {
            is LanternParse.Ok -> "ok"
            LanternParse.Newer -> "newer"
            LanternParse.Damaged -> "damaged"
        }
        // Version 2 is known by now, but these cases hold a version 1 game under that number.
        val isTwo = (input["game"] as? JsonObject)?.get("v") == JsonPrimitive(2)
        assertEquals(if (isTwo) "damaged" else out.jsonObject.str("result"), result)
        val expected = out.jsonObject.at("canon").orNull?.let { parseLantern(it.content) as LanternParse.Ok }
        assertEquals(expected?.let { canon(it.game) }, (parsed as? LanternParse.Ok)?.let { canon(it.game) })
    }

    /** Rules that version 2 changed; packs-*.json has the new ones. */
    private val changedMerges = setOf(
        "story order, step 4: class chosen decides alone",
        "same day, task and stage: the higher strikes and the higher taps, each on its own",
    )

    @Test
    fun mergeCases() = run("merge") { case, input, out ->
        if (case.str("name") in changedMerges) return@run
        val a = game(input.at("a"))
        val b = game(input.at("b"))
        val mode = MergeMode.valueOf(input.str("mode"))
        assertEquals(common(game(out)), common(merge(a, b, mode)))
        if (case["both"]?.jsonPrimitive?.boolean == true) assertEquals("swapped", common(game(out)), common(merge(b, a, mode)))
    }

    @Test
    fun progressCases() = run("progress") { _, input, out ->
        fun story(key: String) = game(input.at(key)).pack(LANTERN_ROAD)?.story
        assertEquals(out.jsonPrimitive.int, progress(story("a"), story("b")))
    }

    @Test
    fun replaceCases() = run("replace") { _, input, out ->
        val own = input.at("own").takeIf { it !is JsonNull }?.let { game(it) }
        val copy = game(input.at("copy"))
        val result = replaceGame(own, copy, input.long("now"), "NEW", ZoneId.of("UTC"))
        // New in version 2: a new run, also for the strikes that stay.
        val want = game(out).let { g ->
            g.copy(
                strikes = g.strikes.map { row -> row.copy(hits = row.hits.map { it.copy(run = 1) }) },
                packs = g.packs.map { p -> p.copy(story = p.story?.copy(run = 1)) },
            )
        }
        assertEquals(common(want), common(result))
    }

    @Test
    fun countCases() = run("count") { _, input, out -> checkCount(input, out.jsonObject) }

    @Test
    fun shadeCases() = run("count-shades") { _, input, out -> checkCount(input, out.jsonObject) }

    private fun checkCount(input: JsonObject, expected: JsonObject) {
        val ctx = input.obj("ctx")
        val before = game(input.at("game"))
        val (game, report) = count(before, countContext(ctx))
        assertEquals(canon(game(expected.at("game")).copy(saved = 0)), canon(game.copy(saved = 0)))
        checkReport(expected.obj("report"), report)
        assertEquals("saved", if (same(before, game)) before.saved else ctx.long("now"), game.saved)
        assertEquals("second count", canon(game), canon(count(game, countContext(ctx)).game))
    }

    @Test
    fun diceCases() = run("dice") { _, input, out ->
        val (a, b) = SagaEngine.dice(input.str("seed").toLong())
        val expected = out.jsonObject
        assertEquals(expected.at("dice"), JsonArray(listOf(JsonPrimitive(a), JsonPrimitive(b))))
        val tier = SagaEngine.tier(a + b + input.at("bonus").jsonPrimitive.int, input.at("target").jsonPrimitive.int)
        assertEquals(expected.str("tier"), tier.id)
    }

    @Test
    fun emberCases() = run("embers") { _, input, out ->
        val game = game(input.at("game"))
        assertEquals(out.jsonObject.long("balance"), balance(game))
        val virtues = out.jsonObject.obj("virtues").mapValues { it.value.jsonPrimitive.int }
        assertEquals(virtues, virtueCounts(game))
    }

    @Test
    fun legacyCases() = run("legacy") { _, input, out ->
        val result = LanternLegacy.toGame(
            input.str("save"), input.str("zone"), input.long("now"), input.str("dev"), input.str("gameId"),
        )!!
        assertEquals(canon(game(out)), canon(result))
    }
}

// ------------------------------------------------------------ also for the other vector tests

/**
 * What a version 1 result still says about version 2: not the class (now merged by itself), the times and counters that
 * are new, and where the damage of a Shade stands.
 */
internal fun common(g: LanternGame): String = canon(
    g.copy(
        heroClass = LanternClass(),
        active = LanternActive(LANTERN_ROAD, 0),
        packs = g.packs.map { p -> p.copy(onAt = 0, story = p.story?.let { folded(g, p.id, it).copy(epoch = 0, run = 0) }) },
    ),
)

/** The `ctx` of a counting case, in the files of version 1 and 2. */
internal fun countContext(c: JsonObject): CountContext {
    val random = c.list("random").map { it.jsonPrimitive.content.toLong() }.iterator()
    val virtues = c.obj("virtueOf")
    return CountContext(
        events = c.list("events").map { event(it.jsonObject) },
        history = c.list("history").map { event(it.jsonObject) },
        now = c.long("now"),
        zone = ZoneId.of(c.str("zone")),
        pausedDays = c.list("pausedDays").map { it.jsonPrimitive.int }.toSet(),
        pausedNow = c.flag("pausedNow"),
        virtueOf = { virtues[it]?.jsonPrimitive?.content.orEmpty() },
        stages = (c.at("stages") as? JsonArray)?.map { s ->
            val o = s.jsonObject
            LanternStage(o.long("number"), o.list("scenes").map { it.jsonPrimitive.content }, o.flag("shade"))
        },
        finds = (c.at("finds") as? JsonArray)?.map { it.jsonPrimitive.content },
        random = { random.next() },
        fullLantern = c.at("fullLantern").orNull?.long,
        fitShade = c.flag("fitShade"),
    )
}

private fun event(e: JsonObject) = EmberEvent(
    key = e.str("uid"),
    timestamp = e.long("at"),
    kind = e.str("kind"),
    taskId = e.at("task").orNull?.content,
    direction = e.at("dir").orNull?.int,
    taskType = e.at("type").orNull?.content,
    title = e.at("title").orNull?.content,
    streak = e.at("streak").orNull?.int,
    value = e.at("value").orNull?.content?.toDouble(),
    logOnly = e.flag("logOnly"),
    late = e.flag("late"),
)

internal fun checkReport(expected: JsonObject, report: CountReport) {
    val actual = mapOf<String, Any>(
        "embers" to report.embers.toLong(), "strikes" to report.strikes, "fell" to report.fell,
        "find" to report.find, "fullLantern" to report.fullLantern, "newestAt" to report.newestAt,
    )
    for ((key, value) in expected) {
        val v = value.jsonPrimitive
        val want: Any = v.content.toLongOrNull() ?: v.boolean
        assertEquals("report $key", want, actual[key])
    }
}
