package com.example.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.data.local.entities.CharacterEntity
import com.example.ui.gestures.CardTestHost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Orb of Rebirth: its card in the shop and its question. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RebirthDialogTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    @Test fun `the present class is picked first and the chosen one is told`() {
        val told = mutableListOf<String>()
        rule.setContent {
            RebirthDialog(CharacterEntity(cls = "Mage", lvl = 7, gold = 300.0, updatedAt = 1L), onConfirm = { told += it }, onDismiss = {})
        }
        rule.onNodeWithTag("rebirth_Mage").assertIsSelected()
        rule.onNodeWithText("It costs 100 gold", substring = true).assertExists()
        rule.onNodeWithTag("rebirth_Bard").performScrollTo().performClick()
        rule.onNodeWithTag("rebirth_Bard").assertIsSelected()
        assertEquals(emptyList<String>(), told)
        rule.onNodeWithTag("rebirth_confirm").performClick()
        assertEquals(listOf("Bard"), told)
    }

    @Test fun `from level 50 no price is named`() {
        rule.setContent { RebirthDialog(CharacterEntity(cls = "x", lvl = 50, updatedAt = 1L), onConfirm = {}, onDismiss = {}) }
        rule.onNodeWithTag("rebirth_Warrior").assertIsSelected()
        rule.onNodeWithText("It costs", substring = true).assertDoesNotExist()
    }

    @Test fun `the card shows Free and asks`() {
        var asked = 0
        rule.setContent {
            CardTestHost {
                Box(Modifier.height(600.dp)) {
                    RewardsTabContent(
                        rewards = emptyList(), onBuy = {}, onBuyPotion = {}, onEdit = {}, onPersistOrder = {},
                        rebirthCost = 0.0, onRebirth = { asked++ },
                    )
                }
            }
        }
        rule.onNodeWithText("Free").assertExists()
        rule.onNodeWithText("Orb of Rebirth").performClick()
        rule.runOnIdle { assertEquals(1, asked) }
    }
}
