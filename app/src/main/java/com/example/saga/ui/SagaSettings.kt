package com.example.saga.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.sync.SafetyCopies
import com.example.ui.settings.AppearanceTexts
import com.example.ui.settings.ColTitle
import com.example.ui.settings.ConfirmOp
import com.example.ui.settings.Kind
import com.example.ui.settings.OptiButton
import com.example.ui.settings.SettingsActions
import com.example.ui.settings.SettingsConfirm
import com.example.ui.settings.SettingsModalDialogs
import com.example.ui.settings.SettingsUiState
import com.example.ui.settings.ToggleSetting
import com.example.ui.settings.localDateTime
import com.example.ui.theme.OptiRootTokens

/** The two file pickers of the game's save file. */
class SagaFiles(val save: () -> Unit, val load: () -> Unit)

/**
 * Call where the composition always runs, not inside the Settings dialog: a result that comes back
 * after Android restarted the app finds its launcher only if that is registered again.
 */
@Composable
fun rememberSagaFiles(viewModel: SagaViewModel): SagaFiles {
    val context = LocalContext.current.applicationContext
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportTo(uri)
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFrom(uri) { say(if (it) "Game loaded" else "The game could not be loaded from that file") }
    }
    return SagaFiles(
        save = { export.launch("lantern-road-save.json") },
        load = { load.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
    )
}

/** The game's part of the Settings sheet: the switch, the save file and the art credits. */
@Composable
fun SagaSettingsBlock(viewModel: SagaViewModel, files: SagaFiles) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ColTitle(AppearanceTexts.LANTERN_LABEL, AppearanceTexts.LANTERN_LABEL + "\n" + AppearanceTexts.LANTERN_TIP)
        ToggleSetting(AppearanceTexts.LANTERN_LABEL, AppearanceTexts.LANTERN_DESC, enabled, "toggle_lantern") {
            viewModel.setEnabled(it)
        }
        if (enabled) {
            val strip by viewModel.strip.collectAsStateWithLifecycle()
            ToggleSetting(AppearanceTexts.LANTERN_STRIP_LABEL, AppearanceTexts.LANTERN_STRIP_DESC, strip, "toggle_lantern_strip") {
                viewModel.setStrip(it)
            }
            OptiButton("Save game to a file", Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_export")) {
                files.save()
            }
            OptiButton("Load game from a file", Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_import")) {
                files.load()
            }
            val copy by viewModel.lastCopy.collectAsStateWithLifecycle()
            copy?.let { c ->
                val context = LocalContext.current.applicationContext
                SagaCopyRow(c) {
                    viewModel.goBackTo(c) { ok ->
                        Toast.makeText(context, if (ok) "Game loaded" else "The safety copy could not be loaded", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            Text(AppearanceTexts.LANTERN_CREDITS, fontSize = 11.sp, color = OptiRootTokens.Muted, modifier = Modifier.testTag("lantern_credits"))
        }
    }
}

/** The way back to the game that was replaced last. Asks first, with the question dialog of Settings. */
@Composable
internal fun SagaCopyRow(copy: SafetyCopies.Copy, onGoBack: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val from = localDateTime(copy.savedAt)
    Text(
        "Safety copy of the game from $from, kept before another game replaced it.",
        fontSize = 11.sp, color = OptiRootTokens.Muted, modifier = Modifier.testTag("lantern_copy_line"),
    )
    OptiButton("Go back to the safety copy", Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_copy")) {
        asking = true
    }
    if (!asking) return
    // Only the look of IMPORT's question is used: the answer stays here.
    val question = SettingsConfirm(
        ConfirmOp.IMPORT, "Go back",
        "Replace the game on this phone with the safety copy from $from? A copy of the present game is kept first.",
    )
    SettingsModalDialogs(
        SettingsUiState(confirm = question),
        object : SettingsActions {
            override fun confirm(op: ConfirmOp) {
                asking = false
                onGoBack()
            }

            override fun dismissConfirm() {
                asking = false
            }
        },
    )
}
