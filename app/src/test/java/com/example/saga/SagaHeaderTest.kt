package com.example.saga

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.entities.CharacterEntity
import com.example.saga.shared.GearRow
import com.example.saga.shared.LanternGear
import com.example.saga.ui.HeroArtFile
import com.example.saga.ui.LocalPackFiles
import com.example.saga.ui.PackFiles
import com.example.ui.settings.AvatarImage
import com.example.ui.visuals.OptiHeader
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    private fun header(hero: HeroLook?, avatar: AvatarImage?) {
        runBlocking { assertNotNull(HeroArtFile.load(ApplicationProvider.getApplicationContext<android.app.Application>().assets)) }
        compose.setContent {
            OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = avatar, animate = false, onAvatarClick = {}, embers = 2, hero = hero, paused = true)
        }
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun theHeroTakesThePlaceOfTheEmoji() {
        header(HeroLook("Mage", emptyMap(), mapOf("face" to 6)), avatar = null)
        assertEquals(listOf(1, 0, 1, 1), listOf("avatar_hero", "avatar_face", "lantern_badge", "avatar_zzz").map(::there))
    }

    @Test
    fun newFilesOfAPackageAreAskedForAgain() {
        val changes = MutableStateFlow(1)
        var asked = 0
        val files = PackFiles(picture = { _, _ -> null }, info = { asked++; null }, changes = changes)
        val hat = LanternGear.Owned("moss", GearInfo("hat", "head", "wit", name = "Hat", text = ""), GearRow("hat", "wit", 1, 1, 1))
        runBlocking { assertNotNull(HeroArtFile.load(ApplicationProvider.getApplicationContext<android.app.Application>().assets)) }
        compose.setContent {
            CompositionLocalProvider(LocalPackFiles provides files) {
                OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = null, animate = false, onAvatarClick = {}, hero = HeroLook("Mage", mapOf("head" to hat)))
            }
        }
        compose.waitForIdle()
        val before = asked
        changes.value = 2
        compose.waitForIdle()
        assertTrue("asked $before, then $asked times", before > 0 && asked > before)
    }

    @Test
    fun withoutAHeroTheEmojiStays() {
        header(null, avatar = null)
        assertEquals(listOf(0, 1), listOf("avatar_hero", "avatar_face").map(::there))
    }

    @Test
    fun anUploadedPictureGoesBeforeTheHero() {
        header(HeroLook("Mage"), avatar = AvatarImage(File("not-there.png"), 1L))
        assertEquals(0, there("avatar_hero"))
    }

    @Test
    fun theLabelUsesTheWordOfTheStoryBeingPlayed() {
        compose.setContent {
            OptiHeader(CharacterEntity(updatedAt = 0L), onGear = {}, avatar = null, animate = false, onAvatarClick = {}, embers = 8, emberWord = "spore")
        }
        compose.onNodeWithContentDescription("Open The Lantern Road, 8 spores waiting").assertIsDisplayed()
    }
}
