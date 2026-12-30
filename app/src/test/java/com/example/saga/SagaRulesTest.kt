package com.example.saga

import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.parseLantern
import com.example.saga.ui.cut
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the full saga against the cases the web app has too. */
class SagaRulesTest {
    private fun resource(name: String) = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/lantern/$name")!!.readBytes().toString(Charsets.UTF_8),
    )

    private val vectors = resource("story-saga.json").jsonObject
    private val book = SagaContent.fromTree(vectors.getValue("book").jsonObject)

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
    private fun JsonObject.texts(key: String) = getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.content }
    private fun JsonElement.pair() = jsonArray.let { it[0].jsonPrimitive to it[1].jsonPrimitive }

    private fun answer(fn: String, given: JsonObject): JsonElement = when (fn) {
        "ward" -> JsonPrimitive(SagaRules.ward(book, given.str("scene"), given.texts("words")))
        "also" -> {
            val hero = HeroFacts(null, emptyMap(), given.strings("memories").toSet(), given.strings("items").toSet())
            JsonArray(SagaRules.also(book.scene(given.str("scene"))!!, hero).map(::JsonPrimitive))
        }
        "helpers" -> {
            val rows = given.getValue("rows").jsonArray.map { row -> row.pair().let { it.first.content to it.second.long } }
            JsonArray(SagaRules.helpers(rows, given.texts("titles")).map(::JsonPrimitive))
        }
        "progress" -> JsonPrimitive(SagaRules.progress(book, given.number("done")))
        "played" -> {
            val strikes = given.getValue("strikes").jsonArray.map { row ->
                val hits = row.jsonArray[2].jsonArray.map { it.jsonArray }
                LanternRow(
                    row.jsonArray[0].jsonPrimitive.int, row.jsonArray[1].jsonPrimitive.content,
                    hits.map { LanternHit(it[0].jsonPrimitive.long, it[1].jsonPrimitive.content, it[2].jsonPrimitive.long) },
                )
            }
            SagaRules.played(strikes, given.str("pack"), given.getValue("run").jsonPrimitive.long)
                .let { JsonObject(mapOf("days" to JsonPrimitive(it.days), "tasks" to JsonPrimitive(it.tasks))) }
        }
        "finder" -> JsonPrimitive(SagaRules.finder(book, given.strings("memories"), given.number("stage")))
        "title" -> {
            val choices = given.getValue("choices").jsonArray.map { row -> row.pair().let { it.first.content to it.second.content } }
            SagaRules.title(book, choices)?.let(::JsonPrimitive) ?: JsonNull
        }
        else -> error("no rule $fn")
    }

    @Test
    fun sharedCases() {
        val cases = vectors.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(35, cases.size)
        val failed = cases.mapNotNull { case ->
            val got = answer(case.str("fn"), case.getValue("in").jsonObject)
            if (got == case.getValue("out")) null else "${case.str("fn")}, ${case.str("name")}: ${case["out"]} expected, got $got"
        }
        assertEquals("", failed.joinToString("\n"))
    }

    /** Version 1 has its own highest content; that the story grew does not change it. */
    @Test
    fun aVersion1GameWithContent2IsStillNewer() {
        fun find(e: JsonElement): JsonObject? = when (e) {
            is JsonObject -> e.takeIf { it["v"] == JsonPrimitive(1) && it["content"] == JsonPrimitive(1) && parseLantern(it) is LanternParse.Ok }
                ?: e.values.firstNotNullOfOrNull(::find)
            is JsonArray -> e.firstNotNullOfOrNull(::find)
            else -> null
        }
        val game = find(resource("legacy.json")) ?: find(resource("progress.json"))!!
        assertTrue(parseLantern(game) is LanternParse.Ok)
        assertEquals(LanternParse.Newer, parseLantern(JsonObject(game + ("content" to JsonPrimitive(2)))))
    }

    @Test
    fun aTappedNameIsCutBetweenCharacters() {
        assertEquals("abc", cut("abcdef", 3))
        assertEquals("ab", cut("ab\uD83E\uDD8A", 3))
        assertEquals("ab\uD83E\uDD8A", cut("ab\uD83E\uDD8A", 4))
    }
}
