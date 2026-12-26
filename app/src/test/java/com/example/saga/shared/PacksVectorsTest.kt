package com.example.saga.shared

import com.example.saga.SagaBook
import com.example.saga.SagaContent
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
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import java.time.ZoneId

/** Every case of the packs-*.json files (saved game version 2) that the web app runs too. */
class PacksVectorsTest {

    /** The books of packs-gear.json and the app's own. */
    private val books: Map<String, SagaBook> by lazy {
        val own = File("src/main/assets/${SagaContent.DIR}").listFiles()!!.filter { it.extension == "json" }.map { it.readText() }
        file("packs-gear.json").obj("books").mapValues { SagaContent.parsePart(it.value.toString()) } +
            (LANTERN_ROAD to SagaContent.load(own))
    }

    private fun books(ids: JsonArray): Map<String, SagaBook> = ids.map { it.jsonPrimitive.content }.associateWith { books.getValue(it) }

    private fun JsonObject.at(key: String): JsonElement = getValue(key)
    private fun JsonObject.obj(key: String) = at(key).jsonObject
    private fun JsonObject.list(key: String) = at(key).jsonArray
    private fun JsonObject.str(key: String) = at(key).jsonPrimitive.content
    private fun JsonObject.long(key: String) = at(key).jsonPrimitive.long
    private fun JsonObject.strOrNull(key: String) = at(key).let { if (it is JsonNull) null else it.jsonPrimitive.content }
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun game(e: JsonElement): LanternGame = (parseLantern(e) as LanternParse.Ok).game

    /** A game of version 2: its text in the file is the canonical one. */
    private fun canonical(e: JsonElement): LanternGame = game(e).also { assertEquals("canonical", e.toString(), canon(it)) }

    private fun file(name: String): JsonObject =
        json(javaClass.getResourceAsStream("/lantern/$name")!!.readBytes().toString(Charsets.UTF_8)).jsonObject

    private fun run(file: String, check: (case: JsonObject) -> Unit) {
        val all = file("$file.json").list("cases").map { it.jsonObject }
        val failed = all.mapNotNull { case ->
            runCatching { check(case) }.exceptionOrNull()?.let { "${case.str("row")}, ${case.str("name")}: $it" }
        }
        assertEquals("$file: ${failed.size} of ${all.size} failed", "", failed.joinToString("\n"))
    }

    @Test fun `a word without quotes in an unknown field is damage`() {
        val good = canon(newGame(1_766_000_000_000L, "UTC", "dev", "g1"))
        assertEquals(LanternParse.Damaged, parseLantern(json(good.dropLast(1) + ",\"zz\":abc}")))
        assertEquals(LanternParse.Damaged, parseLantern(json(good.dropLast(1) + ",\"zz\":01}")))
        assertNotEquals(LanternParse.Damaged, parseLantern(json(good.dropLast(1) + ",\"zz\":\"abc\"}")))
    }

    /** As on the web: the strikes of a row that is folded into its Shade can make the sum too large. */
    @Test fun `a sum that gets too large in the move from version 1 is damage`() {
        val v1 = file("merge.json").list("cases")[0].jsonObject.obj("in").obj("a")
        fun with(carried: Long): JsonObject {
            val shade = json("""{"stage":2,"health":20,"carried":$carried,"vow":null,"fellBy":null}""")
            val strikes = json("""[[20261220,"t",1,10,3],[20261220,"t",2,3,3]]""")
            return JsonObject(v1 + ("strikes" to strikes) + ("story" to JsonObject(v1.obj("story") + ("shades" to JsonArray(listOf(shade))))))
        }
        assertEquals(LanternParse.Ok::class, parseLantern(with(5))::class)
        assertEquals(LanternParse.Damaged, parseLantern(with(9007199254740989L)))
    }

    // ------------------------------------------------------------ up and merge

