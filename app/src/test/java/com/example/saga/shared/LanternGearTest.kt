package com.example.saga.shared

import com.example.saga.SagaBook
import com.example.saga.SagaContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * The rules of gear: the cases of `gear.json` that the web app runs too, and some of its own.
 * That file holds games of version 1, so all is in the Lantern Road; packs-gear.json has several packs.
 */
class LanternGearTest {

    private val book: SagaBook = SagaContent.parsePart(File("src/main/assets/${SagaContent.DIR}/gear.json").readText())
    private val books = mapOf(LANTERN_ROAD to book)

    private fun JsonObject.at(key: String): JsonElement = getValue(key)
    private fun JsonObject.str(key: String) = at(key).jsonPrimitive.content
    private fun JsonObject.long(key: String) = at(key).jsonPrimitive.long
    private fun JsonObject.texts(key: String) = at(key).jsonArray.map { it.jsonPrimitive.content }
    private val JsonElement.orNull: JsonObject? get() = if (this is JsonNull) null else jsonObject

    private fun gearRows(e: JsonElement?): List<GearRow> = (e as? JsonArray).orEmpty().map { it.jsonArray }.map { r ->
        GearRow(r[0].jsonPrimitive.content, r[1].jsonPrimitive.content, r[2].jsonPrimitive.long, r[3].jsonPrimitive.long, r[4].jsonPrimitive.long)
    }

    private fun heroRows(e: JsonElement?): List<LanternLink> = (e as? JsonArray).orEmpty().map { it.jsonArray }
        .map { r -> LanternLink(r[0].jsonPrimitive.content, r[1].jsonPrimitive.content, r[2].jsonPrimitive.long) }

    private fun game(
        gear: List<GearRow> = emptyList(),
        hero: List<LanternLink> = emptyList(),
        shades: List<LanternShade> = emptyList(),
        gameId: String = "g",
    ) = up(LanternGameV1(gameId, "UTC", 20260101, 0, LanternStoryV1("d", shades = shades), gear = gear, hero = hero))

    private val LanternGame.road: LanternPack get() = pack(LANTERN_ROAD)!!
    private val LanternGame.gear: List<GearRow> get() = road.gear

    private fun fallen(vararg stages: Long) = stages.map { LanternShade(it, 20, fellBy = "Run") }

    /** The game of a case that gives only the parts that matter. */
    private fun small(case: JsonObject) = game(
        gearRows(case["gear"]),
        heroRows(case["hero"]),
        (case["shades"] as? JsonArray).orEmpty().map { it.jsonArray }.map { (stage, fell) ->
            LanternShade(stage.jsonPrimitive.long, 20, fellBy = if (fell.jsonPrimitive.boolean) "Run" else null)
        },
        case["gameId"]?.jsonPrimitive?.content ?: "g",
    )

    private fun parsed(e: JsonElement): LanternGame = (parseLantern(e) as LanternParse.Ok).game

    private fun run(section: String, check: (JsonObject) -> Unit) {
        val file = checkNotNull(javaClass.getResourceAsStream("/lantern/gear.json")) { "no vector file lantern/gear.json" }
        val all = Json.parseToJsonElement(file.readBytes().toString(Charsets.UTF_8)).jsonObject.at(section).jsonArray.map { it.jsonObject }
        assertTrue("$section has no cases", all.isNotEmpty())
        val failed = all.mapNotNull { case ->
            runCatching { check(case) }.exceptionOrNull()?.let { "${(case["name"] ?: case["text"])?.jsonPrimitive?.content}: $it" }
        }
        assertEquals("$section: ${failed.size} of ${all.size} failed", "", failed.joinToString("\n"))
    }

    private fun hex(rank: ULong) = rank.toString(16).padStart(16, '0')

    // ------------------------------------------------------------ the shared file

    @Test
    fun rankCases() = run("rank") { assertEquals(it.str("hex").lowercase(), hex(LanternGear.rank(it.str("text")))) }

    @Test
    fun offerCases() = run("offer") { case ->
        val owned = case.texts("owned").map { GearRow(it, "might", 1, 0, 0) }
        val offer = LanternGear.offer(game(owned, gameId = case.str("gameId")), book, LANTERN_ROAD, case.long("stage"))
        assertEquals(case.texts("expect"), offer.map { it.id })
    }

    @Test
    fun bonusCases() = run("bonus") {
        assertEquals(it.at("expect").jsonPrimitive.int, LanternGear.bonus(small(it), books, it.str("virtue")))
    }

