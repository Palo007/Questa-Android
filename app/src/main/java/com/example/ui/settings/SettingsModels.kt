package com.example.ui.settings

import com.example.data.sync.SafetyCopies
import com.example.data.sync.FirstConnectPreview
import com.example.data.sync.ImportMode
import com.example.data.sync.ExportSections
import com.example.data.sync.Section
import com.example.data.sync.auth.AuthState
import com.example.data.sync.backup.AutoBackupEnabled
import com.example.text.AppText
import com.example.text.tr
import com.example.text.trn
import com.example.ui.CardPrefs

/** WP-8.14: which part of Settings to show. [Dropbox] scrolls to the Sync block, [Backup] (CR-KT-014) to "Backup & transfer". */
enum class SettingsRoute { Root, Dropbox, Backup }

/** Intent extra that opens Settings (value [OPEN_SETTINGS_DROPBOX] opens the Sync block). */
const val EXTRA_OPEN_SETTINGS = "openSettings"
const val OPEN_SETTINGS_DROPBOX = "dropbox"
/** CR-KT-014: the prune warning's "Back up now". */
const val OPEN_SETTINGS_BACKUP = "backup"

/** The route for an [EXTRA_OPEN_SETTINGS] value: null = no extra, "dropbox" = Dropbox, else Root. */
fun settingsRouteForExtra(value: String?): SettingsRoute? = when (value) {
    null -> null
    OPEN_SETTINGS_DROPBOX -> SettingsRoute.Dropbox
    OPEN_SETTINGS_BACKUP -> SettingsRoute.Backup
    else -> SettingsRoute.Root
}

/** A confirm dialog the ViewModel asked for (Opti `confirmDialog(title, text)`: "Yes" / "Cancel"). */
data class SettingsConfirm(
    val op: ConfirmOp,
    val title: String,
    val text: String,
    val yes: String = tr("Yes"),
    val no: String = tr("Cancel"),
)

enum class ConfirmOp { DISCONNECT, FORCE_PUSH, FORCE_PULL, FORCE_PUSH_EVENTS, CONNECT_FORCE_PUSH, RESET, FIRST_CONNECT_PUSH, IMPORT, IMPORT_LARGE, SHARED_SAVED }

/** Opti `alertDialog(title, text)`: one "OK" button. */
/** [summary]: Opti `eventImportSummaryHTML` table under the text (import dialogs only). */
data class SettingsAlert(val title: String, val text: String, val summary: com.example.data.sync.ImportSummary? = null)

/** One row of Opti's export/import section picker (`_ioRowsHTML`). */
data class SectionRow(val section: Section, val label: String, val hint: String, val count: Int?)

/** Opti `showImportSectionPicker` / `showExportSectionPicker` state. */
data class SectionPickerState(
    val import: Boolean,
    val rows: List<SectionRow>,
    val selected: Set<Section>,
    val mode: ImportMode = ImportMode.REPLACE,
    /** Import only: `_backup.partial` of the file. */
    val partialFile: Boolean = false,
    /** Import only: sections not in the file (Opti `missing`). */
    val missing: List<Section> = emptyList(),
    /** Import only: how far both games are. */
    val gameLine: String? = null,
) {
    val picked: List<Section> get() = rows.map { it.section }.filter { it in selected }

    /** Opti's `refresh()` note under the buttons. */
    val note: String get() {
        val p = picked
        if (import) {
            if (p.isEmpty()) return tr("Tick at least one part.")
            val parts = trn("{n} part", "{n} parts", p.size)
            var t = if (mode == ImportMode.MERGE) tr("{parts} · Merge.", "parts" to parts) else tr("{parts} · Replace.", "parts" to parts)
            if (Section.EVENTS in selected) t += " " + tr("Your event log is only added to, never cleared.")
            return t
        }
        return when {
            p.isEmpty() -> tr("Tick at least one box.")
            ExportSections.isFull(p) -> tr("Full backup · questa-backup-….json")
            else -> tr("Partial export · questa-partial-….json · restores only the ticked boxes.")
        }
    }
}