    @Test
    fun upCases() {
        val files = HashMap<String, JsonObject>()
        run("packs-up") { case ->
            val name = case.str("file")
            var found: JsonElement = files.getOrPut(name) { file(name) }
            for (step in case.list("at")) found = inside(found, step.jsonPrimitive)
            val parsed = if (found is JsonPrimitive) parseLantern(found.content) else parseLantern(found)
            val game = (parsed as LanternParse.Ok).game
            val out = case.obj("out")
            for (key in listOf("earned", "spent")) assertEquals(key, out.at(key), answer(game, key, JsonArray(emptyList())))
            for (row in out.list("damage")) {
                val (stage, sum) = row.jsonArray.map { it.jsonPrimitive.long }
                assertEquals("damage of $stage", sum, damage(game, LANTERN_ROAD, stage))
            }
            val covered = game.strikes.map { JsonArray(listOf(JsonPrimitive(it.day), JsonPrimitive(it.task), JsonPrimitive(it.hits.size))) }
            assertEquals("covered", out.at("covered"), JsonArray(covered))
            assertEquals("read again", canon(game), canon(game(json(canon(game)))))
        }
    }

    private fun inside(e: JsonElement, step: JsonPrimitive): JsonElement =
        if (e is JsonArray) e[step.int] else e.jsonObject.getValue(step.content)

    @Test
    fun laws() = run("packs-laws") { case ->
        val (a, b, c) = listOf("a", "b", "c").map { canonical(case.obj("in").at(it)) }
        val ab = canon(canonical(case.obj("out").at("ab")))
        val abc = canon(canonical(case.obj("out").at("abc")))
        fun sync(x: LanternGame, y: LanternGame) = merge(x, y, MergeMode.SYNC)
        assertEquals("a+b", ab, canon(sync(a, b)))
        assertEquals("b+a", ab, canon(sync(b, a)))
        assertEquals("(a+b)+c", abc, canon(sync(sync(a, b), c)))
        assertEquals("a+(b+c)", abc, canon(sync(a, sync(b, c))))
        for (x in listOf(a, b, c)) assertEquals("itself", canon(x), canon(sync(x, x)))
    }

    // ------------------------------------------------------------ steps

    @Test
    fun steps() = run("packs-steps", ::checkSteps)

    @Test
    fun countSteps() = run("packs-count", ::checkSteps)

    @Test
    fun gearSteps() = run("packs-gear", ::checkSteps)

    private fun checkSteps(case: JsonObject) {
        // Inputs come from the file and not from an earlier result, so one mistake shows once.
        val games = (case.obj("games") + case.obj("out")).mapValues { (_, e) ->
            if (e.jsonObject.long("v") == 1L) game(e) else canonical(e)
        }
        for (s in case.list("steps").map { it.jsonObject }) {
            val op = s.str("op")
            val result = step(op, s, games)
            // Only these set or join the time of saving in a way the vectors compare.
            val saved = op in setOf("up", "merge", "join", "replace")
            val to = s.str("to")
            assertEquals("$op -> $to", text(games.getValue(to), saved), text(result, saved))
        }
        for (q in case.list("ask").map { it.jsonObject }) {
            val fn = q.str("fn")
            val name = q.str("game")
            val answer = if (fn == "sameBut") sameBut(games, name, q.list("args")) else {
                answer(games.getValue(name), fn, q.list("args"), books(q["books"]?.jsonArray ?: JsonArray(emptyList())))
            }
            assertEquals("$fn ${q.at("args")} of $name", q.at("is"), answer)
        }
    }

    private fun text(game: LanternGame, saved: Boolean) = canon(if (saved) game else game.copy(saved = 0))

