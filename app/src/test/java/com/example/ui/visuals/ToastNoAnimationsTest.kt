package com.example.ui.visuals

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** With the phone's animations off a toast (and its Undo) still stays for 2.4 s. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ToastNoAnimationsTest {
    private object AnimationsOff : MotionDurationScale {
        override val scaleFactor: Float get() = 0f
    }

    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule(effectContext = AnimationsOff) }

    @Test fun `undo can be tapped after two seconds and the toast goes at the end`() {
        val state = ToastState()
        var undone = 0
        rule.mainClock.autoAdvance = false
        rule.setContent { QuestaToastHost(state) }
        Snapshot.withMutableSnapshot { state.show("Task deleted", ToastAction("Undo") { undone++ }) }
        rule.mainClock.advanceTimeBy(2000)
        rule.onNodeWithTag("toast_action_0").assertIsDisplayed().performClick()
        rule.mainClock.advanceTimeBy(50)
        assertEquals(1, undone)

        Snapshot.withMutableSnapshot { state.show("Avatar image set") }
        rule.mainClock.advanceTimeBy(2600)
        assertEquals(0, state.items.size)
        rule.onAllNodesWithTag("toast_1").assertCountEquals(0)
    }
}