/** Everything the Settings sheet renders. */
data class SettingsUiState(
    val charName: String = "Adventurer",
    val charFace: String = "🧙",
    val connected: Boolean = false,
    /** The stored Dropbox app key, or "" when none is stored. */
    val appKey: String = "",
    /** The app key dialog is open. */
    val appKeyDialog: Boolean = false,
    val reconnectRequired: Boolean = false,
    val lastSyncAt: Long = 0L,
    val lastSyncError: String? = null,
    val lastBackupError: String? = null,
    val deviceId: String = "",
    val deviceName: String = "",
    val autoBackup: AutoBackupEnabled = AutoBackupEnabled(),
    val haptics: Boolean = true,
    val saveBtnTop: Boolean = false,
    val notificationsEnabled: Boolean = false,
    /** Opti `Notification.permission`: "granted", "denied" or "default". */
    val notificationPermission: String = "default",
    /** null below API 31 (no exact-alarm permission there). */
    val exactAlarmsAllowed: Boolean? = null,
    /** The phone's battery saver watches this app: some phones then hold its alarms until it is opened. */
    val batterySaverOn: Boolean = false,
    val paused: Boolean = false,
    val lastExportTs: Long = 0L,
    /** Newest first. */
    val safetyCopies: List<SafetyCopies.Copy> = emptyList(),
    /** The damaged Dropbox file a forced push replaced. Only to save, not to import. */
    val damagedCopy: SafetyCopies.Copy? = null,
    /** Opti `hlcSkewMs() > HLC_RATCHET_TOLERANCE_MS`. */
    val clockAhead: Boolean = false,
    /** The start-up migrations failed on this launch (8.I W3 review): data may be missing. */
    val startupFailed: Boolean = false,
    /** Linked, no valid base: nothing syncs until the first-connect choice (review fix 1). */
    val firstConnectPending: Boolean = false,
    val appVersion: String = "",
    val nowMs: Long = 0L,
    // WP-8.22-B: Bubblewrap quick-log rows (com.example.launcher.QuickLogStatus).
    val authState: AuthState = AuthState.NOT_LINKED,
    val waitingToUpload: Int = 0,
    val remindersScheduled: Int = 0,
    val remindersLastChecked: Long = 0L,
    val confirm: SettingsConfirm? = null,
    val alert: SettingsAlert? = null,
    val firstConnect: FirstConnectPreview? = null,
    val picker: SectionPickerState? = null,
    /** The Level-2 category sheet ("interaction", "activityFeed", "appearance") or null. */
    val category: String? = null,
    /** The foreground option menu (Opti `openOpt(key)`) or null. */
    val option: String? = null,
    /** WP-8.15: the Appearance values (the same DataStore keys [com.example.ui.LocalCardPrefs] reads). */
    val card: CardPrefs = CardPrefs(),
    /** WP-8.15: the two Activity Feed hide toggles. */
    val feed: FeedFilters = FeedFilters(),
    /** WP-8.15: an uploaded avatar image exists (Opti `S.char.faceImg`): shows "Remove". */
    val hasAvatarImage: Boolean = false,
    /** WP-8.15: Opti `getBuzzDiag()`. */
    val hapticsDiag: HapticsDiag = HapticsDiag(),
    /** WP-8.14-R1: the Diagnostics screen (5 version taps) or null. */
    val diagnostics: DiagnosticsView? = null,
) {
    /** Opti `devId.slice(0, 6)`. */
    val deviceShort: String get() = deviceId.take(6)

    /** [autoBackupSummary] for the screen. */
    val autoBackupShown: String get() = listOfNotNull(
        tr("backup|4-hourly").takeIf { autoBackup.fourHour },
        tr("backup|Daily").takeIf { autoBackup.daily },
        tr("backup|Weekly").takeIf { autoBackup.weekly },
        tr("backup|Monthly").takeIf { autoBackup.monthly },
    ).joinToString(", ").ifEmpty { tr("Off") }

    /** Opti's auto-backup row value: the enabled tiers, or "Off". English: the diagnostic report takes it. */
    val autoBackupSummary: String get() {
        val l = mutableListOf<String>()
        if (autoBackup.fourHour) l.add("4-hourly")
        if (autoBackup.daily) l.add("Daily")
        if (autoBackup.weekly) l.add("Weekly")
        if (autoBackup.monthly) l.add("Monthly")
        return if (l.isEmpty()) "Off" else l.joinToString(", ")
    }
}

/** Opti's exact user-facing strings (app.js / sync.js at 7d5d4f3) and the card's first-connect strings. */
object SettingsTexts {
    val SYNC_TIP: String get() = tr("Sync via Dropbox (your account, no server) keeps this device and your other devices up to date automatically.")
    val BACKUP_TIP: String get() = tr("Your progress lives only on this device. Export a file to back up or move to another phone, then import it there to continue. Export now includes your full event log (subtask/tap/completion history), so one file is a complete backup.")
    val CLOCK_AHEAD: String get() = tr("This device’s clock is ahead of your other devices. Edits made here may lose to them until you correct the clock in your device settings.")
    val RECONNECT_REQUIRED: String get() = tr("reconnect required")
    val STARTUP_FAILED: String get() = tr("Start-up failed: some data may not be shown. Restart the app; if this stays, export a backup before anything else.")