    private fun step(op: String, s: JsonObject, games: Map<String, LanternGame>): LanternGame {
        fun input(key: String) = games.getValue(s.str(key))
        return when (op) {
            // Reading version 1 has done it already.
            "up" -> input("game")
            "merge" -> {
                val mode = MergeMode.valueOf(s.str("mode"))
                val merged = merge(input("own"), input("other"), mode)
                if (s["both"]?.jsonPrimitive?.boolean == true) {
                    assertEquals("swapped", canon(merged), canon(merge(input("other"), input("own"), mode)))
                }
                merged
            }
            "install" -> install(
                input("game"), s.str("id"), s.long("version"), s.str("title"), s.str("author"), s.long("content"), s.long("now"),
            )
            "uninstall" -> uninstall(input("game"), s.str("id"), s.long("now"))
            "activate" -> activate(input("game"), s.str("id"), s.long("now"))
            "forget" -> forget(input("game"), s.str("id"), s.long("now"))
            "restart" -> restartStory(input("game"), s.str("id"), s.long("now"))
            "replace" -> replaceGame(
                s.strOrNull("own")?.let { games.getValue(it) }, input("copy"), s.long("now"), s.str("newId"), ZoneId.of("UTC"),
            )
            "count" -> {
                val before = input("game")
                val (game, report) = count(before, countContext(s.obj("ctx")))
                checkReport(s.obj("report"), report)
                assertEquals("saved", if (same(before, game)) before.saved else s.obj("ctx").long("now"), game.saved)
                assertEquals("second count", canon(game), canon(count(game, countContext(s.obj("ctx"))).game))
                game
            }
            "pick" -> LanternGear.pick(input("game"), books(s.list("books")), s.str("item"), s.long("now"))!!
            "raise" -> raise(input("own"), input("remote"))
            "join" -> join(s, input("own"), input("remote"))
            else -> throw AssertionError("unknown step $op")
        }
    }

    /** The sync step of the contract's 2.7, only to test merge and raise in it; the app's own is in LanternSync. */
    private fun join(s: JsonObject, own: LanternGame, remote: LanternGame): LanternGame {
        val known = s.strOrNull("known").orEmpty()
        val first = known.isEmpty()
        val remade = !first && known != remote.gameId
        val marks = s.list("marks").map { it.jsonPrimitive.content }
        val pending = s.strOrNull("pending").takeUnless { first || (!remade && it in marks) }
        assertEquals("pendingAfter", s.strOrNull("pendingAfter"), pending)
        assertEquals("knownAfter", s.str("knownAfter"), remote.gameId)
        val mine = if (remade) own.copy(gameId = remote.gameId) else own
        return merge(if (pending == null) mine else raise(mine, remote), remote, if (first) MergeMode.FIRST else MergeMode.SYNC)
    }

    // ------------------------------------------------------------ questions

    private fun answer(game: LanternGame, fn: String, args: JsonArray, books: Map<String, SagaBook> = emptyMap()): JsonElement {
        fun str(i: Int) = args[i].jsonPrimitive.content
        fun hits() = game.strikes.firstOrNull { it.day == args[0].jsonPrimitive.int && it.task == str(1) }?.hits.orEmpty()
        val top = toJson(game)
        fun pack(id: String) = top.list("packs").first { it.jsonArray[0].jsonPrimitive.content == id }.jsonArray[1].jsonObject
        return when (fn) {
            "earned" -> number(earned(game))
            "spent" -> number(spent(game))
            "balance" -> number(balance(game))
            "damage" -> number(damage(game, str(0), args[1].jsonPrimitive.long))
            "covered" -> number(hits().size)
            "hits" -> json(hits().joinToString(",", "[", "]") { "[${it.strikes},\"${it.target}\",${it.run}]" })
            "activeNow" -> JsonPrimitive(game.activePack()?.id.orEmpty())
            "worn" -> LanternGear.worn(game, books).let { worn -> texts(LanternGear.SLOTS.map { worn[it]?.ref.orEmpty() }) }
            "gearBonus" -> number(LanternGear.bonus(game, books, str(0)))
            "offer" -> texts(LanternGear.offer(game, books.getValue(str(0)), str(0), args[1].jsonPrimitive.long).map { it.id })
            "waitingPick" -> LanternGear.waiting(game, books)?.let { w ->
                JsonArray(listOf(JsonPrimitive(w.pack), number(w.stage), texts(w.offer.map { it.id })))
            } ?: JsonNull
            // Every book of the file has content 1.
            "canPlay" -> JsonPrimitive(canPlay(game, str(0), books[str(0)], 1).id)
            "top" -> top.at(str(0))
            "pack" -> pack(str(0)).at(str(1))
            "story" -> pack(str(0)).obj("story").at(str(1))
            else -> throw AssertionError("unknown question $fn")
        }.let { json(it.toString()) }
    }

