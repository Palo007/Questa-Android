package com.example.ui.settings

import com.example.text.tr
import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Build
import android.os.PowerManager
import androidx.datastore.preferences.core.edit
import com.example.BuildConfig
import com.example.QuestaApplication
import com.example.data.boot.BootGate
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.DeviceEntity
import com.example.data.local.entities.EventLogEntity
import com.example.data.attachments.AttachmentRepositoryImpl
import com.example.data.sync.SafetyCopies
import com.example.data.sync.preview
import com.example.data.sync.CanonicalJson
import com.example.data.sync.ExportSections
import com.example.data.sync.FirstConnectChoice
import com.example.data.sync.FirstConnectPreview
import com.example.data.sync.ImportMode
import com.example.data.sync.ImportResult
import com.example.data.sync.LiveBackupSource
import com.example.data.sync.Section
import com.example.data.sync.SyncClocks
import com.example.data.sync.SyncKeys
import com.example.data.sync.SyncResult
import com.example.data.sync.SyncSubset
import com.example.data.sync.auth.AuthState
import com.example.data.sync.backup.AutoBackupEnabled
import com.example.data.sync.backup.BackupPrefs
import com.example.data.sync.backup.BkTier
import com.example.data.sync.backup.UiPrefsOverlay
import com.example.data.sync.SectionImporter
import com.example.data.sync.GameRead
import com.example.data.sync.LanternBackup
import com.example.data.sync.StoredLanternBackup
import com.example.data.sync.gameTrouble
import com.example.data.sync.events.DataStoreEvtCfgStore
import com.example.data.sync.syncDataStore
import com.example.reminders.AndroidReminderNotifier
import com.example.reminders.ReminderPayload
import com.example.reminders.ReminderRuntime
import com.example.reminders.logReminderFailure
import com.example.startup.StartupMigrations
import com.example.ui.CardPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** WP-8.14: [SettingsBackend] over the engines on [QuestaApplication] (8.9 / 8.I W4 hand-off). */
class AppSettingsBackend(private val app: QuestaApplication) : SettingsBackend {

    private val prefs = app.applicationContext.syncDataStore
    private val store = app.syncDataStore
    private val repo = app.repository
    private val backupPrefs = BackupPrefs(prefs)
    private val uiPrefs = UiPrefsOverlay(prefs)
    private val lantern: LanternBackup = StoredLanternBackup.forApp(app)
    // WP-8.15: the backup prefs overlay carries the local UI prefs (export and import).
    private val live = LiveBackupSource(repo, store, backupPrefs, uiPrefs, lantern)
    private val importer = SectionImporter(repo, store, backupPrefs, uiPrefs, lantern)
    private val avatar = AvatarStore.forApp(app)

    override val character: Flow<CharacterEntity?> = repo.character
    override val connected: Flow<Boolean> = store.isDropboxEnabled
    override val authState: Flow<AuthState> = store.authState
    override val lastSyncAt: Flow<Long> = store.lastSyncAt
    override val lastSyncError: Flow<String?> = store.lastSyncError
    override val lastBackupError: Flow<String?> = store.lastBackupError
    override val devices: Flow<List<DeviceEntity>> = repo.allDevices
    override val haptics: Flow<Boolean> = store.hapticsEnabled
    override val saveBtnTop: Flow<Boolean> = store.isSaveButtonTop
    override val notificationsEnabled: Flow<Boolean> = prefs.data.map { it[SyncKeys.NOTIFICATIONS_ENABLED] ?: false }
    override val lastExportTs: Flow<Long> = store.lastExportTs
    override val safetyCopies: Flow<List<SafetyCopies.Copy>> get() = app.safetyCopies.kept
    override val damagedCopy: Flow<SafetyCopies.Copy?> get() = app.safetyCopies.damaged
    override suspend fun safetyCopyText(copy: SafetyCopies.Copy): String = withContext(Dispatchers.IO) { copy.file.readText() }
    override val startupStatus: Flow<String?> = StartupMigrations.status
    override val localEditAt: Flow<Long?> = store.localEditAt

    override fun nowMs(): Long = SyncClocks.transport()
    // CR-KT-018: lastSyncAt and localEditAt are both stamped with wrapperSavedAt.
    override fun syncClockMs(): Long = SyncClocks.wrapperSavedAt()
    override fun appVersion(): String = "v" + BuildConfig.VERSION_NAME
    // WP-8.12-T1: against the HLC's own (offset) physical clock, so a debug clock offset is not shown as skew.
    override fun hlcSkewMs(): Long = repo.hlcClock.lastIssued.value - SyncClocks.mergeNow()

    override fun notificationPermission(): String {
        val ctx: Context = app
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return "default"
        return if (com.example.reminders.AndroidNotificationGate(ctx, com.example.reminders.NotificationChannels.REMINDERS).allowed()) "granted" else "denied"
    }

