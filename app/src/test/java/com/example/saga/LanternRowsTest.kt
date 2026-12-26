package com.example.saga

import com.example.saga.data.GameDayEntity
import com.example.saga.data.GameDayTaskEntity
import com.example.saga.data.GameStrikeEntity
import com.example.saga.data.RowsV1
import com.example.saga.data.Upgraded
import com.example.saga.data.dayRows
import com.example.saga.data.dayTaskRows
import com.example.saga.data.gameOf
import com.example.saga.data.headText
import com.example.saga.data.headTextV1
import com.example.saga.data.isOfNewerApp
import com.example.saga.data.rawOf
import com.example.saga.data.strikeRows
import com.example.saga.data.upgrade
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternGameV1
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternParse
import com.example.saga.shared.LanternRow
import com.example.saga.shared.LanternRowV1
import com.example.saga.shared.LanternShade
import com.example.saga.shared.LanternStoryV1
import com.example.saga.shared.canon
import com.example.saga.shared.newGame
import com.example.saga.shared.parseLantern
import com.example.saga.shared.up
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The game as rows of the database, and the rows of version 3 as those of version 4. No Android needed. */
class LanternRowsTest {
    private val files = listOf("merge", "gear", "count", "count-shades", "replace", "canon", "embers", "progress", "packs-small")
    private val none = JsonArray(emptyList())
    private val noRows = RowsV1(emptyList(), emptyList(), emptyList(), emptyList())

