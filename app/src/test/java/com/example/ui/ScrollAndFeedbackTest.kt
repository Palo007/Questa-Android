package com.example.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [KeepScroll] and the end of [FloatingTextAnim]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScrollAndFeedbackTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    private var state = LazyListState()
    private var kept = ScrollPosition(10, 5)
    private var visible by mutableStateOf(true)
    private var rows by mutableStateOf(50)
    private var header = false
    private var height by mutableStateOf(200)

    private fun show(saved: suspend () -> ScrollPosition) = rule.setContent {
        if (visible) {
            val list = rememberLazyListState()
            state = list
            KeepScroll(list, saved) { kept = it }
            LazyColumn(Modifier.height(height.dp).testTag("list"), state = list) {
                if (header) items(4) { Box(Modifier.height(20.dp)) }
                if (header && rows == 0) item(key = EMPTY_ROW) { Box(Modifier.height(20.dp)) }
                items(rows) { Box(Modifier.fillMaxWidth().height(40.dp)) }
            }
        }
    }

    private fun position() = ScrollPosition(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)

    @Test fun `the saved position comes back at the start and after a tab change`() {
        rows = 0 // after a restart the rows come later than the list
        show { kept }
        rule.waitForIdle()
        rule.runOnIdle { rows = 50 }
        rule.runOnIdle { assertEquals(ScrollPosition(10, 5), position()) }
        rule.onNodeWithTag("list").performTouchInput { swipeUp() }
        val at = rule.runOnIdle { position() }
        assertTrue(at.index > 10)
        rule.runOnIdle { visible = false }
        rule.runOnIdle { visible = true }
        rule.runOnIdle { assertEquals(at, position()) }
    }

    @Test fun `the rewards page waits for its rewards, not only for its headings`() {
        header = true
        kept = ScrollPosition(3, 5)
        rows = 0
        show { kept }
        rule.waitForIdle()
        rule.runOnIdle { rows = 50 }
        rule.runOnIdle { assertEquals(ScrollPosition(3, 5), position()) }
        rule.runOnIdle { assertEquals(ScrollPosition(3, 5), kept) }
    }

    @Test fun `a position that is read late does not move a list the user has moved`() {
        val read = CompletableDeferred<ScrollPosition>()
        show { read.await() }
        rule.onNodeWithTag("list").performTouchInput { swipeUp() }
        val at = rule.runOnIdle { position() }
        assertTrue(at != ScrollPosition())
        rule.runOnIdle { read.complete(ScrollPosition(30, 0)) }
        rule.runOnIdle { assertEquals(at, position()) }
    }

    private fun toTheEnd(): ScrollPosition {
        kept = ScrollPosition()
        show { kept }
        repeat(20) { rule.onNodeWithTag("list").performTouchInput { swipeUp() } }
        return rule.runOnIdle { assertTrue(!state.canScrollForward); position() }
    }

    @Test fun `a list at its end stays there when the phone takes its bottom bar away for a moment`() {
        val end = toTheEnd() // HyperOS does this when it changes between light and dark mode
        rule.runOnIdle { height = 247 }
        rule.runOnIdle { assertTrue(position() != end) }
        rule.runOnIdle { height = 200 }
        rule.runOnIdle { assertEquals(end, position()) }
        rule.runOnIdle { assertEquals(end, kept) }
    }

    @Test fun `a list the user moved in between is left alone`() {
        toTheEnd()
        rule.runOnIdle { height = 247 }
        rule.onNodeWithTag("list").performTouchInput { swipeDown() }
        val at = rule.runOnIdle { position() }
        rule.runOnIdle { height = 200 }
        rule.runOnIdle { assertEquals(at, position()) }
    }

    @Test fun `the text above a card stays until it has faded`() {
        var ended = 0
        val feedback = FloatingFeedback("t", "logged", true)
        rule.mainClock.autoAdvance = false
        rule.setContent { FloatingTextAnim(feedback) { ended++ } }
        rule.mainClock.advanceTimeBy(700)
        assertEquals(0, ended)
        rule.mainClock.advanceTimeBy(600)
        assertEquals(1, ended)
    }
}