    private fun texts(list: List<String>) = JsonArray(list.map { JsonPrimitive(it) })

    private fun number(n: Number): JsonElement = JsonPrimitive(n)

    private fun sameBut(games: Map<String, LanternGame>, name: String, args: JsonArray): JsonElement {
        val path = args[1].jsonArray.map { it.jsonPrimitive }
        val (a, b) = listOf(name, args[0].jsonPrimitive.content).map { without(toJson(games.getValue(it).copy(saved = 0)), path) }
        return JsonPrimitive(a == b)
    }

    private fun without(e: JsonElement, path: List<JsonPrimitive>): JsonElement {
        if (path.isEmpty()) return JsonNull
        val key = path.first()
        return if (e is JsonArray) {
            JsonArray(e.mapIndexed { i, v -> if (i == key.int) without(v, path.drop(1)) else v })
        } else {
            JsonObject(e.jsonObject.mapValues { (k, v) -> if (k == key.content) without(v, path.drop(1)) else v })
        }
    }

    // ------------------------------------------------------------ small

    @Test
    fun smallCases() = run("packs-small") { case ->
        val input = case.obj("in")
        val out = case.obj("out")
        when (case.str("do")) {
            "parse" -> assertEquals(out.str("result"), result(input.at("game").toString()))
            "newGame" -> {
                val game = newGame(input.long("now"), input.str("zone"), input.str("dev"), input.str("gameId"))
                assertEquals(out.str("canon"), canon(game))
                assertEquals(out.at("started").jsonPrimitive.boolean, started(game))
            }
            else -> throw AssertionError("unknown ${case.str("do")}")
        }
    }

    private fun result(text: String, fromFile: Boolean = false) = when (parseLantern(text, fromFile)) {
        is LanternParse.Ok -> "ok"
        LanternParse.Newer -> "newer"
        LanternParse.Damaged -> "damaged"
    }

    // ------------------------------------------------------------ damage and limits

    private val road = """["lantern-road",{"gen":2,"burnt":0,"on":[1,0],"name":[1,"The Lantern Road",""],"gear":[["lamp","wit",1,5,1]],""" +
        """"finds":[[20270110,"button"]],"story":{"epoch":3,"run":2000001,"content":7,"at":0,"dev":"","prologueWalked":0,"walked":0,""" +
        """"spent":0,"burnt":0,"skillUsedStage":0,"allyUsedStage":0,"welcome":false,"open":null,"choices":[],"shades":[],""" +
        """"memories":[],"items":[],"words":[],"new":1},"a":2,"b":3}]"""
    private val moss = """["moss",{"gen":0,"burnt":0,"on":[1,0],"name":[0,"",""],"gear":[],"finds":[],"story":null}]"""
    private val whole = """{"v":2,"gameId":"g","epoch":1,"saved":0,"zone":"UTC","startDay":20270101,"comeback":[0,0],""" +
        """"class":["Mage",0,0],"active":["lantern-road",0],"days":[],"strikeFrom":0,""" +
        """"strikes":[[20270110,"h",[[1,"1",2000001],[1,"moss:1",0],[2,"0",-1]]]],"links":[],"taskLinks":[],""" +
        """"packs":[$road,$moss],"hero":[["hand","lamp",5]],"later":{"x":1}}"""

    private fun changed(old: String, new: String): String = whole.replaceFirst(old, new).also { assertNotEquals(old, whole, it) }

    @Test
    fun `unknown keys and unknown packs are kept`() {
        assertEquals(whole, canon((parseLantern(whole, fromFile = true) as LanternParse.Ok).game))
        assertEquals(whole, canon(game(json(changed(""""a":2,"b":3""", """"b":3,"a":2""")))))
        // On without a story is no damage, but it is not active.
        assertEquals(null, game(json(changed("""["lantern-road",0]""", """["moss",0]"""))).activePack())
        assertEquals(LANTERN_ROAD, game(json(whole)).activePack()?.id)
        val noHero = changed(""","hero":[["hand","lamp",5]]""", "")
        assertEquals(noHero, canon(game(json(noHero))))
        assertEquals(noHero, canon(game(json(changed("""[["hand","lamp",5]]""", "[]")))))
    }

