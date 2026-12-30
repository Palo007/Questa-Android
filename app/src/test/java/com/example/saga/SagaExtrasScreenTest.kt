package com.example.saga

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.ChroniclePage
import com.example.saga.ui.HowItWorks
import com.example.saga.ui.LocalScreenText
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaScreen
import com.example.saga.ui.SagaWords
import com.example.saga.ui.ScreenText
import com.example.ui.freshMainDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What the full saga adds to the pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaExtrasScreenTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private val picture = "art_scene_s12_return"
    private val slovak = ScreenText("sk", ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText()))

    private val go = Choice(id = "go", text = "Go on", result = Outcome("You go."))
    private val scene = Scene(id = "s1", title = "The Inn", text = "A lamp burns.", choices = listOf(go))
    private val book = SagaBook(title = "The Lantern Road", scenes = listOf(scene), items = listOf(Item("key", "Ferry Key", "It is wet.", picture)))

    private fun view(scene: Scene, also: List<String> = emptyList(), result: SceneResult? = null) = SagaView(
        ready = true, pack = LANTERN_ROAD, scene = OpenScene(scene, listOf(ChoiceView(go, locked = false)), result, also = also),
    )

    private fun show(view: SagaView, fontScale: Float = 1f, say: ScreenText = ScreenText.ENGLISH, actions: SagaActions = SagaActions()) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalScreenText provides say) {
                SagaScreen(view, book, actions, onClose = {})
            }
        }
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
    }

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test fun `more paragraphs follow the text, then what the scene shows, then the choices`() {
        show(view(scene.copy(show = Scene.ITEMS), listOf("First more.", "Second more.")).copy(items = listOf("key")))
        val order = listOf("A lamp burns.", "First more.", "Second more.", "What you carry", "Go on").map(::top)
        assertEquals(order.sorted(), order)
        assertEquals(order.size, order.toSet().size)
        rule.onNodeWithText("Ferry Key").assertExists()
    }

    @Test fun `after the answer the paragraphs and the helpers stay`() {
        val v = view(scene.copy(show = Scene.HELPERS), listOf("First more."), SceneResult("go", "Go on", Outcome("You go.")))
        show(v.copy(helpers = listOf("Morning run", "Read")))
        listOf("First more.", "Your helpers", "Morning run", "Read", "You go.").forEach { rule.onNodeWithText(it).assertExists() }
    }

    @Test fun `a block with nothing in it is left out`() {
        show(view(scene.copy(show = Scene.HELPERS)))
        rule.onNodeWithTag("saga_helpers").assertDoesNotExist()
        rule.onNodeWithText("Your helpers").assertDoesNotExist()
    }

    private val warded = Choice(
        id = "go", text = "Go on", roll = Roll("wit", 9), triumph = Outcome("a"), cost = Outcome("b"), setback = Outcome("c"),
    )

    @Test fun `the ward stands beside the gear`() {
        var c by mutableStateOf(ChoiceView(warded, locked = false, bonus = 4, gear = 1, ward = 1, odds = Odds(28, 42, 30)))
        rule.setContent {
            val v = view(scene)
            SagaScreen(v.copy(scene = v.scene!!.copy(choices = listOf(c))), book, SagaActions(), onClose = {})
        }
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
        rule.onNodeWithText("Wit +4 (gear +1) (Your ward +1)").performScrollTo().assertIsDisplayed()
        c = c.copy(bonus = 1, gear = 0)
        rule.onNodeWithText("Wit +1 (Your ward +1)").assertExists()
        c = c.copy(bonus = 0, ward = 0)
        rule.onNodeWithText("Wit +0").assertExists()
    }

    @Test fun `a tap on a name of one's own list writes it into the field, also in large text`() {
        val input = NameInput("companion", "Name it", "a small light", maxLength = 10, pick = NameInput.HABITS)
        val asking = scene.copy(inputs = listOf(input))
        val titles = listOf("Read", "Read", " ", "A very long habit") + (1..9).map { "Habit $it" }
        var sent = emptyMap<String, String>()
        show(
            view(asking).copy(tasks = titles.mapIndexed { i, t -> TaskRef("$i", t, "habit") }, rewards = listOf("Tea")),
            fontScale = 2f, say = slovak, actions = SagaActions(choose = { _, _, words -> sent = words }),
        )
        rule.onNodeWithText("Z tvojho zoznamu").assertExists()
        rule.onNodeWithTag("saga_pick_companion_7").assertExists()
        rule.onNodeWithTag("saga_pick_companion_8").assertDoesNotExist()
        rule.onNodeWithText("Tea").assertDoesNotExist()
        val chip = rule.onNodeWithTag("saga_pick_companion_1").performScrollTo()
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertTrue(chip.getUnclippedBoundsInRoot().let { it.bottom - it.top } >= 47.9.dp)
        chip.performClick()
        rule.onNodeWithTag("saga_input_companion").assertTextContains("A very lon")
        rule.onNodeWithTag("saga_choice_go").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(mapOf("companion" to "A very lon"), sent)
    }

    @Test fun `an input for a treat offers the rewards, and without any there is no gap`() {
        val asking = scene.copy(inputs = listOf(NameInput("treat", "Promise", "tea", pick = NameInput.REWARDS)))
        var rewards by mutableStateOf(listOf("A long bath"))
        rule.setContent { SagaScreen(view(asking).copy(rewards = rewards), book, SagaActions(), onClose = {}) }
        rule.onNodeWithTag("saga_next").performScrollTo().performClick()
        rule.onNodeWithTag("saga_pick_treat_0").assertTextContains("A long bath")
        rewards = emptyList()
        rule.waitForIdle()
        rule.onNodeWithText("From your own list").assertDoesNotExist()
    }

    @Test fun `the map lies on the road card before the first scene of a stage only`() {
        val stage = Stage(6, "Six", listOf("s1", "s2"), opening = picture, openingAlt = "The map")
        var number by mutableStateOf(1)
        rule.setContent {
            val v = SagaView(ready = true, pack = LANTERN_ROAD, classId = "Bard", roadLength = 2, next = NextStep.Road("s1", stage, number))
            SagaScreen(v, book.copy(stages = listOf(stage)), SagaActions(), onClose = {})
        }
        rule.onAllNodesWithContentDescription("The map").assertCountEquals(1)
        number = 2
        rule.waitForIdle()
        rule.onAllNodesWithContentDescription("The map").assertCountEquals(0)
    }

    @Test fun `today's find is brought by the fox`() {
        val today = TodayView(
            find = FindView("A blue feather.", picture), findPack = LANTERN_ROAD,
            finder = PictureView(picture, "A fox"), finderLine = "The fox lays it down.",
        )
        val stage = Stage(6, "Six", listOf("s1"))
        rule.setContent {
            val v = SagaView(ready = true, pack = LANTERN_ROAD, classId = "Bard", roadLength = 1, next = NextStep.Road("s1", stage, 1), today = today)
            SagaScreen(v, book.copy(stages = listOf(stage)), SagaActions(), onClose = {})
        }
        rule.onAllNodesWithContentDescription("A fox").assertCountEquals(1)
        assertTrue(top("The fox lays it down.") < top("A blue feather."))
    }

    @Test fun `a finder without a picture still has the line`() {
        val today = TodayView(find = FindView("A blue feather."), findPack = LANTERN_ROAD, finder = null, finderLine = "A stranger leaves it.")
        val v = SagaView(ready = true, pack = LANTERN_ROAD, classId = "Bard", next = NextStep.RoadGoesOn, today = today)
        rule.setContent { SagaScreen(v, book, SagaActions(), onClose = {}) }
        assertTrue(top("A stranger leaves it.") < top("A blue feather."))
    }

    @Test fun `the journal shows the village and at the end the road so far`() {
        val summary = SagaSummary(
            days = 7, tasks = 12, fallen = 2, title = "The Long Way", 
            kept = listOf(KeptRow("Your light", listOf("Read")), KeptRow("What stays", listOf("run", "tea"))),
        )
        var v by mutableStateOf(
            SagaView(
                ready = true, pack = LANTERN_ROAD, doneTasks = 12, village = PictureView(picture, "The village"), summary = summary, walked = 47, roadLength = 48,
                fallen = listOf(FallenShade("Fog", "It fell.", PictureView(picture, "Fog asleep"))), finds = listOf(FindView("A snail", picture)),
            ),
        )
        rule.setContent {
            CompositionLocalProvider(LocalScreenText provides slovak) { Column(Modifier.verticalScroll(rememberScrollState())) { ChroniclePage(v) } }
        }
        rule.onAllNodesWithContentDescription("The village").assertCountEquals(1)
        rule.onAllNodesWithContentDescription("Fog asleep").assertCountEquals(1)
        rule.onNodeWithText("Hotové úlohy: 12").assertExists()
        rule.onNodeWithTag("saga_summary").assertDoesNotExist()
        v = v.copy(walked = 48)
        rule.waitForIdle()
        rule.onNodeWithTag("saga_summary").assertExists()
        listOf(
            "Tvoja doterajšia cesta", "The Long Way", "Dni na ceste: 7", "Hotové úlohy: 12",
            "Your light", "Read", "What stays", "run", "tea",
        ).forEach { rule.onNodeWithText(it).assertExists() }
    }

    @Test fun `how this works goes to the top when it unfolds, and only then`() {
        lateinit var scroll: ScrollState
        val restoring = StateRestorationTester(rule)
        restoring.setContent {
            scroll = rememberScrollState()
            Column(Modifier.height(400.dp).verticalScroll(scroll)) {
                Spacer(Modifier.height(300.dp))
                HowItWorks(SagaWords.ROAD, welcome = true)
                Spacer(Modifier.height(3000.dp))
            }
        }
        rule.onNodeWithTag("saga_how").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("saga_rules").assertExists()
        val open = scroll.value
        assertTrue("it moved", open > 0)
        assertEquals(0f, rule.onNodeWithTag("saga_how").getUnclippedBoundsInRoot().top.value, 1f)

        // Folding it leaves the page where it is.
        rule.onNodeWithTag("saga_how").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("saga_rules").assertDoesNotExist()
        assertEquals(open, scroll.value)

        // Unfolded, scrolled away, and the page comes back.
        rule.onNodeWithTag("saga_how").performClick()
        rule.waitForIdle()
        rule.runOnIdle { runBlocking { scroll.scrollTo(0) } }
        restoring.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNodeWithTag("saga_rules").assertExists()
        assertEquals("no jump by itself", 0, scroll.value)
    }
}
