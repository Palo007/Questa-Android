package com.example.saga

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.data.local.entities.CharacterEntity
import com.example.ui.visuals.OptiHeader
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SagaHeaderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun switchedOffTheHeaderHasNoTraceOfTheGame() {
        compose.setContent { OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = null, animate = false, embers = 5) }
        compose.onNodeWithTag("lantern_entry", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("lantern_badge", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("avatar", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theAvatarOpensTheRoadAndShowsWaitingEmbers() {
        var opened = 0
        compose.setContent {
            OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = null, animate = false, onAvatarClick = { opened++ }, embers = 2)
        }
        compose.onNodeWithTag("lantern_badge", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Open The Lantern Road, 2 embers waiting").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theLabelUsesTheWordOfTheStoryBeingPlayed() {
        compose.setContent {
            OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = null, animate = false, onAvatarClick = {}, embers = 8, emberWord = "spore")
        }
        compose.onNodeWithContentDescription("Open The Lantern Road, 8 spores waiting").assertIsDisplayed()
    }
}