    override fun exactAlarmsAllowed(): Boolean? {
        if (Build.VERSION.SDK_INT < 31) return null
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        return am.canScheduleExactAlarms()
    }

    /** "No restrictions" on Xiaomi phones puts the app on this list too (seen on the phone, 2026-12-25). */
    override fun batterySaverOn(): Boolean {
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return !pm.isIgnoringBatteryOptimizations(app.packageName)
    }

    override suspend fun deviceId(): String = store.getOrCreateDeviceId()
    override suspend fun paused(): Boolean = repo.pauseState().paused
    override suspend fun autoBackup(): AutoBackupEnabled = backupPrefs.autoBackupEnabled()
    override suspend fun eventCount(): Int? = repo.eventCount()
    override suspend fun firstConnectPending(): Boolean {
        if (!store.isDropboxEnabled.first()) return false
        val bases = repo.baseStore ?: return false
        // The round's own rule (SyncManager: remote present && no base valid for APP_KEY + account).
        return !bases.hasValidFor(com.example.data.sync.auth.DropboxConfig.appKey(), store.getAccountId())
    }

    // ---- WP-8.22-B: Bubblewrap quick-log rows; reads only, no sync is started ----
    // Review 44 item 2: one COUNT(*) (no rows loaded) and the prefs reads, all on IO.
    override suspend fun waitingToUpload(): Int = withContext(Dispatchers.IO) {
        val since = com.example.data.sync.DataStoreEventWatermark(store).get()
        val events = com.example.data.local.AppDatabase.getDatabase(app).eventLogDao()
            .countUploadableSince(since, store.getOrCreateDeviceId())
        val taps = com.example.data.LocalTapQueue(store, repo).pending().size
        com.example.launcher.QuickLogStatus.uploadBacklog(events, taps)
    }
    override suspend fun remindersScheduled(): Int =
        withContext(Dispatchers.IO) { com.example.reminders.PrefsArmedKeyStore(app).read().size }
    override suspend fun remindersLastChecked(): Long =
        withContext(Dispatchers.IO) { com.example.reminders.PrefsArmedKeyStore(app).lastCheckedAt() }

    override suspend fun blockedEventFiles(): Int = DataStoreEvtCfgStore(prefs).read().pushBlocked.size

    override suspend fun editCharacter(change: (CharacterEntity) -> CharacterEntity) = repo.editCharacter(change)

    override suspend fun authorizationUri(forForcePush: Boolean): String {
        // WP-8.I W4: Connect & Force Push marks the intent BEFORE the auth URL; a plain Connect clears it.
        if (forForcePush) app.forceOps.markConnectForForcePush() else app.forceOps.clearPendingForcePush()
        return app.syncManager.getAuthorizationUri()
    }

    override suspend fun sync(): SyncResult? = app.syncManager.sync()
    override suspend fun setDeviceName(name: String) { repo.setDeviceName(name) }
    override suspend fun disconnect() { app.syncManager.disconnect() }
    override fun appKey(): String = com.example.data.sync.auth.DropboxConfig.appKey()
    override suspend fun saveAppKey(key: String): SaveAppKeyResult =
        AppKeySaver(store, app.syncManager.tokenStore, app.appKeyMigration).save(key)
    override suspend fun forcePush(): SyncResult = app.forceOps.forcePush()
    override suspend fun forcePull(): SyncResult = app.forceOps.forcePull()
    override suspend fun forcePushEvents(): SyncResult = app.forceOps.forcePushEvents()
    override suspend fun setTier(tier: BkTier, on: Boolean) = backupPrefs.setTier(tier, on)
    override suspend fun setHaptics(on: Boolean) = store.setHapticsEnabled(on)
    override suspend fun setSaveBtnTop(on: Boolean) = store.setSaveButtonTop(on)

    override suspend fun setNotificationsEnabled(on: Boolean) {
        prefs.edit { it[SyncKeys.NOTIFICATIONS_ENABLED] = on }
    }