    private fun objects(e: JsonElement): List<JsonObject> = when (e) {
        is JsonObject -> listOf(e) + e.values.flatMap { objects(it) }
        is JsonArray -> e.flatMap { objects(it) }
        is JsonPrimitive -> if (e.isString && e.content.startsWith("{\"v\"")) {
            runCatching { objects(Json.parseToJsonElement(e.content)) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    /** Every readable game of [version] in the shared vectors. */
    private fun games(version: Int): List<JsonObject> = (files + listOf("packs-laws", "packs-steps")).flatMap { name ->
        objects(Json.parseToJsonElement(javaClass.getResourceAsStream("/lantern/$name.json")!!.readBytes().toString(Charsets.UTF_8)))
    }.filter { it["v"] == JsonPrimitive(version) && "gameId" in it && parseLantern(it) is LanternParse.Ok }

    private fun read(game: JsonObject): LanternGame = (parseLantern(game) as LanternParse.Ok).game

    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonArray }

    private fun headOf(game: JsonObject) = JsonObject(game + mapOf("days" to none, "strikes" to none, "finds" to none)).toString()

    /** The tables of version 3 for [game]. */
    private fun rowsOf(game: JsonObject) = RowsV1(
        days = game.rows("days").map { GameDayEntity(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int == 1) },
        tasks = game.rows("days").flatMap { d ->
            d[2].jsonArray.map { GameDayTaskEntity(d[0].jsonPrimitive.int, it.jsonArray[0].jsonPrimitive.content, it.jsonArray[1].jsonPrimitive.content) }
        },
        strikes = game.rows("strikes").map { r ->
            listOf(r[0].jsonPrimitive.int, r[1].jsonPrimitive.content) + r.drop(2).map { it.jsonPrimitive.long }
        },
        finds = game.rows("finds").map { listOf(it[0].jsonPrimitive.int, it[1].jsonPrimitive.content) },
    )

    private fun Upgraded.game(rows: RowsV1) = gameOf(head, rows.days, rows.tasks, strikes)

    @Test fun `every version 1 game of the vectors is the same game after the migration`() {
        val all = games(1)
        assertTrue("only ${all.size} games", all.size > 400)
        for (v1 in all) {
            val rows = rowsOf(v1)
            val new = upgrade(headOf(v1), rows)
            assertEquals(canon(read(v1)), canon(new.game(rows)!!))
            assertEquals(headText(read(v1)), new.head)
        }
    }

    @Test fun `every version 2 game of the vectors is read back from its rows`() {
        val all = games(2)
        assertTrue("only ${all.size} games", all.size > 20)
        for (v2 in all) {
            val game = read(v2)
            assertEquals(canon(game), canon(gameOf(headText(game), game.dayRows(), game.dayTaskRows(), game.strikeRows())!!))
        }
    }

    @Test fun `a game that cannot be read keeps its head and every row`() {
        val rows = RowsV1(
            listOf(GameDayEntity(20261222, true)),
            listOf(GameDayTaskEntity(20261222, "a \"b\"", "wit")),
            listOf(listOf(20261222, "a", 1L, 2L, 1L)),
            listOf(listOf(20261222, "feather")),
        )
        val second = """{"days":[[20261222,1]],"tasks":[[20261222,"a \"b\"","wit"]],""" +
            """"strikes":[[20261222,"a",1,2,1]],"finds":[[20261222,"feather"]]}"""
        for (head in listOf("{oops", "", "{\"v\":1}", "{\"v\":99}", "{\"v\":1,\n\"content\":2}")) {
            val new = upgrade(head, rows)
            assertEquals(head + "\n" + second, new.head)
            assertEquals(emptyList<GameStrikeEntity>(), new.strikes)
            assertNull(new.game(rows))
            assertEquals(parseLantern(head) == LanternParse.Newer, isOfNewerApp(new.head))
            assertEquals(head, upgrade(head, noRows).head)
            // The days stay in their tables, but the copy names them once.
            assertEquals(new.head, rawOf(new.head, "days" to listOf(listOf(20261222, 1))))
        }
    }

    @Test fun `a row that is no part of a game breaks it, nothing is left out`() {
        val head = headOf(games(1).first())
        val bad = RowsV1(emptyList(), emptyList(), listOf(listOf(20261222, "a", 1L, -2L, 1L)), emptyList())
        val new = upgrade(head, bad)
        assertEquals("$head\n{\"strikes\":[[20261222,\"a\",1,-2,1]]}", new.head)
        assertNull(new.game(bad))
        assertFalse(isOfNewerApp(new.head))
    }

    @Test fun `a game of version 2 in the old tables is not taken for one of version 1`() {
        val head = headText(newGame(1_766_000_000_000L, "Europe/Bratislava", "dev", "g1"))
        val rows = RowsV1(emptyList(), emptyList(), listOf(listOf(20261222, "a", 1L, 2L, 1L)), emptyList())
        assertTrue(upgrade(head, rows).head.startsWith(head + "\n"))
    }

    @Test fun `hits that cannot be read break the game`() {
        val game = newGame(1_766_000_000_000L, "Europe/Bratislava", "dev", "g1")
        fun withHits(text: String) = gameOf(headText(game), emptyList(), emptyList(), listOf(GameStrikeEntity(20261222, "a", text)))
        val row = LanternRow(20261222, "a", listOf(LanternHit(2, "moss:1", -1)))
        assertEquals(listOf(row), withHits("""[[2,"moss:1",-1]]""")!!.strikes)
        assertEquals(emptyList<LanternHit>(), withHits("[]")!!.strikes.single().hits)
        val bad = listOf(
            "", "{}", "[1]", "[[1]]", "[[1,1,0]]", """[["1","1",0]]""", """[[-1,"1",0]]""", """[[1,"1",-2]]""", """[[1,"1",0.5]]""",
            """[[1,"1",0],[1,"1",0],[1,"1",0],[1,"1",0]]""", """[[1,"1",0]""",
        )
        for (text in bad) assertNull(text, withHits(text))
    }

    @Test fun `the head of an old game is read as version 1 again`() {
        val story = LanternStoryV1("d", at = 5, classId = "Bard", walked = 2, spent = 3, shades = listOf(LanternShade(1, 9, 1)))
        val game = LanternGameV1(
            "g1", "Europe/Bratislava", 20261201, 7, story, saved = 9, comeback = 4L to 0L,
            days = listOf(LanternDay(20261222, true, listOf("a" to "wit"))),
            strikes = listOf(LanternRowV1(20261222, "a", 1, 2, 1)),
            finds = listOf(20261222 to "feather"),
        )
        for (g in listOf(game, game.copy(story = story.copy(classId = null)))) {
            val rows = RowsV1(
                listOf(GameDayEntity(20261222, true)), listOf(GameDayTaskEntity(20261222, "a", "wit")),
                listOf(listOf(20261222, "a", 1L, 2L, 1L)), listOf(listOf(20261222, "feather")),
            )
            assertEquals(canon(up(g)), canon(upgrade(headTextV1(g), rows).game(rows)!!))
        }
    }
}