    @Test
    fun `damaged games`() {
        val cases = listOf(
            "gen above the limit" to changed(""""gen":0""", """"gen":1000001"""),
            "negative gen" to changed(""""gen":0""", """"gen":-1"""),
            "run below the gen" to changed(""""run":2000001""", """"run":1999999"""),
            "run above the gen" to changed(""""run":2000001""", """"run":3000000"""),
            "pack id with a capital" to changed("""["moss",{""", """["Moss",{"""),
            "pack id too short" to changed("""["moss",{""", """["mo",{"""),
            "pack id too long" to changed("""["moss",{""", """["${"m".repeat(41)}",{"""),
            "pack id ends in a dash" to changed("""["moss",{""", """["moss-",{"""),
            "pack twice" to changed("$road,$moss", "$moss,$moss"),
            "on is 2" to changed(""""on":[1,0]""", """"on":[2,0]"""),
            "on is true" to changed(""""on":[1,0]""", """"on":[true,0]"""),
            "four hits" to changed("""[2,"0",-1]""", """[2,"0",-1],[1,"1",0]"""),
            "run of a hit below -1" to changed("""[2,"0",-1]""", """[2,"0",-2]"""),
            "negative strikes" to changed("""[2,"0",-1]""", """[-2,"0",-1]"""),
            "task twice on one day" to changed(""""strikes":[""", """"strikes":[[20270110,"h",[]],"""),
            "item twice" to changed("""[["lamp","wit",1,5,1]]""", """[["lamp","wit",1,5,1],["lamp","wit",1,6,2]]"""),
            "find day twice" to changed("""[[20270110,"button"]]""", """[[20270110,"button"],[20270110,"key"]]"""),
            "no class" to changed(""""class":["Mage",0,0],""", ""),
            "class null" to changed("""["Mage",0,0]""", "[null,0,0]"),
            "no active" to changed(""""active":["lantern-road",0],""", ""),
            "no packs" to changed(""""packs":[$road,$moss],""", ""),
            "pack without a story key" to changed(""","story":null""", ""),
            "name without author" to changed("""[0,"",""]""", """[0,""]"""),
            "story without burnt" to changed(""""spent":0,"burnt":0""", """"spent":0"""),
            "no v" to changed(""""v":2,""", ""),
        )
        assertEquals("", cases.filter { result(it.second) != "damaged" }.joinToString { it.first })
        val fine = mapOf(
            "gen at the limit" to changed(""""gen":0""", """"gen":1000000"""),
            "last run of the gen" to changed(""""run":2000001""", """"run":2999999"""),
            "longest pack id" to changed("""["moss",{""", """["${"m".repeat(40)}",{"""),
        )
        assertEquals("", fine.filter { result(it.value) != "ok" }.keys.joinToString())
        assertEquals("newer", result(changed(""""v":2""", """"v":3""")))
    }

    @Test
    fun `high counters are damage only in a file`() {
        val cases = listOf(
            changed(""""gen":0""", """"gen":900001"""),
            changed(""""epoch":1""", """"epoch":900001"""),
            changed(""""epoch":3""", """"epoch":900001"""),
            changed(""""run":2000001""", """"run":2900001"""),
        )
        for (text in cases) {
            assertEquals("ok", result(text))
            assertEquals("damaged", result(text, fromFile = true))
            assertEquals("ok", result(text.replace("900001", "900000"), fromFile = true))
        }
        val first = file("packs-steps.json").list("cases").map { it.jsonObject }.first { it.str("row") == "up-vow" }
        val v1 = first.obj("games").at("a").toString()
        val high = v1.replaceFirst(""""epoch":0""", """"epoch":900001""")
        assertEquals("ok", result(v1, fromFile = true))
        assertEquals("ok", result(high))
        assertEquals("a file of version 1", "damaged", result(high, fromFile = true))
    }

    // ------------------------------------------------------------ what the vector files leave out

