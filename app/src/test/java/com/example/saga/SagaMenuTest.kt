package com.example.saga

import android.app.Application
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaPage
import com.example.saga.ui.SagaScreen
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The bars and the pages in rare states: the keyboard, a new start of the app, long titles, nothing begun. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp")
class SagaMenuTest {
    @get:Rule val rule = run { freshMainDispatcher(); createComposeRule() }

    private val book = SagaBook(title = "The Lantern Road", prologue = listOf("s1"))
    private val begun = SagaView(ready = true, pack = LANTERN_ROAD, classId = "Mage")

    @Test fun `the tabs make room for the keyboard`() {
        var bottom by mutableStateOf(48.dp)
        rule.setContent { SagaScreen(begun, book, SagaActions(), onClose = {}, insets = WindowInsets(bottom = bottom)) }
        rule.onNodeWithTag("saga_hero").assertIsDisplayed()
        bottom = 300.dp
        rule.waitForIdle()
        rule.onNodeWithTag("saga_hero").assertDoesNotExist()
        assertEquals(340.dp, rule.onNodeWithTag("saga_scroll").getUnclippedBoundsInRoot().bottom)
    }

    @Test fun `a new opening shows its own page, not the one of the last app`() {
        var opening = "first"
        val restoring = StateRestorationTester(rule)
        restoring.setContent { SagaScreen(begun, book, SagaActions(), onClose = {}, opening = opening) }
        rule.onNodeWithTag("saga_chronicle").performClick()
        restoring.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("saga_chronicle").assertIsSelected()
        opening = "second"
        restoring.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("saga_story_tab").assertIsSelected()
    }

    @Test fun `a long title in large text leaves room for the page`() {
        val long = book.copy(title = "The very long and winding tale of sixty letters by the sea ab")
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                SagaScreen(begun, long, SagaActions(), onClose = {})
            }
        }
        val top = rule.onNodeWithTag("saga_scroll").getUnclippedBoundsInRoot().top
        assertTrue("the page begins at $top", top <= 150.dp)
        // The texts of the test machine are narrower than those of a phone, so also the limit itself.
        val laidOut = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(long.title).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(laidOut)
        assertEquals(2, laidOut.single().layoutInput.maxLines)
    }

    @Test fun `before the first Begin the avatar leads to the welcome`() {
        val fresh = SagaView(ready = true, pack = LANTERN_ROAD, book = book, next = NextStep.Prologue("s1"))
        rule.setContent { SagaScreen(fresh, book, SagaActions(), onClose = {}, startPage = SagaPage.GEAR) }
        rule.onNodeWithTag("saga_welcome").assertExists()
        rule.onNodeWithTag("saga_hero").assertDoesNotExist()
    }

    @Test fun `Back closes a damaged game from every page`() {
        var closed = 0
        rule.setContent {
            SagaScreen(SagaView(ready = true, broken = true), book, SagaActions(), onClose = { closed++ }, startPage = SagaPage.GEAR)
        }
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Close").performClick()
        assertEquals(1, closed)
    }
}
