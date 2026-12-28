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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.saga.shared.CanPlay
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.LocalPackFiles
import com.example.saga.ui.PackFiles
import com.example.saga.ui.RoadPage
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaPicture
import com.example.saga.ui.ScreenText
import com.example.saga.ui.SagaWords
import com.example.saga.ui.ScenePage
import com.example.saga.ui.chipText
import com.example.saga.ui.withArticle
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The words of a story, the road page without a story to play, and what two stories must not share. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaWordsTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private val moss = mapOf("ember" to "spore", "opponent" to "owl", "road" to "stair")

    @Test fun `the Lantern Road keeps its words and only it has a lantern`() {
        // Its own words win over anything a file could say.
        val words = SagaWords.of(LANTERN_ROAD, moss)
        assertEquals(listOf("ember", "Shade", "road"), listOf(words.ember, words.opponent, words.road))
        val say = ScreenText.ENGLISH.of(words)
        assertEquals("1 ember in your lantern", say.n("{n} ember in your lantern", "{n} embers in your lantern", 1))
        assertEquals("3 embers", say.n("{n} {ember}", "{n} {embers}", 3))
    }

    @Test fun `a story has its own words, and plain ones where it names none`() {
        val words = SagaWords.of("moss", moss)
        val say = ScreenText.ENGLISH.of(words)
        assertEquals("1 spore", say.n("{n} {ember}", "{n} {embers}", 1))
        assertEquals("0 spores", say.n("{n} {ember}", "{n} {embers}", 0))
        val plain = SagaWords.of("moss", emptyMap())
        assertEquals(listOf("ember", "opponent", "road"), listOf(plain.ember, plain.opponent, plain.road))
        assertEquals(listOf("an owl", "an Ember", "a sleeper"), listOf("owl", "Ember", "sleeper").map(::withArticle))
    }

    @Test fun `the message after a task uses the words of the story`() {
        val say = ScreenText.ENGLISH.of(SagaWords.of("moss", moss))
        assertEquals("+2 spores\nA find on the stair", chipText(Collected(embers = 2, find = true), say))
        assertEquals("3 strikes for the next owl", chipText(Collected(0, 3, "Fog", 15, 15, forNext = true), say))
    }

    private var opened = 0

    private fun showRoad(view: () -> SagaView, book: SagaBook? = null) {
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RoadPage(view(), book, SagaActions(openStories = { opened++ }), showStory = {})
            }
        }
    }

    @Test fun `a story that cannot be played says why and leads to the stories`() {
        var view by mutableStateOf(SagaView(ready = true, next = NextStep.None(CanPlay.OFF)))
        showRoad({ view })
        rule.onNodeWithText("No story chosen").assertExists()
        rule.onNodeWithText("Your tasks still bring embers, but nothing strikes until you choose a story.").assertExists()
        rule.onNodeWithText("Choose a story").performClick()
        rule.onNodeWithTag("saga_today").performScrollTo().assertIsDisplayed()

        view = SagaView(ready = true, pack = "moss", title = "The Moss Stair", next = NextStep.None(CanPlay.NO_FILES))
        rule.onNodeWithText("The Moss Stair is not on this device").assertExists()
        rule.onNodeWithText("Your tasks still count. Install the story here to read on.").assertExists()
        rule.onNodeWithText("Go to your stories").performScrollTo().performClick()

        view = SagaView(ready = true, pack = "moss", next = NextStep.None(CanPlay.UPDATE))
        rule.onNodeWithText("This story needs its newer version").assertExists()
        view = SagaView(ready = true, pack = LANTERN_ROAD, next = NextStep.None(CanPlay.UPDATE))
        rule.onNodeWithText("The Lantern Road needs its newer version").assertExists()
        rule.waitForIdle()
        assertEquals(2, opened)
    }

    @Test fun `a picture of a package that cannot be read leaves no place`() {
        var asked = ""
        val files = PackFiles(picture = { pack, path -> asked = "$pack $path"; null }, info = { null })
        rule.setContent {
            CompositionLocalProvider(LocalPackFiles provides files) { SagaPicture("moss_gate", "Gate", pack = "moss") }
        }
        rule.waitForIdle()
        assertEquals("moss art/moss_gate.webp", asked)
        rule.onNodeWithContentDescription("Gate").assertDoesNotExist()
    }

    @Test fun `a book without its last scene names the road of the story`() {
        showRoad({ SagaView(ready = true, pack = "moss", classId = "Bard") }, SagaBook())
        rule.onNodeWithText("The road goes on").assertExists()
    }

    @Test fun `what is typed in one story does not show up in another with the same scene`() {
        val scene = Scene(id = "s1", title = "Gate", text = "A gate.", choices = emptyList(), inputs = listOf(NameInput("name", "Name it", "Later")))
        var pack by mutableStateOf("moss")
        val actions = SagaActions()
        rule.setContent {
            Column { ScenePage(OpenScene(scene, emptyList()), SagaView(ready = true, pack = pack), SagaBook(), actions, toRoad = {}) }
        }
        rule.onNodeWithTag("saga_input_name").performTextInput("Mist")
        pack = "fern"
        rule.onNodeWithText("Mist").assertDoesNotExist()
        rule.onNodeWithTag("saga_input_name").performTextInput("Dew")
        pack = LANTERN_ROAD
        rule.onNodeWithTag("saga_input_name").performTextInput("Fog")
        rule.waitForIdle()
        assertEquals(mapOf("moss:s1/name" to "Mist", "fern:s1/name" to "Dew", "s1/name" to "Fog"), actions.drafts.toMap())
    }
}