    @Test
    fun `changes keep the time of saving when nothing changed`() {
        val game = game(json(whole))
        assertEquals(game, uninstall(game, "fen", 9))
        assertEquals(game, activate(game, "fen", 9))
        assertEquals(game, forget(game, "fen", 9))
        assertEquals("no story yet", game, restartStory(game, "moss", 9))
        assertEquals(9L, uninstall(game, "moss", 9).saved)
        val last = game(json(changed(""""run":2000001""", """"run":2999999""")))
        assertEquals("the last run", last, restartStory(last, LANTERN_ROAD, 9))
        val installed = install(game, LANTERN_ROAD, 1, "The Lantern Road", "", 7, 9)
        assertEquals("already on", game, installed)
    }

    @Test
    fun startedGames() {
        val fresh = newGame(1_800_446_400_000, "UTC", "d", "g")
        assertEquals(false, started(fresh))
        val pack = fresh.pack(LANTERN_ROAD)!!
        val begun = pack.copy(story = pack.story!!.copy(prologueWalked = 1))
        for (p in listOf(begun, pack.copy(gen = 1), pack.copy(on = false), pack.copy(onAt = 1), LanternPack("moss"))) {
            assertEquals("$p", true, started(fresh.withPack(p)))
        }
        assertEquals(true, started(fresh.copy(hero = listOf(LanternLink("skin", "2", 1)))))
    }

    @Test
    fun whatCanBePlayed() {
        val moss = books.getValue("moss")
        val start = install(newGame(1_800_446_400_000, "UTC", "d", "g"), "moss", 1, "Moss", "", 2, 9)
        val pack = start.pack("moss")!!
        fun check(walked: Long = 0, open: String? = null, content: Long = 2, book: SagaBook? = moss): CanPlay {
            val story = pack.story!!.copy(walked = walked, open = open?.let { LanternOpen(it, "road", "1", false) })
            return canPlay(start.withPack(pack.copy(story = story)), "moss", book, content)
        }
        assertEquals(CanPlay.OK, check(walked = 6, open = "p1", content = 3))
        assertEquals("an older book", CanPlay.UPDATE, check(content = 1))
        assertEquals("beyond the road", CanPlay.UPDATE, check(walked = 7))
        assertEquals("a scene of a newer book", CanPlay.UPDATE, check(open = "m9"))
        assertEquals(CanPlay.NO_FILES, check(book = null))
        assertEquals("no story yet", CanPlay.NO_FILES, canPlay(start.withPack(pack.copy(story = null)), "moss", moss, 2))
        assertEquals("not in the game", CanPlay.OFF, canPlay(start, "fen", moss, 2))
        assertEquals("off wins over no files", CanPlay.OFF, canPlay(uninstall(start, "moss", 10), "moss", null, 2))
    }

    @Test
    fun progressLines() {
        val stages = listOf(LanternStage(1, listOf("a", "b"), true), LanternStage(2, listOf("c", "d", "e"), true))
        fun played(id: String, walked: Long) =
            LanternPack(id, name = LanternName(1, "T $id"), story = LanternStory(0, 0, 1, prologueWalked = 1, walked = walked))
        val game = game(json(whole)).copy(
            packs = listOf(
                played("fen", 2), played(LANTERN_ROAD, 5), played("moss", 4), played("off", 1).copy(on = false), LanternPack("new"),
            ),
            active = LanternActive("moss", 1),
        )
        val rows = progressRows(game) { if (it == "moss") null else stages }
        val expected = listOf(
            ProgressRow("moss", "T moss", 0, 4, 0),
            ProgressRow("fen", "T fen", 2, 2, 5),
            ProgressRow(LANTERN_ROAD, "T lantern-road", 2, 5, 5),
        )
        assertEquals(expected, rows)
    }

    @Test
    fun refs() {
        assertEquals("3", ref(LANTERN_ROAD, 3))
        assertEquals("moss:helm", ref("moss", "helm"))
        assertEquals(LANTERN_ROAD to "lamp", splitRef("lamp"))
        assertEquals("moss" to "a:b", splitRef("moss:a:b"))
    }
}