    @Test
    fun waitingCases() = run("waiting") { case ->
        val waiting = LanternGear.waiting(small(case), books)
        val expect = case.at("expect").orNull
        assertEquals(expect?.let { it.long("stage") to it.texts("offer") }, waiting?.let { w -> w.stage to w.offer.map { it.id } })
    }

    @Test
    fun actCases() = run("act") { case ->
        val before = small(case)
        val args = case.texts("args")
        val now = case.long("now")
        val after = when (val op = case.str("op")) {
            "pick" -> LanternGear.pick(before, books, args[0], now)
            "buy" -> LanternGear.buy(before, books, LANTERN_ROAD, args[0], now)
            "attune" -> LanternGear.attune(before, books, args[0], args[1], now)
            "temper" -> LanternGear.temper(before, books, args[0], now)
            "wear" -> LanternGear.wear(before, books, args[0], args[1], now)
            "look" -> LanternGear.look(before, args[0], args[1], now)
            else -> error("unknown op $op")
        }
        val expect = case.at("expect").orNull?.let {
            before.withPack(before.road.copy(gear = gearRows(it.at("gear")))).copy(hero = heroRows(it.at("hero")), saved = now).sorted()
        }
        assertEquals(expect?.let(::canon), after?.let(::canon))
    }

    @Test
    fun mergeCases() = run("merge") {
        val merged = merge(parsed(it.at("own")), parsed(it.at("other")), MergeMode.valueOf(it.str("mode")))
        assertEquals(common(parsed(it.at("expect"))), common(merged))
    }

    @Test
    fun replaceCases() = run("replace") {
        val own = it.at("own").orNull?.let(::parsed)
        val result = replaceGame(own, parsed(it.at("copy")), it.long("now"), "NEW", ZoneId.of("UTC"))
        assertEquals(common(parsed(it.at("expect"))), common(result))
    }

    @Test
    fun canonCases() = run("canon") {
        // The texts are of version 1: they must say the same game.
        val game = parsed(it.at("game"))
        assertEquals(canon((parseLantern(it.str("text")) as LanternParse.Ok).game), canon(game))
        assertEquals("read again", canon(game), canon((parseLantern(canon(game)) as LanternParse.Ok).game))
    }

    @Test
    fun damagedCases() = run("damaged") { assertEquals(LanternParse.Damaged, parseLantern(it.at("game"))) }

    // ------------------------------------------------------------ own cases

    @Test
    fun theCatalogueHasEverySlotAndVirtueOnce() {
        val (rares, commons) = book.gear.partition { it.rare }
        val all = LanternGear.SLOTS.flatMap { slot -> listOf("might", "wit", "grit", "heart").map { slot to it } }
        assertEquals(all.toSet(), commons.map { it.slot to it.virtue }.toSet())
        assertEquals(listOf(16, 4, 20), listOf(commons.size, rares.size, book.gear.map { it.id }.toSet().size))
        assertTrue(rares.all { it.slot to it.virtue in all })
    }

    /** The numbers and offers here come from a separate calculation. */
    @Test
    fun ranksAndOffers() {
        assertEquals(
            listOf("f52a15e9a9b5e89b", "02c0bdbf481420f8", "6b8c500cb095162d"),
            listOf("", "a", "\u00e9\u20ac").map { hex(LanternGear.rank(it)) },
        )
        fun offer(id: String, stage: Long, owned: List<String> = emptyList()) =
            LanternGear.offer(game(owned.map { GearRow(it, "wit", 1, 0, 0) }, gameId = id), book, LANTERN_ROAD, stage).map { it.id }
        assertEquals(listOf("patched_cloak", "field_wreath", "porch_lute"), offer("g", 1))
        assertEquals("every fourth stage", listOf("small_hours_crown", "ferry_rope", "long_mile_bow"), offer("g", 4))
        assertEquals("a lucky stage", listOf("moon_mirror", "neighbour_shawl", "question_staff"), offer("h", 3))
        val commons = book.gear.filter { !it.rare }.map { it.id }
        assertEquals("rares fill up", listOf("first_promise", "moon_mirror", "dusk_cloak"), offer("g", 1, commons))
        assertEquals(
            "one slot left", listOf("patched_cloak", "map_cloak", "first_promise"),
            offer("g", 1, commons.filter { !it.endsWith("_cloak") }),
        )
        assertEquals("nothing left", emptyList<String>(), offer("g", 4, book.gear.map { it.id }))
    }

