package com.example.ui.settings

import com.example.text.tr
import com.example.data.sync.shownError
import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.data.sync.ExportSections
import com.example.data.sync.Section
import com.example.ui.gestures.DeviceBuzz
import com.example.ui.gestures.systemHapticFeedbackEnabled
import com.example.ui.theme.OptiRootTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** How often the open Notifications option reads "N scheduled" and "Last checked" again. */
private const val REMINDER_ROWS_MS = 10_000L

/**
 * WP-8.14: hosts [SettingsScreen] for the Dashboard: the route from [route] (null = closed), the
 * ViewModel's one-shot requests (toasts, the auth URL, the permission prompt, the document
 * pickers), the export Save / Share step, and the first-connect dialog, which can open while
 * Settings is closed (a Sync now from elsewhere, or the OAuth return).
 */
@Composable
/**
 * [onRepairHistory] (CR-KT-022): the "Restore completion history" button, the manual re-run of
 * the one-shot event-log backfill.
 */
fun SettingsHost(vm: SettingsViewModel, route: SettingsRoute?, onClose: () -> Unit, onRepairHistory: () -> Unit = {}, lantern: @Composable () -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportSections by remember { mutableStateOf<Set<Section>?>(null) }
    // Section keys for the open Save dialog: Android may end the app behind it.
    var pendingSave by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }

    val openNotificationSettings = {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            vm.onSystemSettingsOpened()
        } catch (e: Exception) {
            Toast.makeText(context, tr("Error: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_SHORT).show()
        }
    }
    val prompt = remember { PermissionPrompt() }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted && prompt.wasNotShown(mayExplain(context), SystemClock.elapsedRealtime())) openNotificationSettings() // clock-ok:scheduler-debounce (time since the question)
        else vm.onNotificationPermissionResult(granted)
    }
    // WP-8.15 (PX-90): Opti `faceFile` (PNG, JPEG or GIF).
    val avatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.setAvatarImage(it) }
    }
    // WP-8.15 (PX-91): the Test vibration buzz is the Dashboard's. WP-8.I (W7): 8.16's DeviceBuzz,
    // Opti `buzz(50)` (VIBRATE one-shot). Returns true like navigator.vibrate.
    DisposableEffect(vm) {
        vm.bindHaptics(
            { DeviceBuzz(context) { true }.buzz(50); true },
            systemHapticsOff = !systemHapticFeedbackEnabled(context),
        )
        onDispose { vm.bindHaptics(null) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            // A file in cloud storage is downloaded first: not on the main thread.
            vm.importFile(withContext(Dispatchers.IO) { fileSize(context, uri) }) {
                withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText().removePrefix("\uFEFF") } ?: throw java.io.IOException("The file could not be opened") }
            }
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        val sections = pendingSave?.let { keys -> Section.entries.filter { it.key in keys }.toSet() }
        pendingSave = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            saveFile(context, uri, tr("Backup Saved/Downloaded Successfully!"), onSaved = { sections?.let { vm.onExported(it, shared = false) } }) {
                vm.exportText(sections ?: throw java.io.IOException("nothing was saved, please try again"))
            }
        }
    }

    val writeSafetyCopy: (Uri?) -> Unit = { uri ->
        if (uri != null) scope.launch { saveFile(context, uri, tr("Safety copy saved")) { vm.safetyCopyText() } }
    }

    val safetySaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), writeSafetyCopy)
    // The damaged file is plain text; as JSON the system could add .json to its name.
    val damagedSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), writeSafetyCopy)

    // WP-8.14-R1: "Export diagnostics" goes through the same Save dialog as Export.
    val diagSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            saveFile(context, uri, tr("Downloaded!")) {
                vm.diagnosticsExportText() ?: throw java.io.IOException("nothing was saved, please try again")
            }
        }
    }

    LaunchedEffect(vm) {
        launch { vm.diagExportRequests.collect { diagSaveLauncher.launch(it) } }
        launch { vm.safetyRequests.collect { (if (it.endsWith(".txt")) damagedSaveLauncher else safetySaveLauncher).launch(it) } }
        launch { vm.toasts.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() } }
        launch { vm.closeRequests.collect { onClose() } }
        launch {
            vm.openUrl.collect { uri ->
                try {
                    // WP-8.12-U1: Custom Tab in the app's task (fallback: plain browser).
                    OAuthBrowser.open(context, uri)
                } catch (e: Exception) {
                    Toast.makeText(context, tr("Error: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_SHORT).show()
                }
            }
        }
        launch {
            vm.permissionRequests.collect {
                when (vm.state.value.notificationPermission) {
                    "granted" -> vm.onNotificationPermissionResult(true)
                    // Never asked, or refused: only Android knows whether it still shows its question.
                    "default" -> {
                        prompt.asked(mayExplain(context), SystemClock.elapsedRealtime()) // clock-ok:scheduler-debounce
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    // Switched off in Android's own settings: there is no question for that.
                    else -> openNotificationSettings()
                }
            }
        }
        launch {
            vm.exactAlarmRequests.collect {
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) {
                        Toast.makeText(context, tr("Error: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        launch {
            vm.appInfoRequests.collect {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    Toast.makeText(context, tr("Error: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_SHORT).show()
                }
            }
        }
        launch { vm.importRequests.collect { importLauncher.launch("*/*") } }
        launch { vm.avatarRequests.collect { avatarLauncher.launch(AvatarStore.PICKER_TYPES) } }
        launch { vm.exportRequests.collect { exportSections = it } }
    }

    if (route != null) {
        // Also after coming back: a permission may have been given in the Android settings.
        LifecycleResumeEffect(route) {
            vm.refresh()
            onPauseOrDispose { }
        }
        // The Notifications rows are read once per refresh: keep them true while they are in view.
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val remindersInView = state.option == "notifications"
        LaunchedEffect(lifecycle, remindersInView) {
            if (remindersInView) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    vm.refreshReminders()
                    delay(REMINDER_ROWS_MS)
                }
            }
        }
        // Read in the ACTIVITY composition: inside the Dialog window the insets came back 0 on the
        // phone (Android 16), so safeDrawingPadding alone left the version under the nav bar.
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Dialog(onDismissRequest = { vm.close() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            // targetSdk 36 is edge-to-edge: keep the last row (Reset everything + version) above the nav bar.
            // decorFitsSystemWindows = false lets safeDrawing see the real bars (same fix as DiagnosticsScreen):
            // with the default, Android 15+ drew the window under the nav bar and hid the version.
            Column(Modifier.fillMaxWidth().safeDrawingPadding().padding(bottom = navBottom).padding(12.dp)) {
                SettingsScreen(state, vm, route, onRepairHistory, lantern)
            }
        }
    } else {
        SettingsModalDialogs(state, vm)
    }

    state.firstConnect?.let { p ->
        FirstConnectDialog(p, onChoice = { vm.chooseFirstConnect(it) }, onDismiss = { vm.dismissFirstConnect() })
    }

    exportSections?.let { sections ->
        Dialog(onDismissRequest = { exportSections = null }) {
            Column(
                Modifier.fillMaxWidth()
                    .background(OptiRootTokens.Bg, RoundedCornerShape(16.dp))
                    .border(BorderStroke(1.dp, OptiRootTokens.Line), RoundedCornerShape(16.dp))
                    .padding(20.dp)
                    .testTag("export_options"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(tr("Export Backup"), fontSize = 18.sp, color = OptiRootTokens.Ink)
                OptiButton(tr("Download / Save File"), Kind.GHOST, Modifier.fillMaxWidth().testTag("export_save")) {
                    exportSections = null
                    pendingSave = ArrayList(sections.map { it.key })
                    val name = if (ExportSections.isFull(sections)) "questa-backup" else "questa-partial"
                    saveLauncher.launch("$name-${state.nowMs}.json")
                }
                OptiButton(tr("Share via App"), Kind.GHOST, Modifier.fillMaxWidth().testTag("export_share")) {
                    exportSections = null
                    scope.launch {
                        try {
                            val text = vm.exportText(sections)
                            val cacheFile = File(context.cacheDir, "questa_backup.json")
                            withContext(Dispatchers.IO) { cacheFile.writeText(text) }
                            val fileUri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", cacheFile)
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, fileUri)
                                putExtra(Intent.EXTRA_SUBJECT, "Questa RPG Backup")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(share, tr("Share Backup File")))
                            vm.onExported(sections, shared = true)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(context, tr("Share error: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_LONG).show()
                        }
                    }
                }
                OptiButton(tr("Cancel"), Kind.GHOST, Modifier.fillMaxWidth()) { exportSections = null }
            }
        }
    }
}

/** Android's own question "Allow notifications?": was it shown, or refused at once without a window? */
internal class PermissionPrompt {
    private var couldExplain = false
    private var askedAt = Long.MIN_VALUE / 2

    fun asked(mayExplain: Boolean, nowMs: Long) {
        couldExplain = mayExplain
        askedAt = nowMs
    }

    /**
     * After two refusals Android answers "no" by itself. A window that the user waved away looks the
     * same ([mayExplain] is false before and after), only no user is that fast.
     */
    fun wasNotShown(mayExplain: Boolean, nowMs: Long): Boolean = !couldExplain && !mayExplain && nowMs - askedAt < NO_WINDOW_MS

    private companion object {
        const val NO_WINDOW_MS = 1_000L
    }
}

private fun mayExplain(context: Context): Boolean = Build.VERSION.SDK_INT >= 33 &&
    OAuthBrowser.findActivity(context)?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true

/** The size of a picked file, or null when its app does not tell. */
internal fun fileSize(context: Context, uri: Uri): Long? = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.SIZE)
        if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getLong(i).takeIf { it > 0 } else null
    }
} catch (e: Exception) {
    null
}

/**
 * Writes [text] to the file the user picked and tells the result. The system makes the file before
 * this runs, so a failed save deletes it: an empty or half file must not look like a backup. An
 * older file that was not touched yet stays. A save goes on when the screen is rebuilt or closed.
 */
internal suspend fun saveFile(
    context: Context, uri: Uri, done: String, onSaved: () -> Unit = {}, text: suspend () -> String,
): Unit = withContext(NonCancellable) {
    var begun = false
    try {
        val content = text()
        withContext(Dispatchers.IO) {
            // "wt" shortens the file: over a longer one some storage apps left its old end, and the backup was unreadable.
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("The file could not be opened")
            begun = true
            out.use { it.write(content.toByteArray()) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        withContext(Dispatchers.IO) { deleteFailedSave(context, uri, begun) }
        Toast.makeText(context, tr("Export Failed: {error}", "error" to shownError(e.localizedMessage)), Toast.LENGTH_LONG).show()
        return@withContext
    }
    onSaved()
    Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
}

/** Deletes the file the user made for a save that failed; one with older content only when it was [begun]. */
internal fun deleteFailedSave(context: Context, uri: Uri, begun: Boolean) {
    try {
        val resolver = context.contentResolver
        if (begun || resolver.openFileDescriptor(uri, "r")?.use { it.statSize } == 0L) DocumentsContract.deleteDocument(resolver, uri)
    } catch (e: Exception) {
        // Not every storage app can delete; the message tells of the failed save.
    }
}