    val DISCONNECT_TITLE: String get() = tr("Disconnect Dropbox")
    val DISCONNECT_TEXT: String get() = tr("Stop syncing this device? Local data is kept; other devices keep their own copy.")
    val FORCE_PUSH_TITLE: String get() = tr("Force push — overwrite Dropbox?")
    val FORCE_PUSH_TEXT: String get() = tr("This replaces the data in Dropbox with what's on THIS device. Your other devices take it over at their next sync: tasks that are missing here are deleted there too. A safety copy of what is in Dropbox is kept on this device first.")
    val FORCE_PULL_TITLE: String get() = tr("Force pull — overwrite this device?")
    val FORCE_PULL_TEXT: String get() = tr("This replaces what's on THIS device with whatever is in Dropbox. Anything on this device that hasn't synced yet will be lost. A safety copy of this device's data is kept first (Settings, Backup & transfer).\n\nNote: a Force Push from another device reaches this one at its next normal sync, so you rarely need this. Only what was changed here after that push stays.")
    val EVENTS_PUSH_TITLE: String get() = tr("Force Push Events?")
    val EVENTS_PUSH_TEXT: String get() = tr("This re-uploads this device's event history to Dropbox, overriding a blocked push. Event files only ever get added together, so nothing on your other device can be deleted by this.")
    val CONNECT_PUSH_TITLE: String get() = tr("Connect and overwrite Dropbox?")
    val CONNECT_PUSH_TEXT: String get() = tr("This connects to Dropbox and IMMEDIATELY overwrites the remote backup with THIS device's data, skipping the normal merge. Anything already saved in Dropbox will be permanently lost. This cannot be undone.")
    val RESET_TITLE: String get() = tr("Reset Everything")
    val RESET_TEXT: String get() = tr("Erase ALL progress on this device, The Lantern Road included? This cannot be undone.")

    val SHARED_TITLE: String get() = tr("Did the backup file save?")
    val SHARED_TEXT: String get() = tr("Look where you sent the file. Tap Yes only if it is there. Until then Questa keeps reminding you to back up.")

    /** Opti IMPORT_LARGE_WARN_BYTES and its question. */
    const val IMPORT_LARGE_BYTES = 8L * 1024 * 1024
    val IMPORT_LARGE_TITLE: String get() = tr("Large backup")
    fun importLargeText(bytes: Long): String =
        tr("This backup is large ({size} MB). Import may be slow or fail on this phone. Continue?", "size" to String.format(AppText.decimals, "%.1f", bytes / (1024.0 * 1024)))

    /** Opti _toastForceResult. */
    val FORCE_PUSH_DONE: String get() = tr("Dropbox now matches this device")
    val FORCE_PULL_DONE: String get() = tr("This device now matches Dropbox")

    val FC_TITLE: String get() = tr("First sync with this Dropbox")
    /** English has "tasks" for 1 too; trn is for the languages that need forms. */
    fun fcPull(tasks: Int, level: Int): String =
        tr("Pull from Dropbox (recommended) — replaces this device's data with the Dropbox copy ({tasks}, level {level}).", "tasks" to trn("{n} tasks", "{n} tasks", tasks), "level" to level)

    fun fcPush(remoteTasks: Int, remoteLevel: Int, saved: String, localTasks: Int, localLevel: Int): String =
        tr("Push this device — replaces the Dropbox copy ({remoteTasks}, level {remoteLevel}, saved {saved}) with this device's data ({localTasks}, level {localLevel}). Other devices will receive this device's data.",
            "remoteTasks" to trn("{n} tasks", "{n} tasks", remoteTasks), "remoteLevel" to remoteLevel, "saved" to saved,
            "localTasks" to trn("{n} tasks", "{n} tasks", localTasks), "localLevel" to localLevel)

    val FC_DISABLED: String get() = tr("This device has no data. Pushing would erase the Dropbox copy. Choose Pull.")
    /** Kotlin wording (Opti has no first-connect choice): SyncManager.FIRST_CONNECT_MESSAGE. */
    val FC_PENDING: String get() = tr("Dropbox already has data: choose Pull or Push first")
    val FC_OPEN: String get() = tr("Choose Pull or Push")
    val FC_PUSH_CONFIRM: String get() = tr("Replace the Dropbox copy? A copy of it is kept on this device first.")

    val OLDER_SAFETY_COPIES: String get() = tr("Older safety copies")

    val SAVE_DAMAGED: String get() = tr("Save damaged Dropbox file")
    fun damagedLine(savedAt: String): String =
        tr("The file in Dropbox was damaged and was replaced {time}. Its text is kept here. It cannot be imported.", "time" to savedAt)