    @Test
    fun picksComeOneAfterTheOther() {
        val shades = fallen(2, 1) + LanternShade(3, 20)
        val game = game(shades = shades)
        assertNull("not in the offer", LanternGear.pick(game, books, "map_cloak", 5))
        val first = LanternGear.pick(game, books, "patched_cloak", 5)!!
        assertEquals(listOf(GearRow("patched_cloak", "grit", 1, 5, 1)), first.gear)
        assertEquals("the empty slot takes it", listOf(LanternLink("cloak", "patched_cloak", 5)), first.hero)
        assertEquals(2L, LanternGear.waiting(first, books)!!.stage)
        assertNull("a second tap", LanternGear.pick(first, books, "patched_cloak", 6))
        val second = LanternGear.pick(first, books, LanternGear.waiting(first, books)!!.offer[0].id, 6)!!
        assertNull("the third Shade stands", LanternGear.waiting(second, books))
        assertEquals("the story does not move", game.road.story, second.road.story)
    }

    @Test
    fun aRareItemCountsTwoAndIsNotForSale() {
        val game = game(shades = fallen(4))
        val got = LanternGear.pick(game, books, "small_hours_crown", 5)!!
        assertEquals(2, LanternGear.bonus(got, books, "heart"))
        assertNull(LanternGear.temper(got, books, "small_hours_crown", 6))
        assertNull(LanternGear.buy(game, books, LANTERN_ROAD, "moon_mirror", 5))
    }

    @Test
    fun theBonusEndsAtTwoAndNeedsAnOwnedItemInItsSlot() {
        val gear = listOf("kettle_hammer", "barn_door_shield", "soup_pot_helm").map { GearRow(it, "might", 1, 0, 0) } + GearRow("gone", "might", 9, 0, 0)
        val all = game(gear, listOf("hand" to "kettle_hammer", "off" to "barn_door_shield", "head" to "soup_pot_helm").map { LanternLink(it.first, it.second, 0) })
        assertEquals(2, LanternGear.bonus(all, books, "might"))
        assertEquals(0, LanternGear.bonus(all, books, "wit"))
        for (value in listOf("", "gone", "map_cloak", "soup_pot_helm")) {
            assertEquals("'$value' in the hand", 0, LanternGear.bonus(all.copy(hero = listOf(LanternLink("hand", value, 0))), books, "might"))
        }
    }

    @Test
    fun changesNeverGoBackInTime() {
        val game = game(listOf(GearRow("star_hat", "wit", 1, 100, 0)), listOf(LanternLink("head", "star_hat", 200)))
        assertEquals(GearRow("star_hat", "grit", 1, 101, 0), LanternGear.attune(game, books, "star_hat", "grit", 5)!!.gear.single())
        assertEquals(GearRow("star_hat", "wit", 2, 101, 0), LanternGear.temper(game, books, "star_hat", 5)!!.gear.single())
        assertEquals(LanternLink("head", "", 201), LanternGear.wear(game, books, "head", "", 5)!!.hero.single())
        assertNull(LanternGear.attune(game, books, "star_hat", "wit", 5))
        assertNull(LanternGear.attune(game, books, "star_hat", "luck", 5))
        assertNull("wrong slot", LanternGear.wear(game, books, "hand", "star_hat", 5))
        assertNull("not owned", LanternGear.wear(game, books, "hand", "porch_lute", 5))
        assertNull(LanternGear.wear(game, books, "skin", "", 5))
    }

    @Test
    fun looksTakeOnlyWhatIsInTheTable() {
        val hero = listOf("skin" to "7", "hair" to "0", "haircolor" to "03", "face" to "3").map { LanternLink(it.first, it.second, 0) }
        assertEquals(mapOf("skin" to 2, "hair" to 0, "haircolor" to 2, "face" to 3), LanternGear.looks(game(hero = hero)))
        for ((key, value) in listOf("skin" to "0", "hair" to "6", "face" to "", "hand" to "1", "nose" to "1")) {
            assertNull("$key $value", LanternGear.look(game(), key, value, 5))
        }
        assertEquals(LanternLink("hair", "0", 5), LanternGear.look(game(), "hair", "0", 5)!!.hero.single())
        // Six faces: the last one is saved and read back, there is no seventh.
        val laughing = LanternGear.look(game(), "face", "6", 5)!!
        assertEquals(LanternLink("face", "6", 5), laughing.hero.single())
        assertEquals(6, LanternGear.looks(laughing).getValue("face"))
        assertNull(LanternGear.look(game(), "face", "7", 5))
    }

