package com.example.saga.packs

import com.example.saga.SagaContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** The vectors of stories in other languages that the web app runs too (CONTRACT-PACKAGES.md 1.6). */
class PackLangTest {

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/lantern/$name")!!.readBytes()

    private val vectors = Json.parseToJsonElement(resource("packs-lang.json").toString(Charsets.UTF_8)).jsonObject

    private fun rows(name: String) = vectors.getValue(name).jsonArray.map { it.jsonObject }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonElement.strings() = jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.map(key: String) = getValue(key).jsonObject.mapValues { it.value.jsonPrimitive.content }

    @Test
    fun pick() {
        for (row in rows("pick")) {
            val got = PackLang.pick(row.str("choice"), row.getValue("device").strings(), row.getValue("has").strings())
            assertEquals(row.str("name"), row.str("out"), got)
        }
    }

    @Test
    fun words() {
        for (row in rows("words")) {
            val got = PackLang.words(row.map("saved"), row.map("en"), row.map("shown"))
            assertEquals(row.str("name"), row.map("out"), got)
        }
    }

    @Test
    fun tasks() {
        for (row in rows("tasks")) {
            assertEquals(row.str("title"), row.str("out"), PackLang.taskTitle(row.str("title"), row.str("lang")))
        }
    }

    @Test
    fun lay() {
        for (row in rows("lay")) {
            val file = row.str("file")
            // A unit test has no platform decoder; the header has been checked before this is asked.
            val got = PackCheck.check(resource("samples/$file"), 1, null) { true }
            val texts = got.langs.getValue(row.str("lang"))
            assertEquals(file, row.str("title"), texts["manifest/title"])
            assertEquals(file, row.str("summary"), texts["manifest/summary"])
            val english = SagaContent.fromTree(got.book)
            assertEquals(file, SagaContent.fromTree(row.getValue("book").jsonObject), PackLang.lay(english, texts))
        }
    }
}