    override suspend fun setPaused(on: Boolean) {
        // The slots up to now belong to the pause: noted now, so none of them comes right after it.
        // Same rule: app.js setPause.
        if (!on && repo.pauseState().paused) try {
            ReminderRuntime.provider(app).run { checker.checkReminders(clock.nowMs()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logReminderFailure("reminder check before the end of the pause failed", e)
        }
        repo.setPause(on)
    }
    override suspend fun firstConnectPreview(): FirstConnectPreview = app.firstConnect.firstConnectPreview()
    override suspend fun resolveFirstConnect(c: FirstConnectChoice): SyncResult = app.firstConnect.resolveFirstConnect(c)
    override suspend fun resetEverything() {
        app.resetEngine.resetEverything()
        avatar.remove() // Opti S.char.faceImg: part of the character
        // Last, as in the web app: until here a failure left them for a restore.
        val pictures = AttachmentRepositoryImpl.impl(app).clearLocal()
        val copies = withContext(Dispatchers.IO) { app.gameCopies.clear() and app.safetyCopies.clear() }
        if (!pictures || !copies) error("some old pictures or safety copies could not be deleted")
    }

    override fun postTestNotification() {
        AndroidReminderNotifier(app).post(ReminderPayload(tr("Questa Test"), tr("Notifications are working! ⚔️"), "questa-test"))
    }

    override suspend fun previewImport(text: String): ImportPreview = withContext(Dispatchers.Default) {
        val read = importer.read(parseBackupJson(text))
        val data = read.data
        val detected = ExportSections.detect(data)
        val partial = (data["_backup"] as? JsonObject)?.get("partial")?.let { SyncSubset.jsTruthy(it) } == true
        val counts = detected.associateWith { ExportSections.count(it, data) }
        val unknown = ExportSections.unknown(data)
        val game = read.game.game
        if (game == null) return@withContext ImportPreview(detected, counts, partial, unknown, gameProblem = read.game.problem)
        val (line, untick) = lantern.preview(game)
        ImportPreview(
            detected + Section.LANTERN, counts + (Section.LANTERN to 1), partial || detected.isEmpty(), unknown,
            gameLine = line, ownGameFurther = untick,
        )
    }

    override suspend fun importBackup(text: String, sections: Set<Section>, mode: ImportMode): ImportResult =
        withContext(Dispatchers.Default) {
            AttachmentRepositoryImpl.impl(app).queueingRestored { importer.importBackupText(text, sections, mode) }
        }

    override suspend fun startDay() {
        // Same body and lock as BootGate B3 (RYA opener when bound, else the real startDay).
        BootGate.dayMutex.withLock { repo.startDayBinding()() }
    }

    override suspend fun exportCounts(): Map<Section, Int?> = withContext(Dispatchers.Default) {
        val s = live.fullLocalState().toSnapshot()
        val events = try { repo.eventCount() } catch (e: Exception) { null }
        Section.entries.associateWith {
            when (it) {
                Section.EVENTS -> events
                // An unreadable game keeps its row: the export says what is wrong.
                Section.LANTERN -> if (lantern.read() == GameRead.None) 0 else 1
                else -> ExportSections.count(it, s)
            }
        }
    }

    override suspend fun exportText(sections: Set<Section>): String = withContext(Dispatchers.Default) {
        CanonicalJson.stringifyPretty(live.exporter().export(sections))
    }

    override suspend fun exportTrouble(sections: Set<Section>): String? {
        if (Section.LANTERN !in sections) return null
        return (lantern.read() as? GameRead.Unreadable)?.let { gameTrouble(it) + " " + tr("The file was made without it.") }
    }

    override suspend fun saveLastExportTs(ts: Long) = store.saveLastExportTs(ts)

    override suspend fun logExport(notes: String) = repo.insertLog(EventLogEntity(
        timestamp = repo.physicalNow(),
        kind = "export",
        taskTitle = "Export Data",
        payloadJson = CanonicalJson.canonicalJsonString(buildJsonObject { put("notes", JsonPrimitive(notes)) }),
    ))

    // ---- WP-8.15 ----
    override val cardPrefs: Flow<CardPrefs> = CardPrefs.flow(prefs.data)
    override val feedFilters: Flow<FeedFilters> = FeedFilters.flow(prefs.data)
    override val hasAvatarImage: Flow<Boolean> = avatar.image.map { it != null }
    override suspend fun setWidth(px: Int) = uiPrefs.setWidth(px)
    override suspend fun setNotesLines(n: Int) = uiPrefs.setNotesLines(n)
    override suspend fun setCardThick(px: Int) = uiPrefs.setCardThick(px)
    override suspend fun setShowStreaks(on: Boolean) = uiPrefs.setShowStreaks(on)
    override suspend fun setHideSyncDiag(on: Boolean) = uiPrefs.setHideSyncDiag(on)
    override suspend fun setHideConflictDecisions(on: Boolean) = uiPrefs.setHideConflictDecisions(on)

    override suspend fun setAvatarImage(uri: Uri): Result<Unit> {
        val cr = app.contentResolver
        val mime = try { cr.getType(uri) } catch (e: Exception) { null }
        val size = try {
            cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (e: Exception) { null }
        return avatar.set(mime, size) { cr.openInputStream(uri) }
    }

    override suspend fun removeAvatarImage() = avatar.remove()

    // ---- WP-8.14-R1 ----
    override suspend fun diagnostics(): DiagnosticsCapture {
        val tiers = SettingsUiState(autoBackup = try { backupPrefs.autoBackupEnabled() } catch (e: Exception) { AutoBackupEnabled() }).autoBackupSummary
        return DiagnosticsReader(app).read(nowMs(), tiers)
    }
}
