package com.example.saga

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.saga.shared.GearRow
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGear
import com.example.saga.ui.HeroArt
import com.example.saga.ui.HeroShape
import com.example.saga.ui.LookRows
import com.example.saga.ui.LocalScreenText
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaScreen
import com.example.saga.ui.ScreenText
import com.example.saga.ui.heroDescription
import com.example.saga.ui.HeroLayer
import com.example.saga.ui.itemLayers
import com.example.saga.ui.parsePackLayers
import com.example.saga.ui.layers
import com.example.saga.ui.parseHeroArt
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.zip.ZipInputStream

/** The gear page and the order and colours of the hero's drawing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaGearTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private val hammer = GearInfo("hammer", "hand", "might", name = "Hammer", text = "It mends pots.")
    private val lute = GearInfo("lute", "hand", "heart", name = "Lute", text = "Three strings.")
    private val hat = GearInfo("hat", "head", "wit", name = "Star Hat", text = "It points up.")
    private val crown = GearInfo("crown", "head", "grit", rare = true, name = "Crown", text = "It glows.")
    private val hammerRow = GearRow("hammer", "might", 1, 1, 1)

    private val gear = GearView(
        hero = HeroLook("Bard", mapOf("hand" to LanternGear.Owned(LANTERN_ROAD, hammer, hammerRow)), mapOf("skin" to 2, "hair" to 1, "haircolor" to 2, "face" to 1)),
        bonus = mapOf(Virtue.MIGHT to 1, Virtue.WIT to 0, Virtue.GRIT to 2, Virtue.HEART to 0),
        owned = mapOf("hand" to listOf(OwnedGear(LANTERN_ROAD, hammer, hammerRow, worn = true), OwnedGear(LANTERN_ROAD, lute, GearRow("lute", "heart", 2, 1, 0), worn = false))),
        shop = listOf(ShopGear(LANTERN_ROAD, hat)),
        gold = 100.0,
    )

    private val calls = mutableListOf<String>()
    private val actions = SagaActions(
        pickGear = { _, stage, id -> calls += "pick $stage $id" },
        wearGear = { slot, item -> calls += "wear $slot $item" },
        look = { key, value -> calls += "look $key $value" },
        buyGear = { pack, id -> calls += if (pack == LANTERN_ROAD) "buy $id" else "buy $pack $id" },
        attuneGear = { item, virtue -> calls += "attune $item $virtue" },
        temperGear = { calls += "temper $it" },
        say = { calls += "say $it" },
    )

    private fun show(gear: GearView = this.gear, say: ScreenText? = null, paying: () -> Boolean = { false }) {
        rule.setContent {
            CompositionLocalProvider(LocalScreenText provides say) {
                SagaScreen(SagaView(ready = true, classId = "Bard", gear = gear), SagaBook(), actions, onClose = {}, paying = paying())
            }
        }
        tap("saga_gear")
    }

    private fun tap(tag: String) {
        val node = rule.onNodeWithTag(tag)
        // The page tabs sit in a fixed bar, which has nothing to scroll.
        if (tag !in setOf("saga_hero", "saga_gear", "saga_chronicle")) node.performScrollTo()
        node.performClick()
        rule.waitForIdle()
    }

    /** In the question, which is a window of its own. */
    private fun answer(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    // ------------------------------------------------------------ the page

    @Test fun `the page shows what the gear gives and the gold`() {
        show(gear.copy(gold = 100.456))
        rule.onNodeWithTag("saga_gear_bonus").performScrollTo().assertIsDisplayed().assertTextEquals("Your gear on a roll: Might +1, Grit +2")
        rule.onNodeWithTag("saga_gear_gold").assertTextEquals("Your gold: 100.45")
        rule.onNodeWithText("Heart +2").performScrollTo().assertIsDisplayed()
    }

    @Test fun `the gear page speaks Slovak`() {
        show(say = ScreenText("sk", ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText())))
        rule.onNodeWithTag("saga_gear_bonus").performScrollTo().assertTextEquals("Tvoj výstroj pri hode: Sila +1, Húževnatosť +2")
        rule.onNodeWithTag("saga_gear_gold").assertTextEquals("Tvoje zlato: 100")
        rule.onNodeWithContentDescription("Odložiť: Hammer").assertExists()
        rule.onNodeWithContentDescription("Nosiť: Lute").assertExists()
    }

    @Test fun `without gear the page says so`() {
        show(GearView())
        rule.onNodeWithText("Your gear on a roll: Nothing yet").assertExists()
        rule.onNodeWithText("Nothing yet. A fallen Shade leaves something behind.").assertExists()
        tap("saga_shop")
        rule.onNodeWithText("Nothing left to buy.").performScrollTo().assertIsDisplayed()
    }

    @Test fun `a waiting pick can be taken`() {
        show(gear.copy(waiting = GearPick(LANTERN_ROAD, 4, "The Fogling", listOf(crown, hat))))
        rule.onNodeWithText("The Fogling left something behind. Pick one.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Grit +2, rare").assertExists()
        rule.onNodeWithContentDescription("Take this one: Crown").assertExists()
        tap("saga_take_crown")
        assertEquals(listOf("pick 4 crown"), calls)
    }

    @Test fun `wear and take off`() {
        show()
        tap("saga_wear_hammer")
        tap("saga_wear_lute")
        assertEquals(listOf("wear hand null", "wear hand lute"), calls)
    }

    @Test fun `the look is picked from small choices`() {
        show()
        rule.onNodeWithTag("saga_look_hair_1").assertDoesNotExist()
        tap("saga_look")
        rule.onNodeWithTag("saga_look_hair_1").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("saga_look_hair_2").assertIsNotSelected()
        rule.onNodeWithContentDescription("Hair 2 of 5").assertExists()
        rule.onNodeWithContentDescription("Hair: None").assertExists()
        tap("saga_look_hair_0")
        tap("saga_look_skin_6")
        assertEquals(listOf("look hair 0", "look skin 6"), calls)
    }

    @Test fun `six faces are offered and the sixth can be picked`() {
        show()
        tap("saga_look")
        (1..6).forEach { rule.onNodeWithContentDescription("Face $it of 6").assertExists() }
        rule.onNodeWithTag("saga_look_face_7").assertDoesNotExist()
        tap("saga_look_face_6")
        assertEquals(listOf("look face 6"), calls)
    }

    @Test fun `the looks are pictures with the art and numbers without it`() {
        var art by mutableStateOf<HeroArt?>(null)
        rule.setContent { Column { LookRows(gear.hero, art) { _, _ -> } } }
        fun picture(tag: String) = rule.onNodeWithTag("saga_look_picture_$tag", useUnmergedTree = true)
        fun mark(tag: String) = rule.onNodeWithTag("saga_look_mark_$tag", useUnmergedTree = true)
        fun names() {
            val rows = listOf("Skin" to 6, "Hair" to 5, "Hair colour" to 6, "Face" to 6)
            rows.forEach { (look, last) -> (1..last).forEach { rule.onNodeWithContentDescription("$look $it of $last").assertExists() } }
            rule.onNodeWithContentDescription("Hair: None").assertExists()
        }
        fun marked() {
            listOf("skin_2", "hair_1", "haircolor_2", "face_1").forEach {
                rule.onNodeWithTag("saga_look_$it").assertIsSelected()
                mark(it).assertExists()
            }
            rule.onNodeWithTag("saga_look_face_2").assertIsNotSelected()
            mark("face_2").assertDoesNotExist()
        }
        names()
        marked()
        picture("face_6").assertDoesNotExist()
        rule.onNodeWithTag("saga_look_face_6").assertTextEquals("6")
        rule.onNodeWithTag("saga_look_hair_0").assertTextEquals("None")
        art = parseHeroArt(artJson())
        rule.waitForIdle()
        names()
        marked()
        listOf("skin_6", "hair_0", "haircolor_6", "face_6").forEach { picture(it).assertExists() }
        rule.onAllNodesWithText("6", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithText("None", useUnmergedTree = true).assertCountEquals(0)
    }

    // ------------------------------------------------------------ gold

    @Test fun `buying asks once and pays once`() {
        show()
        rule.onNodeWithTag("saga_buy_hat").assertDoesNotExist()
        tap("saga_shop")
        tap("saga_buy_hat")
        rule.onNodeWithText("Buy Star Hat for 40 gold?").assertIsDisplayed()
        answer("saga_pay_no")
        rule.onNodeWithTag("saga_pay").assertDoesNotExist()
        assertEquals("Cancel changes nothing", emptyList<String>(), calls)
        tap("saga_buy_hat")
        answer("saga_pay_yes")
        rule.onNodeWithTag("saga_pay").assertDoesNotExist()
        assertEquals(listOf("buy hat"), calls)
    }

    @Test fun `the forge asks too`() {
        show()
        tap("saga_forge_hammer")
        rule.onNodeWithTag("saga_attune_hammer_might").assertDoesNotExist()
        tap("saga_attune_hammer_grit")
        rule.onNodeWithText("Change Hammer to Grit for 20 gold?").assertIsDisplayed()
        answer("saga_pay_yes")
        tap("saga_temper_hammer")
        rule.onNodeWithText("Temper Hammer to +2 for 80 gold?").assertIsDisplayed()
        answer("saga_pay_yes")
        assertEquals(listOf("attune hammer grit", "temper hammer"), calls)
        tap("saga_forge_lute")
        rule.onNodeWithTag("saga_attune_lute_wit").assertExists()
        rule.onNodeWithTag("saga_temper_lute").assertDoesNotExist()
    }

    @Test fun `too little gold is said and nothing is asked`() {
        show(gear.copy(gold = 39.99))
        tap("saga_shop")
        tap("saga_buy_hat")
        rule.onNodeWithTag("saga_pay").assertDoesNotExist()
        assertEquals(listOf("say Not enough gold"), calls)
    }

    @Test fun `while a payment runs no other one can start`() {
        var paying by mutableStateOf(false)
        show { paying }
        tap("saga_shop")
        tap("saga_forge_hammer")
        val payments = listOf("saga_buy_hat", "saga_attune_hammer_wit", "saga_temper_hammer")
        payments.forEach { rule.onNodeWithTag(it).assertIsEnabled() }
        paying = true
        rule.waitForIdle()
        payments.forEach { rule.onNodeWithTag(it).assertIsNotEnabled() }
        rule.onNodeWithTag("saga_wear_lute").assertIsEnabled()
    }

    // ------------------------------------------------------------ screens

    @Test fun `open parts and the question stay through a rotation`() {
        val restore = StateRestorationTester(rule)
        restore.setContent { SagaScreen(SagaView(ready = true, gear = gear), SagaBook(), actions, onClose = {}) }
        tap("saga_gear")
        tap("saga_look")
        tap("saga_shop")
        tap("saga_forge_hammer")
        tap("saga_buy_hat")
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("saga_look_face_1").assertExists()
        rule.onNodeWithTag("saga_temper_hammer").assertExists()
        rule.onNodeWithTag("saga_buy_hat").assertExists()
        rule.onNodeWithText("Buy Star Hat for 40 gold?").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `a small screen with large text has room for every button`() {
        rule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
                SagaScreen(SagaView(ready = true, embers = 3, gear = gear), SagaBook(), actions, onClose = {})
            }
        }
        val pages = listOf("saga_hero", "saga_gear", "saga_chronicle")
        tap("saga_gear")
        tap("saga_look")
        tap("saga_shop")
        tap("saga_forge_hammer")
        val controls = listOf("saga_look_hair_0", "saga_look_skin_6", "saga_wear_hammer", "saga_attune_hammer_heart", "saga_temper_hammer", "saga_buy_hat")
        for (tag in pages + controls) {
            val node = rule.onNodeWithTag(tag).apply { if (tag !in pages) performScrollTo() }.assertIsDisplayed()
            node.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("$tag at $bounds", bounds.left >= 0.dp && bounds.right <= 320.dp)
        }
    }

    @Test fun `the hero is described by what is worn`() {
        assertEquals("Your hero, wearing Hammer", heroDescription(ScreenText.ENGLISH, gear))
        assertEquals("Your hero", heroDescription(ScreenText.ENGLISH, GearView()))
    }

    // ------------------------------------------------------------ the drawing

    /** Every list of every layer has one shape, so a shape stands for its place. */
    private fun artJson(fill: (layer: String) -> String = { "#010203" }): String {
        fun rows(keys: List<String>, digit: Int) = keys.joinToString(",") { """"$it": ["#$digit${digit}0000", "#$digit${digit}1111", "#$digit${digit}2222"]""" }
        val six = (1..6).map { "$it" }
        val names = listOf("body", "face1", "face2", "hair1", "outfit_Bard", "outfit_none", "hammer", "shield", "hat", "cape",
            "hand_l_open", "hand_l_fist", "hand_r_open", "hand_r_fist", "book", "hand_l_book")
        val layers = names.joinToString(",") { name ->
            val shapes = """[{"d": "M0 0L10 0A5 5 0 0 1 10 10Z", "f": "${fill(name)}", "s": "skin1", "w": 2, "o": 0.5}]"""
            """"$name": {"box": [1, 2, 30, 40], "back": $shapes, "front": $shapes, "trim": $shapes}"""
        }
        return """{"v": 1, "size": [200, 250], "colors": {"skin": {${rows(six, 1)}}, "haircolor": {${rows(six, 2)}},
            "virtue": {${rows(Virtue.entries.map { it.id }, 3)}}}, "layers": {$layers}}"""
    }

    private fun HeroArt.nameOf(shape: HeroShape): String = nameOfOrNull(shape)!!

    private fun HeroArt.nameOfOrNull(shape: HeroShape): String? = layers.firstNotNullOfOrNull { (name, layer) ->
        when {
            layer.back.any { it === shape } -> "$name back"
            layer.front.any { it === shape } -> name
            layer.trim.any { it === shape } -> "$name trim"
            else -> null
        }
    }

    /** [row] as a worn item of [pack]. */
    private fun worn(row: GearRow, slot: String, pack: String = LANTERN_ROAD) =
        LanternGear.Owned(pack, GearInfo(row.item, slot, row.virtue, name = row.item, text = ""), row)

    private val worn = linkedMapOf(
        "hand" to worn(GearRow("hammer", "might", 2, 1, 1), "hand"),
        "off" to worn(GearRow("shield", "wit", 1, 1, 1), "off"),
        "head" to worn(GearRow("hat", "grit", 2, 1, 1), "head"),
        "cloak" to worn(GearRow("cape", "heart", 1, 1, 1), "cloak"),
    )

    @Test fun `the layers lie in the order of the plan`() {
        val art = parseHeroArt(artJson())
        assertEquals(
            listOf(
                "cape back", "hair1 back", "shield back", "hammer back", "hat back",
                "body", "hand_l_fist", "hand_r_fist", "outfit_Bard", "cape", "face2", "hair1", "hat", "hat trim", "shield", "hammer", "hammer trim",
            ),
            layers(art, HeroLook("Bard", worn, mapOf("face" to 2))).map { art.nameOf(it.shape) },
        )
    }

    @Test fun `an item with its own grip is held with it, but only the one of the Lantern Road`() {
        val art = parseHeroArt(artJson())
        val book = GearRow("book", "wit", 1, 1, 1)
        fun hands(pack: String, packs: Map<String, Map<String, HeroLayer>> = emptyMap()) =
            layers(art, HeroLook(null, mapOf("off" to worn(book, "off", pack))), packs).map { art.nameOfOrNull(it.shape) }.filter { it?.startsWith("hand_") == true }
        assertEquals(listOf("hand_l_book", "hand_r_open"), hands(LANTERN_ROAD))
        val moss = mapOf("moss" to mapOf("book" to sampleLayers("good-moss").getValue("hat")))
        assertEquals("a book of another story", listOf("hand_l_fist", "hand_r_open"), hands("moss", moss))
    }

    @Test fun `no class, no hair and an unknown item`() {
        val art = parseHeroArt(artJson())
        val look = HeroLook(null, mapOf("hand" to worn(GearRow("from_the_future", "might", 1, 1, 1), "hand")), mapOf("hair" to 0))
        assertEquals("a hand without a drawn item is open", listOf("body", "hand_l_open", "hand_r_open", "outfit_none", "face1"), layers(art, look).map { art.nameOf(it.shape) })
        assertTrue("outfit_none" in layers(art, look.copy(classId = "Baker")).map { art.nameOf(it.shape) })
    }

    @Test fun `an item of another story is not drawn as one of the Lantern Road`() {
        val art = parseHeroArt(artJson())
        val look = HeroLook(null, mapOf("hand" to worn(GearRow("hammer", "might", 2, 1, 1), "hand", "lost-bell")), mapOf("hair" to 0))
        assertEquals(listOf("body", "hand_l_open", "hand_r_open", "outfit_none", "face1"), layers(art, look).map { art.nameOf(it.shape) })
    }

    @Test fun `the same item of two stories stays apart`() {
        val other = OwnedGear("lost-bell", hammer.copy(name = "Bell Hammer"), GearRow("hammer", "might", 1, 1, 0), worn = false)
        show(gear.copy(owned = mapOf("hand" to gear.owned.getValue("hand") + other), shop = gear.shop + ShopGear("lost-bell", hat.copy(name = "Bell Hat"))))
        tap("saga_wear_lost-bell:hammer")
        tap("saga_forge_lost-bell:hammer")
        rule.onNodeWithTag("saga_temper_hammer").assertDoesNotExist()
        tap("saga_temper_lost-bell:hammer")
        rule.onNodeWithText("Temper Bell Hammer to +2 for 80 gold?").assertIsDisplayed()
        answer("saga_pay_yes")
        tap("saga_shop")
        tap("saga_buy_lost-bell:hat")
        rule.onNodeWithText("Buy Bell Hat for 40 gold?").assertIsDisplayed()
        answer("saga_pay_yes")
        assertEquals(listOf("wear hand lost-bell:hammer", "temper lost-bell:hammer", "buy lost-bell hat"), calls)
    }

    @Test fun `colour words are the look and the item's virtue`() {
        val art = parseHeroArt(
            artJson {
                when (it) {
                    "body" -> "skin0"
                    "hair1" -> "hair2"
                    "hammer" -> "v1"
                    else -> "#010203"
                }
            },
        )
        val painted = layers(art, HeroLook("Bard", worn)).associateBy { art.nameOf(it.shape) }
        assertEquals(Color(0xFF110000), painted.getValue("body").fill)
        assertEquals(Color(0xFF111111), painted.getValue("body").stroke)
        assertEquals(Color(0xFF222222), painted.getValue("hair1").fill)
        assertEquals(Color(0xFF331111), painted.getValue("hammer").fill)
        assertEquals(Color(0xFF010203), painted.getValue("face1").fill)
        assertEquals(0.5f, painted.getValue("body").shape.opacity)
    }

    /** The layers of the `hero.json` of a sample package. */
    private fun sampleLayers(name: String): Map<String, HeroLayer> =
        ZipInputStream(javaClass.getResourceAsStream("/lantern/samples/$name.questapack")!!).use { zip ->
            while (zip.nextEntry!!.name != "hero.json") Unit
            parsePackLayers(Json.parseToJsonElement(zip.readBytes().decodeToString()) as JsonObject)
        }

    @Test fun `a layer of a package lies where its item is worn`() {
        val art = parseHeroArt(artJson())
        val moss = sampleLayers("good-moss")
        val look = HeroLook("Bard", mapOf("head" to worn(GearRow("hat", "wit", 2, 1, 1), "head", "moss")), mapOf("hair" to 0))
        val painted = layers(art, look, mapOf("moss" to moss))
        assertEquals("on top of the face", moss.getValue("hat").front.single(), painted.last().shape)
        assertEquals("the hat of the Lantern Road stays away", listOf("body", "hand_l_open", "hand_r_open", "outfit_Bard", "face1"), painted.dropLast(1).map { art.nameOf(it.shape) })
        assertEquals("in the colour of its virtue", art.virtue.getValue("wit")[0], painted.last().fill)
    }

    @Test fun `gear named body does not hit the body of the hero`() {
        val art = parseHeroArt(artJson())
        val body = sampleLayers("good-gear-body")
        val look = HeroLook(null, mapOf("cloak" to worn(GearRow("body", "heart", 1, 1, 1), "cloak", "moss-body")), mapOf("hair" to 0))
        val painted = layers(art, look, mapOf("moss-body" to body))
        assertEquals("behind the hero", body.getValue("body").back.single(), painted.first().shape)
        assertEquals(listOf("body", "hand_l_open", "hand_r_open", "outfit_none", "face1"), painted.drop(1).map { art.nameOf(it.shape) })
        assertEquals("without its layers it is not drawn", 5, layers(art, look).size)
    }

    @Test fun `two packages with the same item id keep their own drawing`() {
        val art = parseHeroArt(artJson())
        val packs = mapOf("moss" to sampleLayers("good-moss"), "fern" to sampleLayers("good-moss"))
        fun drawn(pack: String) =
            layers(art, HeroLook(null, mapOf("head" to worn(GearRow("hat", "wit", 1, 1, 1), "head", pack))), packs).last().shape
        assertEquals(packs.getValue("moss").getValue("hat").front.single(), drawn("moss"))
        assertEquals(packs.getValue("fern").getValue("hat").front.single(), drawn("fern"))
    }

    @Test fun `gear of another story than the active one says from where`() {
        val moss = GearInfo("hat", "head", "wit", name = "Rain Hat", text = "Dry.")
        val owned = mapOf(
            "hand" to listOf(OwnedGear(LANTERN_ROAD, hammer, GearRow("hammer", "might", 1, 1, 0), worn = false)),
            "head" to listOf(OwnedGear("moss", moss, GearRow("hat", "wit", 1, 1, 0), worn = false)),
        )
        rule.setContent {
            SagaScreen(SagaView(ready = true, pack = "moss", gear = GearView(owned = owned)), SagaBook(), SagaActions(), onClose = {})
        }
        rule.onNodeWithTag("saga_gear").performClick()
        rule.onNodeWithText("From The Lantern Road").assertExists()
        rule.onAllNodesWithText("From ", substring = true).assertCountEquals(1)
    }

    @Test fun `an item alone has its gold edge from level 2`() {
        val art = parseHeroArt(artJson())
        val layer = art.layers.getValue("hammer")
        fun names(level: Long) = itemLayers(art, layer, "wit", level).map { art.nameOf(it.shape) }
        assertEquals(listOf("hammer back", "hammer"), names(1))
        assertEquals(listOf("hammer back", "hammer", "hammer trim"), names(2))
    }

    @Test fun `a damaged drawing is refused`() {
        val good = artJson()
        listOf(
            "", "{}", good.replace("\"v\": 1", "\"v\": 2"), good.replace("skin1", "skin7"),
            good.replace("#010203", "red"), good.replace("[1, 2, 30, 40]", "[1, 2]"),
        ).forEach { assertThrows(it.take(40), Exception::class.java) { parseHeroArt(it) } }
    }

    @Test fun `the real drawing has every layer`() {
        val file = File("src/main/assets/saga/hero-art.json")
        assumeTrue("not drawn yet", file.exists())
        val art = parseHeroArt(file.readText())
        val book = SagaContent.load(listOf(File("src/main/assets/${SagaContent.DIR}/gear.json").readText()))
        assertTrue(book.gear.isNotEmpty())
        val looks = (1..5).map { "hair$it" } + (1..6).map { "face$it" } +
            listOf("hand_l_open", "hand_l_fist", "hand_r_open", "hand_r_fist") +
            listOf("margin_book", "ferry_rope", "window_lantern", "moon_mirror").map { "hand_l_$it" } +
            listOf("kettle_hammer", "question_staff", "first_promise", "porch_lute").map { "hand_r_$it" }
        val outfits = listOf("Warrior", "Mage", "Ranger", "Bard", "none").map { "outfit_$it" }
        assertEquals(emptyList<String>(), (listOf("body") + looks + outfits + book.gear.map { it.id }).filter { it !in art.layers })
        book.gear.forEach { assertNotNull(it.id, art.layers.getValue(it.id).box) }
        assertEquals("every slot is known", emptyList<String>(), book.gear.map { it.slot }.filter { it !in LanternGear.SLOTS })
        // Every colour word finds its colour.
        val everything = book.gear.map { HeroLook("Mage", mapOf(it.slot to LanternGear.Owned(LANTERN_ROAD, it, GearRow(it.id, it.virtue, 2, 1, 1)))) }.flatMap { layers(art, it) }
        assertTrue(everything.all { (it.shape.fill == null) == (it.fill == null) && (it.shape.stroke == null) == (it.stroke == null) })
    }
}
