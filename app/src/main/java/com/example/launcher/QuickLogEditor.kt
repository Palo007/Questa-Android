package com.example.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entities.QuickLogMode
import com.example.ui.theme.TextSecondary

/**
 * WP-8.13: the per-habit "Android shortcut" control of the Opti habit sheet (app.js:6006-6011):
 * a 4-way segment Off / +1 / −1 / +1 and −1, and the hint below it. Only for habits.
 * Wiring into `TaskEditSheet` is a patch for the DashboardScreen owner (WP-8.13_NOTES.md patch D-1).
 */
object QuickLogEditorText {
    const val LABEL = "Android shortcut"
    const val HINT = "Long-press items in the Android app. Only the buttons this habit has are used. The menu shows about 4 items."
    /** Opti's option order and labels. */
    val OPTIONS: List<Pair<QuickLogMode, String>> = listOf(
        QuickLogMode.OFF to "Off",
        QuickLogMode.UP to "+1",
        QuickLogMode.DOWN to "−1",
        QuickLogMode.BOTH to "+1 and −1",
    )
}

@Composable
fun QuickLogShortcutEditor(value: QuickLogMode?, onChange: (QuickLogMode) -> Unit, modifier: Modifier = Modifier) {
    val current = value ?: QuickLogMode.OFF
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(QuickLogEditorText.LABEL, fontSize = 13.sp, color = TextSecondary)
        // Option C segmented control (track #1D1233, accent selected segment).
        com.example.ui.Segmented(
            options = QuickLogEditorText.OPTIONS.map { (mode, label) -> mode.name.lowercase() to label },
            selected = current.name.lowercase(),
            onSelect = { key -> QuickLogEditorText.OPTIONS.firstOrNull { it.first.name.lowercase() == key }?.let { onChange(it.first) } },
            modifier = Modifier.fillMaxWidth(),
            tagPrefix = "ql_",
        )
        Text(QuickLogEditorText.HINT, fontSize = 12.sp, color = TextSecondary)
    }
}