    /** The button of one older copy. */
    fun olderSafetyCopy(savedAt: String, ofDropbox: Boolean): String =
        if (ofDropbox) tr("Save Dropbox, replaced {time}", "time" to savedAt) else tr("Save this device, replaced {time}", "time" to savedAt)

    fun safetyCopyLine(savedAt: String, ofDropbox: Boolean): String =
        if (ofDropbox) tr("Safety copy of what was in Dropbox from {time}, kept before it was replaced. Save it to a file and Import that to go back.", "time" to savedAt)
        else tr("Safety copy of this device from {time}, kept before it was replaced. Save it to a file and Import that to go back.", "time" to savedAt)

    /** Opti confirmForcePush's event-count sentence. */
    fun forcePushText(events: Int?): String {
        var t = FORCE_PUSH_TEXT
        if (events != null) {
            t += " " + trn("This device has {n} local event.", "This device has {n} local events.", events)
            if (events < 50) t += " " + tr("If that looks low, it may not be the most up-to-date device.")
        }
        return t
    }

    /** Opti confirmEventsForcePush's blocked-files sentence. */
    fun eventsPushText(blocked: Int): String =
        if (blocked > 0) EVENTS_PUSH_TEXT + " " + trn("{n} month file is blocked right now.", "{n} month files are blocked right now.", blocked)
        else EVENTS_PUSH_TEXT

    /** [connected]: sync changes what Replace means (Opti `_ioSyncNote`). */
    fun importConfirmText(mode: ImportMode, picked: Int, connected: Boolean): String =
        if (mode == ImportMode.MERGE) trn("Merge {n} part from this file into your current data? Nothing will be removed.", "Merge {n} parts from this file into your current data? Nothing will be removed.", picked)
        else trn("Replace {n} part with the copy in this file? Anything you did not tick stays as it is.", "Replace {n} parts with the copy in this file? Anything you did not tick stays as it is.", picked) +
            if (connected) " " + tr("Dropbox is connected: the backup wins on all your devices. Tasks made after the backup are kept.") else ""

    /** Opti `syncRelativeTime(ms)` (sync.js:3656). */
    fun relativeTime(ms: Long, nowMs: Long): String {
        if (ms == 0L) return tr("never")
        val s = maxOf(0L, (nowMs - ms) / 1000)
        if (s < 10) return tr("just now")
        if (s < 60) return tr("{n}s ago", "n" to s)
        val m = s / 60
        if (m < 60) return tr("{n}m ago", "n" to m)
        val h = m / 60
        if (h < 24) return tr("{n}h ago", "n" to h)
        return tr("{n}d ago", "n" to h / 24)
    }

    /** Opti IO_SECTIONS label + hint (app.js:7270-7349). */
    fun sectionLabel(s: Section): String = when (s) {
        Section.CHAR -> tr("Character")
        Section.HABITS -> tr("tab|Habits")
        Section.DAILIES -> tr("tab|Dailies")
        Section.TODOS -> tr("tab|To-dos")
        Section.REWARDS -> tr("tab|Rewards")
        Section.TAGS -> tr("Tags")
        Section.PREFS -> tr("Settings")
        Section.HISTORY -> tr("History")
        Section.DEVICES -> tr("Devices")
        Section.EVENTS -> tr("Event log")
        Section.LANTERN -> tr("The Lantern Road")
    }

    fun sectionHint(s: Section): String = when (s) {
        Section.CHAR -> tr("Level, XP, gold, HP and class.")
        Section.HABITS -> tr("Repeatable good/bad habit buttons.")
        Section.DAILIES -> tr("Tasks that repeat on a schedule, with streaks.")
        Section.TODOS -> tr("One-off tasks and their checklists.")
        Section.REWARDS -> tr("Things you spend gold on.")
        Section.TAGS -> tr("Labels you sort tasks by.")
        Section.PREFS -> tr("Layout, sync options and app preferences.")
        Section.HISTORY -> tr("Daily/character history and monthly backup records.")
        Section.DEVICES -> tr("Known devices and deletion tombstones.")
        Section.EVENTS -> tr("Every tap, completion and subtask change.")
        Section.LANTERN -> tr("The story game.")
    }
}

/** WP-8.14-R1: what the Diagnostics screen shows (already scrubbed of secrets). */
data class DiagnosticsView(
    val rows: List<Pair<String, String>>,
    /** 8.7's diag ring, newest first. */
    val ring: List<String>,
    val fileName: String,
    /** The scrubbed JSON bundle, for Copy and Share (same text as the saved file). */
    val exportText: String = "",
)
