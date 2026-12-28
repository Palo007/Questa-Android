package com.example.ui.settings

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.ui.CardPrefs
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class AppearanceActions : SettingsActions {
    val calls = mutableListOf<String>()
    override fun openOption(key: String?) { calls += "option:$key" }
    override fun setWidth(px: Int) { calls += "width:$px" }
    override fun setNotesLines(n: Int) { calls += "notes:$n" }
    override fun setShowStreaks(on: Boolean) { calls += "showStreaks:$on" }
    override fun setHideSyncDiag(on: Boolean) { calls += "hideSyncDiag:$on" }
    override fun setHideConflictDecisions(on: Boolean) { calls += "hideConflicts:$on" }
    override fun setHaptics(on: Boolean) { calls += "haptics:$on" }
    override fun chooseHaptics(on: Boolean) { calls += "chooseHaptics:$on" }
    override fun testVibration(): HapticsDiag { calls += "testVibration"; return HapticsDiag() }
    override fun browseAvatarImage() { calls += "browse" }
    override fun removeAvatarImage() { calls += "remove" }
}

/** WP-8.15: the Appearance / Activity Feed / Haptics / avatar rows with Opti's labels and values. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppearanceRowsScreenTest {

    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    @Test fun appearance_category_rows_and_values() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(category = "appearance"), a) }
        rule.onNodeWithText("🎨 Appearance").assertIsDisplayed()
        rule.onNodeWithText("Interface width").assertDoesNotExist()
        rule.onNodeWithTag("multi_width").assertDoesNotExist()
        rule.onNodeWithText("Note lines").assertIsDisplayed()
        rule.onNodeWithText("3 lines ›").assertIsDisplayed()
        rule.onNodeWithText("Card thickness").assertIsDisplayed()
        rule.onNodeWithTag("cardThick_value").assertTextEquals("Default")
        rule.onNodeWithText("Streak badges").assertIsDisplayed()
        rule.onNodeWithTag("multi_notes").performClick()
        rule.onNodeWithTag("toggle_showStreaks").performClick()
        assertEquals(listOf("option:notes", "showStreaks:false"), a.calls)
    }

    @Test fun language_row_is_on_the_settings_sheet_itself() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(), a) }
        rule.onNodeWithTag("multi_language").performScrollTo().performClick()
        assertEquals(listOf("option:language"), a.calls)
    }

    @Test fun appearance_category_has_no_language_row() {
        rule.setContent { SettingsScreen(SettingsUiState(category = "appearance"), AppearanceActions()) }
        rule.onNode(hasTestTag("multi_language") and hasAnyAncestor(hasTestTag("category_appearance"))).assertDoesNotExist()
    }

    @Test fun slider_value_label_follows_the_pref() {
        rule.setContent { SettingsScreen(SettingsUiState(category = "appearance", card = CardPrefs(cardThick = 14, widthPx = 720, notesLines = 1)), AppearanceActions()) }
        rule.onNodeWithTag("cardThick_value").assertTextEquals("+14 px")
        rule.onNodeWithText("1 line ›").assertIsDisplayed()
    }

    @Test fun width_menu_is_gone() {
        rule.setContent { SettingsScreen(SettingsUiState(option = "width"), AppearanceActions()) }
        rule.onNodeWithTag("width_560").assertDoesNotExist()
        rule.onNodeWithText("Slim").assertDoesNotExist()
    }

    @Test fun notes_menu_offers_off_1_2_3_5() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(option = "notes"), a) }
        rule.onNodeWithText("Note lines on cards").assertIsDisplayed()
        listOf(0, 1, 2, 3, 5).forEach { rule.onNodeWithTag("notes_$it").performClick() }
        assertEquals(listOf("notes:0", "notes:1", "notes:2", "notes:3", "notes:5"), a.calls)
    }

    @Test fun activity_feed_has_only_the_two_hide_toggles() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(category = "activityFeed"), a) }
        rule.onNodeWithText("Hide sync & diagnostic events").assertIsDisplayed()
        rule.onNodeWithText("Hide conflict decisions").assertIsDisplayed()
        rule.onNodeWithTag("category_activityFeed").assertIsDisplayed()
        rule.onNode(hasTestTag("toggle_pause") and hasAnyAncestor(hasTestTag("category_activityFeed"))).assertDoesNotExist()
        val top = { t: String -> rule.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("Hide sync & diagnostic events") < top("Hide conflict decisions"))
        rule.onNodeWithTag("toggle_hideSyncDiag").performClick()
        rule.onNodeWithTag("toggle_hideConflictDecisions").performClick()
        assertEquals(listOf("hideSyncDiag:false", "hideConflicts:true"), a.calls)
    }

    @Test fun haptics_label_opens_the_menu_with_diagnostics_and_test() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(category = "interaction"), a) }
        rule.onNodeWithTag("toggle_haptics_label").performClick()
        assertEquals(listOf("option:haptics"), a.calls)
    }

    @Test fun haptics_menu() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(option = "haptics", hapticsDiag = HapticsDiag("performHapticFeedback", true, 3)), a) }
        rule.onNodeWithText(AppearanceTexts.HAPTICS_HINT).assertIsDisplayed()
        rule.onNodeWithTag("haptics_diag").assertTextEquals("API: performHapticFeedback · Last: true · Count: 3")
        rule.onNodeWithText("Test vibration").performClick()
        rule.onNodeWithTag("haptics_off").performClick()
        assertEquals(listOf("testVibration", "chooseHaptics:false"), a.calls)
    }

    @Test fun avatar_browse_and_remove() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(hasAvatarImage = false), a) }
        rule.onNodeWithTag("avatar_remove").assertDoesNotExist()
        rule.onNodeWithText("Browse image").performClick()
        assertEquals(listOf("browse"), a.calls)
    }

    @Test fun avatar_remove_shows_with_an_image() {
        val a = AppearanceActions()
        rule.setContent { SettingsScreen(SettingsUiState(hasAvatarImage = true), a) }
        rule.onNodeWithTag("avatar_remove").performClick()
        assertEquals(listOf("remove"), a.calls)
    }
}
