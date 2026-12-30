package com.example.saga

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import com.example.data.local.entities.TagEntity
import com.example.data.sync.SafetyCopies
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.ClassPage
import com.example.saga.ui.HeroPage
import com.example.saga.ui.LocalScreenText
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaCopyRow
import com.example.saga.ui.SagaLoadButton
import com.example.saga.ui.SagaPage
import com.example.saga.ui.SagaScreen
import com.example.saga.ui.ScreenText
import com.example.saga.ui.targetWord
import com.example.saga.ui.SagaStrip
import com.example.saga.ui.chipText
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaScreenTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private val rollChoice = Choice(
        id = "look", text = "Look closer", roll = Roll("wit", 9),
        triumph = Outcome("You see it."), cost = Outcome("You see most of it."), setback = Outcome("The wick smokes."),
    )
    private val lockedChoice = Choice(
        id = "sing", text = "Sing to it", requires = Condition(cls = "bard"), lockedHint = "a singer",
        result = Outcome("It hums."),
    )
    private val scene = Scene(id = "s1", title = "The Last Lit Lamp", text = "A lamp burns.", choices = listOf(rollChoice, lockedChoice))
    private val book = SagaBook(title = "The Lantern Road", scenes = listOf(scene))
    private val odds = Odds(28, 42, 30)

    private fun view(result: SceneResult? = null) = SagaView(
        ready = true,
        scene = OpenScene(
            scene = scene,
            choices = listOf(
                ChoiceView(rollChoice, locked = false, bonus = 0, odds = odds),
                ChoiceView(lockedChoice, locked = true),
            ),
            result = result,
        ),
    )

    private fun show(view: SagaView, fontScale: Float = 1f, actions: SagaActions = SagaActions()) {
        rule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                SagaScreen(view, book, actions, onClose = {})
            }
        }
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
    }

    private val fogling = ShadeView("The Fogling", null, null, "It is grey.", health = 5, damage = 0, fallen = false, vow = null)

    @Test fun `a newcomer reads what the road is for, and the rules are folded`() {
        val begin = book.copy(prologue = listOf("s1", "s2"))
        var current by mutableStateOf(SagaView(ready = true, pack = LANTERN_ROAD, book = begin, roadLength = 5, next = NextStep.Prologue("s1"), shade = fogling))
        rule.setContent { SagaScreen(current, begin, SagaActions(), onClose = {}) }
        rule.onNodeWithTag("saga_welcome").assertExists()
        rule.onNodeWithTag("saga_next").assertExists()
        // The welcome has no bar of pages; its way to the stories is a button of the page.
        listOf("saga_story_tab", "saga_hero", "saga_embers").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        rule.onNodeWithTag("saga_stories").assertTextEquals("All stories")
        listOf("saga_rules", "saga_shade", "saga_today").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        rule.onNodeWithTag("saga_how").performScrollTo().performClick()
        rule.onNodeWithTag("saga_rules").assertExists()
        rule.onNodeWithTag("saga_how").performScrollTo().performClick()

        // The second scene of the prologue: the welcome is read, but can be opened again.
        current = current.copy(next = NextStep.Prologue("s2"))
        rule.waitForIdle()
        listOf("saga_welcome", "saga_rules").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        listOf("saga_shade", "saga_today", "saga_story_tab", "saga_hero", "saga_embers", "saga_stories")
            .forEach { rule.onNodeWithTag(it).assertExists() }
        rule.onNodeWithTag("saga_how").performScrollTo().performClick()
        rule.onNodeWithTag("saga_welcome").assertExists()
        rule.onNodeWithTag("saga_rules").assertExists()
    }

    @Test fun `another story begins with the rules alone`() {
        val moss = book.copy(title = "Moss", prologue = listOf("s1"))
        rule.setContent {
            SagaScreen(SagaView(ready = true, pack = "moss", book = moss, next = NextStep.Prologue("s1")), moss, SagaActions(), onClose = {})
        }
        rule.onNodeWithTag("saga_rules").assertExists()
        rule.onNodeWithTag("saga_welcome").assertDoesNotExist()
        rule.onNodeWithTag("saga_how").assertDoesNotExist()
    }

    @Test fun `the strip invites a newcomer`() {
        val begin = book.copy(prologue = listOf("s1"))
        rule.setContent { SagaStrip(SagaView(ready = true, pack = LANTERN_ROAD, book = begin, next = NextStep.Prologue("s1"), shade = fogling), onClick = {}) }
        rule.onNodeWithTag("saga_strip").assertTextContains("Your tasks can light a road. See how.", substring = true)
    }

    @Test fun `the bars speak Slovak`() {
        val say = ScreenText("sk", ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText()))
        rule.setContent { CompositionLocalProvider(LocalScreenText provides say) { SagaScreen(view(), book, SagaActions(), onClose = {}) } }
        listOf(
            "saga_story_tab" to "Príbeh", "saga_hero" to "Postava", "saga_gear" to "Výstroj", "saga_chronicle" to "Kronika",
            "saga_stories" to "Všetky príbehy",
        ).forEach { (tag, text) -> rule.onNodeWithTag(tag).assertTextEquals(text) }
        rule.onNodeWithTag("saga_stories").performClick()
        rule.onNodeWithText("Príbehy").assertExists()
    }

    @Test fun `the usual classes speak Slovak, those of a story its own words`() {
        val say = ScreenText("sk", ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText()))
        val own = SagaContent.CLASSES.first { it.id == "Mage" }.copy(line = "Reads the moss.", skill = "Moss Sight")
        var shown by mutableStateOf(book.copy(classes = SagaContent.CLASSES))
        rule.setContent {
            CompositionLocalProvider(LocalScreenText provides say) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ClassPage("Mage", SagaView(ready = true), shown) {}
                    HeroPage(SagaView(ready = true, classId = "Mage"), shown, emptyList(), SagaActions())
                }
            }
        }
        rule.onAllNodesWithText("Dvakrát sa pozrie, raz koná.").assertCountEquals(2)
        rule.onNodeWithText("Baví ťa učenie, plánovanie a tiché sústredenie.").assertExists()
        rule.onNodeWithText("Predvídavosť", substring = true).assertExists()
        shown = book.copy(classes = listOf(own))
        rule.onAllNodesWithText("Reads the moss.").assertCountEquals(2)
        rule.onNodeWithText("Moss Sight", substring = true).assertExists()
    }

    @Test fun `it can start on the gear page`() {
        rule.setContent { SagaScreen(view(), book, SagaActions(), onClose = {}, startPage = SagaPage.GEAR) }
        rule.onNodeWithText("Your gear on a roll", substring = true).assertExists()
    }

    @Test fun `a damaged game names both ways to bring in a backup`() {
        rule.setContent { SagaScreen(SagaView(ready = true, broken = true), book, SagaActions(), onClose = {}) }
        rule.onNodeWithText("Backup & transfer", substring = true).assertExists()
        rule.onNodeWithText("Load game from a file", substring = true).assertExists()
    }

    @Test fun `odds are written out and a locked choice is shown but disabled`() {
        show(view())
        rule.onNodeWithText("Triumph 28%, at a cost 42%, setback 30%").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("saga_choice_sing").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("Locked: a singer").assertIsDisplayed()
    }

    @Test fun `tapping a choice calls the action`() {
        val picks = mutableListOf<Pair<String, Boolean>>()
        show(view(), actions = SagaActions(choose = { id, skill, _ -> picks += id to skill }))
        rule.onNodeWithTag("saga_choice_look").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("look" to false), picks)
    }

    @Test fun `a roll says how much comes from gear`() {
        show(view().let { v ->
            v.copy(scene = v.scene!!.copy(choices = listOf(ChoiceView(rollChoice, locked = false, bonus = 3, gear = 1, odds = odds))))
        })
        rule.onNodeWithText("Wit +3 (gear +1)").performScrollTo().assertIsDisplayed()
    }

    @Test fun `a target without a word of its own shows only the number`() {
        assertEquals("Fair", targetWord(9))
        for (target in listOf(8, 10, 12)) assertEquals(null, targetWord(target))
        val roll = rollChoice.copy(roll = Roll("wit", 8))
        show(view().let { v -> v.copy(scene = v.scene!!.copy(choices = listOf(ChoiceView(roll, locked = false, bonus = 0, odds = odds)))) })
        rule.onNodeWithText("Target 8").performScrollTo().assertIsDisplayed()
    }

    @Test fun `a roll without gear says nothing of it`() {
        show(view())
        rule.onNodeWithText("Wit +0").performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("gear", substring = true).assertCountEquals(0)
    }

    @Test fun `what a Shade left lies above today on the road`() {
        val taken = mutableListOf<String>()
        val hat = GearInfo("star_hat", "head", "wit", name = "Star Hat", text = "It points up.")
        val v = SagaView(
            ready = true, classId = "Bard", roadLength = 4, next = NextStep.Road("s1", roadStage, 1),
            gear = GearView(waiting = GearPick(LANTERN_ROAD, 1, "The Fogling", listOf(hat, hat.copy(id = "b"), hat.copy(id = "c")))),
        )
        rule.setContent { SagaScreen(v, book.copy(stages = listOf(roadStage)), SagaActions(pickGear = { _, stage, id -> taken += "$stage $id" }), onClose = {}) }
        rule.onNodeWithText("The Fogling left something behind. Pick one of three.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("saga_take_star_hat").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("1 star_hat"), taken)
    }

    @Test fun `typed text is still there after leaving the page`() {
        val asking = scene.copy(inputs = listOf(NameInput("name", "Name it", "Later")))
        val v = view().let { it.copy(scene = it.scene!!.copy(scene = asking)) }
        var sent = emptyMap<String, String>()
        show(v, actions = SagaActions(choose = { _, _, words -> sent = words }))
        rule.onNodeWithTag("saga_input_name").performScrollTo().performTextInput("Mist")
        rule.onNodeWithTag("saga_back").performClick()
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
        rule.onNodeWithTag("saga_choice_look").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(mapOf("name" to "Mist"), sent)
    }

    @Test fun `a result shows the sum and Continue`() {
        var finished = 0
        val result = SceneResult(
            choiceId = "look", choiceText = "Look closer", outcome = Outcome("You see most of it."),
            tier = Tier.COST, die1 = 3, die2 = 4, bonus = 0, target = 9,
        )
        show(view(result), actions = SagaActions(finishScene = { finished++ }))
        rule.onNodeWithText("3 + 4 + 0 = 7, target 9", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("saga_continue").performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(1, finished)
    }

    @Test fun `large text still scrolls to the last button`() {
        val result = SceneResult("look", "Look closer", Outcome("A long line of story. ".repeat(20)))
        show(view(result), fontScale = 2f)
        rule.onNodeWithTag("saga_continue").performScrollTo().assertIsDisplayed()
    }

    private val shade = ShadeView("The Fogling", null, null, "It sits in the lane.", health = 15, damage = 9, fallen = false, vow = null)

    @Test fun `the strip names the shade and opens the game`() {
        var opened = 0
        rule.setContent { SagaStrip(SagaView(ready = true, embers = 1, shade = shade), onClick = { opened++ }) }
        rule.onNodeWithText("The Fogling, 9 of 15 strikes, 1 spark").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test fun `a guarded scene cannot be opened and today's tasks are listed`() {
        val stage = Stage(1, "One", listOf("s1"))
        val v = SagaView(
            ready = true, embers = 2, classId = "Bard", roadLength = 4, walked = 3, shade = shade,
            next = NextStep.Road("s1", stage, 1, guarded = true),
            today = TodayView(listOf(StrikeLine("Morning run", 3, setOf(StrikeNote.STREAK))), toNextEmber = 2, toFind = 1, dailiesLeft = 2),
            tasks = listOf(TaskRef("d1", "Morning run", "daily")),
        )
        val vows = mutableListOf<String>()
        rule.setContent { SagaScreen(v, book.copy(stages = listOf(stage)), SagaActions(vow = { vows += it }), onClose = {}) }
        rule.onNodeWithTag("saga_next").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("The Fogling stands in the way. Your tasks wear it down.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Morning run: 3 strikes").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Next spark: 2 more tasks.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("saga_vow").performScrollTo().performClick()
        rule.onNodeWithTag("saga_vow_d1").performScrollTo().performClick()
        rule.onNodeWithTag("saga_vow_confirm").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("d1"), vows)
    }

    @Test fun `the ally is on by default, inside the odds, and can be switched off`() {
        val picks = mutableListOf<String>()
        val v = view().let { it.copy(scene = it.scene!!.copy(ally = "Morning run")) }
        show(v, actions = SagaActions(choose = { _, _, _ -> picks += "alone" }, chooseWithAlly = { _, _, _ -> picks += "ally" }))
        val o = SagaEngine.odds(9, 1)
        rule.onNodeWithText("Triumph ${o.triumph}%, at a cost ${o.cost}%, setback ${o.setback}%").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("saga_choice_look").performScrollTo().performClick()
        rule.onNodeWithTag("saga_ally_look").performScrollTo().performClick()
        rule.onNodeWithTag("saga_choice_look").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("ally", "alone"), picks)
    }

    @Test fun `the message after a task is one text`() {
        assertEquals("+1 spark\n3 strikes, Fog 9/15", chipText(Collected(1, 3, "Fog", 9, 15)))
        assertEquals("Fog has fallen!", chipText(Collected(0, 3, "Fog", 15, 15, fell = true)))
        assertEquals(null, chipText(Collected()))
        assertEquals("3 strikes for the next Shade", chipText(Collected(0, 3, "Fog", 15, 15, forNext = true)))
    }

    private val roadStage = Stage(1, "One", listOf("s1"))

    @Test fun `without an ember the road says what really lights the lantern`() {
        var today by mutableStateOf(TodayView(toNextEmber = 1))
        rule.setContent {
            val v = SagaView(ready = true, embers = 0, classId = "Bard", roadLength = 4, next = NextStep.Road("s1", roadStage, 1), today = today)
            SagaScreen(v, book.copy(stages = listOf(roadStage)), SagaActions(), onClose = {})
        }
        rule.onNodeWithText("Finish a task you have not done today to light the lantern.").assertExists()
        today = TodayView(toNextEmber = 3)
        rule.waitForIdle()
        rule.onNodeWithText("Finish 3 more different tasks today to light the lantern.").assertExists()
        today = TodayView(toNextEmber = null)
        rule.waitForIdle()
        rule.onNodeWithText("You have all of today's sparks. Your first task tomorrow brings the next.").assertExists()
    }

    @Test fun `after the last shade nothing is promised for strikes`() {
        var last by mutableStateOf<ShadeView?>(shade.copy(fallen = true))
        rule.setContent {
            val v = SagaView(
                ready = true, embers = 1, classId = "Bard", roadLength = 4, next = NextStep.Road("s1", roadStage, 1),
                shade = last, today = TodayView(dailiesLeft = 2),
            )
            SagaScreen(v, book.copy(stages = listOf(roadStage)), SagaActions(), onClose = {})
        }
        fun promises() = listOf("next Shade", "gives 3 more strikes").map {
            rule.onAllNodesWithText(it, substring = true).fetchSemanticsNodes().size
        }
        assertEquals(listOf(1, 1), promises())
        last = shade.copy(fallen = true, moreToCome = false)
        rule.waitForIdle()
        assertEquals(listOf(0, 0), promises())
        last = null
        rule.waitForIdle()
        assertEquals("the road is walked", listOf(0, 0), promises())
    }

    @Test fun `the virtues of a tag are there after a tap`() {
        val picks = mutableListOf<Pair<String, String?>>()
        val tags = listOf("a", "b").map { TagEntity(id = it, name = "Tag $it", color = "#fff", createdAt = 0L, updatedAt = 0L) }
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                HeroPage(SagaView(ready = true, tagLinks = mapOf("b" to "wit")), book, tags, SagaActions(linkTag = { t, v -> picks += t to v }))
            }
        }
        rule.onNodeWithTag("saga_link_a_wit").assertDoesNotExist()
        rule.onNodeWithTag("saga_link_b_wit").assertDoesNotExist()
        rule.onNodeWithText("Feeds ${Virtue.of("wit")!!.label}").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("saga_tag_a").performScrollTo().performClick()
        rule.onNodeWithTag("saga_link_b_wit").assertDoesNotExist()
        rule.onNodeWithTag("saga_link_a_wit").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf<Pair<String, String?>>("a" to "wit"), picks)
    }

    @Test fun `loading a game from a file asks first`() {
        var loads = 0
        rule.setContent { Column { SagaLoadButton { loads++ } } }
        rule.onNodeWithTag("lantern_import").performClick()
        rule.onNodeWithTag("confirm_no").performClick()
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
        assertEquals("Cancel changes nothing", 0, loads)
        rule.onNodeWithTag("lantern_import").performClick()
        assertEquals("only asked", 0, loads)
        rule.onNodeWithTag("confirm_yes").performClick()
        rule.waitForIdle()
        assertEquals(1, loads)
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
    }

    @Test fun `going back to the safety copy asks first`() {
        var back = 0
        val copy = SafetyCopies.Copy(File("copy.json"), savedAt = 1_792_144_800_000L, ofDropbox = false)
        rule.setContent { Column { SagaCopyRow(copy) { back++ } } }
        rule.onNodeWithTag("lantern_copy").performClick()
        rule.onNodeWithTag("confirm_no").performClick()
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
        assertEquals("Cancel changes nothing", 0, back)
        rule.onNodeWithTag("lantern_copy").performClick()
        assertEquals("only asked", 0, back)
        rule.onNodeWithTag("confirm_yes").performClick()
        rule.waitForIdle()
        assertEquals(1, back)
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
    }

    @Test fun `the Lantern Road keeps its words, and all stories are one tap away`() {
        rule.setContent { SagaScreen(view().copy(pack = LANTERN_ROAD), book, SagaActions(), onClose = {}) }
        rule.onNodeWithText("The Lantern Road").assertExists()
        rule.onNodeWithText("Chronicle").assertExists()
        rule.onNodeWithTag("saga_stories").performClick()
        rule.onNodeWithTag("saga_install_file").assertExists()
    }

    @Test fun `another language changes an open scene at once and keeps what was typed`() {
        val input = NameInput("keepsake", "Name a keepsake", "a brass button")
        val english = scene.copy(inputs = listOf(input))
        val slovak = english.copy(
            title = "Posledn\u00e1 lampa",
            text = "Lampa hor\u00ed.",
            inputs = listOf(input.copy(prompt = "Pomenuj drobnos\u0165", default = "mosadzn\u00fd gomb\u00edk")),
        )
        fun viewOf(shown: Scene, lang: String) = view().copy(lang = lang, scene = view().scene!!.copy(scene = shown))
        var current by mutableStateOf(viewOf(english, "en"))
        val actions = SagaActions()
        rule.setContent { SagaScreen(current, book, actions, onClose = {}) }
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
        fun language(text: String) = rule.onNodeWithText(text).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().spanStyles.single().item.localeList!![0].toLanguageTag()
        assertEquals("en", language("A lamp burns."))
        rule.onNodeWithTag("saga_input_keepsake").performScrollTo().performTextInput("a key")

        current = viewOf(slovak, "sk")
        rule.waitForIdle()
        rule.onNodeWithText("A lamp burns.").assertDoesNotExist()
        assertEquals("sk", language("Lampa hor\u00ed."))
        assertEquals("sk", language("Posledn\u00e1 lampa"))
        rule.onNodeWithTag("saga_input_keepsake").assertTextContains("a key")
        rule.onNodeWithTag("saga_input_keepsake").assertTextContains("Pomenuj drobnos\u0165")
    }
}