    @Test
    fun theTextHasHeroRowsOnlyWhenThereAreSome() {
        val plain = canon(game())
        assertTrue(plain.contains("\"gear\":[]") && !plain.contains("\"hero\""))
        val row = """["star_hat","wit",1,5,0]"""
        val text = plain.replace("\"gear\":[]", "\"gear\":[$row]").dropLast(1) + ""","hero":[["hair","0",6]]}"""
        assertEquals(text, canon((parseLantern(text) as LanternParse.Ok).game))
        assertEquals("an empty list goes", plain, canon((parseLantern(plain.dropLast(1) + ""","hero":[]}""") as LanternParse.Ok).game))
        for (bad in listOf("null", "{}", "[$row,$row]", """[["star_hat","wit",0,5,0]]""", """[["star_hat","wit",1,-1,0]]""", """[["star_hat","wit",1,5]]""")) {
            assertEquals(bad, LanternParse.Damaged, parseLantern(plain.replace("\"gear\":[]", "\"gear\":$bad")))
        }
    }

    /** Items of a pack beside the Lantern Road: named by [ref], and only while the pack is on. */
    @Test
    fun itemsOfAnotherPack() {
        val hat = book.gearInfo("star_hat")!!
        val all = books + ("moss" to SagaBook(gear = listOf(hat, hat.copy(id = "rare_hat", rare = true))))
        val base = game(listOf(GearRow("rain_hood", "grit", 1, 0, 0)), listOf(LanternLink("head", "rain_hood", 0)))
        val game = install(base, "moss", 1, "Moss", "Ann", 1, 5)
        assertEquals(listOf("star_hat"), LanternGear.shop(game, all, "moss").map { it.id })
        assertEquals("no files here", emptyList<Any>(), LanternGear.shop(game, books, "moss"))
        assertEquals("not installed", emptyList<Any>(), LanternGear.shop(base, all, "moss"))
        val got = LanternGear.buy(game, all, "moss", "star_hat", 6)!!
        assertEquals("the head is taken", base.hero, got.hero)
        assertEquals("the same id in two packs", base.gear, got.gear)
        assertTrue(LanternGear.shop(got, all, LANTERN_ROAD).any { it.id == "star_hat" })
        assertNull(LanternGear.buy(got, all, "moss", "star_hat", 7))
        assertNull("a bare id is of the Lantern Road", LanternGear.wear(got, all, "head", "star_hat", 7))
        val worn = LanternGear.wear(got, all, "head", "moss:star_hat", 7)!!
        assertEquals(1, LanternGear.bonus(worn, all, "wit"))
        assertNull(LanternGear.temper(worn, all, "star_hat", 8))
        val better = LanternGear.attune(LanternGear.temper(worn, all, "moss:star_hat", 8)!!, all, "moss:star_hat", "grit", 9)!!
        assertEquals(listOf(GearRow("star_hat", "grit", 2, 9, 0)), better.pack("moss")!!.gear)
        assertEquals(base.gear, better.gear)
        val off = uninstall(better, "moss", 10)
        assertNull(LanternGear.attune(off, all, "moss:star_hat", "wit", 11))
        assertNull("no files here", LanternGear.attune(better, books, "moss:star_hat", "wit", 11))
        assertNull("no files here", LanternGear.temper(got, books, "moss:star_hat", 11))
        assertNull(LanternGear.wear(off, all, "head", "moss:star_hat", 11))
        assertNull(LanternGear.buy(off, all, "moss", "star_hat", 11))
        assertEquals(listOf(LANTERN_ROAD to "rain_hood"), LanternGear.owned(off, all).map { it.pack to it.info.id })
    }

    @Test
    fun gearStaysWhicheverStoryWins() {
        val mine = game(listOf(GearRow("star_hat", "wit", 1, 5, 0), GearRow("rain_hood", "grit", 2, 5, 0)))
        val theirs = game(listOf(GearRow("star_hat", "grit", 1, 6, 0), GearRow("rain_hood", "grit", 1, 5, 3)), listOf(LanternLink("head", "star_hat", 5)))
            .let { g -> g.copy(epoch = 1, packs = listOf(g.road.copy(story = g.road.story!!.copy(epoch = 1)))) }
        // The paid level of one and the Shade of the other stay.
        val both = listOf(GearRow("rain_hood", "grit", 2, 5, 3), GearRow("star_hat", "grit", 1, 6, 0))
        for (mode in MergeMode.entries) assertEquals(mode.name, both to theirs.hero, merge(mine, theirs, mode).let { it.gear to it.hero })
        assertEquals("replace", both to theirs.hero, replaceGame(mine, theirs, 9, "NEW", ZoneId.of("UTC")).let { it.gear to it.hero })
    }
}
