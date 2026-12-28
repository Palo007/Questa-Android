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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.sync.SafetyCopies
import com.example.saga.PackLabel
import com.example.text.tr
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
import com.example.ui.settings.saveFile
import com.example.ui.theme.OptiRootTokens
import kotlinx.coroutines.launch

/** The file pickers of the game. Saving the game itself is part of the Questa export. */
class SagaFiles(val load: () -> Unit, val saveDamaged: (SafetyCopies.Copy) -> Unit)

/**
 * Call where the composition always runs, not inside the Settings dialog: a result that comes back
 * after Android restarted the app finds its launcher only if that is registered again.
 */
@Composable
fun rememberSagaFiles(viewModel: SagaViewModel): SagaFiles {
    val context = LocalContext.current.applicationContext
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFrom(uri) { say(if (it) tr("Game loaded") else tr("The game could not be loaded from that file")) }
    }
    val scope = rememberCoroutineScope()
    // Plain text; as JSON the system could add .json to its name.
    val damaged = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch { saveFile(context, uri, tr("Safety copy saved")) { viewModel.damagedText() } }
    }
    return SagaFiles(
        load = { load.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
        saveDamaged = { damaged.launch("questa-damaged-${it.savedAt}.txt") },
    )
}

/** Opens the file choice for a story package. Call where the composition always runs, see [rememberSagaFiles]. */
@Composable
internal fun rememberPackagePicker(viewModel: SagaViewModel): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.checkPackage(uri)
    }
    // Every type: nobody knows .questapack, so each file app calls it something else.
    return { picker.launch(arrayOf("*/*")) }
}

/** Asks where to save a story as a file. Call where the composition always runs, see [rememberSagaFiles]. */
@Composable
internal fun rememberStoryExport(viewModel: SagaViewModel): (PackLabel) -> Unit {
    var id by rememberSaveable { mutableStateOf("") } // Android may restart the app behind the file choice
    // No type of its own, so nothing is added to the name.
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) viewModel.exportStory(id, uri)
    }
    return {
        id = it.id
        saver.launch(it.fileName)
    }
}

/** The game's part of the Settings sheet: the switch, loading a save file, the safety copy and the art credits. */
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
            SagaLoadButton(files.load)
            val copy by viewModel.lastCopy.collectAsStateWithLifecycle()
            copy?.let { c ->
                val context = LocalContext.current.applicationContext
                SagaCopyRow(c) {
                    viewModel.goBackTo(c) { ok ->
                        Toast.makeText(context, if (ok) tr("Game loaded") else tr("The safety copy could not be loaded"), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val damaged by viewModel.damagedCopy.collectAsStateWithLifecycle()
            damaged?.let { c -> SagaDamagedRow(c) { files.saveDamaged(c) } }
            Text(screenText()(AppearanceTexts.LANTERN_CREDITS), fontSize = 11.sp, color = OptiRootTokens.Muted, modifier = Modifier.testTag("lantern_credits"))
        }
    }
}

/** The way back to the game that was replaced last. Asks first, with the question dialog of Settings. */
@Composable
internal fun SagaCopyRow(copy: SafetyCopies.Copy, onGoBack: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val from = localDateTime(copy.savedAt)
    Text(
        tr("Safety copy of the game from {from}, kept before another game replaced it.", "from" to from),
        fontSize = 11.sp, color = OptiRootTokens.Muted, modifier = Modifier.testTag("lantern_copy_line"),
    )
    OptiButton(tr("Go back to the safety copy"), Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_copy")) {
        asking = true
    }
    if (!asking) return
    SagaQuestion(tr("Go back"), tr("Replace the game on this phone with the safety copy from {from}? A copy of the present game is kept first.", "from" to from), { asking = false }) {
        asking = false
        onGoBack()
    }
}

/** The text of a game that could not be read: it can only be saved to a file. */
@Composable
internal fun SagaDamagedRow(copy: SafetyCopies.Copy, onSave: () -> Unit) {
    Text(
        tr("A game that could not be read was replaced on {date}. Its text is kept here. It cannot be loaded.", "date" to localDateTime(copy.savedAt)),
        fontSize = 11.sp, color = OptiRootTokens.Muted, modifier = Modifier.testTag("lantern_damaged_line"),
    )
    OptiButton(tr("Save damaged game"), Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_damaged"), onClick = onSave)
}

/** "Load game from a file". Asks first: the file replaces the present game. */
@Composable
internal fun SagaLoadButton(onLoad: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    OptiButton(tr("Load game from a file"), Kind.GHOST, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lantern_import")) {
        asking = true
    }
    if (asking) SagaQuestion(tr("Load game"), tr("Replace the game on this phone with the game from a file? A copy of the present game is kept first."), { asking = false }) {
        asking = false
        onLoad()
    }
}

/** Only the look of the Settings questions is used: the answer stays here. */
@Composable
internal fun SagaQuestion(title: String, text: String, onNo: () -> Unit, yes: String = screenText()("Yes"), no: String = screenText()("Cancel"), onYes: () -> Unit) = SettingsModalDialogs(
    SettingsUiState(confirm = SettingsConfirm(ConfirmOp.IMPORT, title, text, yes, no)),
    object : SettingsActions {
        override fun confirm(op: ConfirmOp) = onYes()
        override fun dismissConfirm() = onNo()
    },
)
