package com.example.data.sync

import androidx.datastore.preferences.core.edit
import com.example.data.sync.auth.AuthState
import kotlinx.coroutines.flow.first

// Direct writes and reads of single settings that only tests need: the app itself writes these
// keys in other ways (markLinked, the token store, sync_base), or only old versions wrote them.

/** The login as versions before the encrypted token store kept it. */
internal suspend fun SyncDataStore.saveTokens(accessToken: String, refreshToken: String, expiresIn: Long) {
    val expiresAt = SyncClocks.transport() + expiresIn * 1000L
    dataStore.edit { prefs ->
        prefs[SyncDataStore.DROPBOX_ACCESS_TOKEN] = accessToken
        prefs[SyncDataStore.DROPBOX_REFRESH_TOKEN] = refreshToken
        prefs[SyncDataStore.DROPBOX_EXPIRES_AT] = expiresAt
        prefs[SyncDataStore.DROPBOX_ENABLED] = true
    }
}

internal suspend fun SyncDataStore.setDropboxEnabled(enabled: Boolean) {
    dataStore.edit { it[SyncDataStore.DROPBOX_ENABLED] = enabled }
}

internal suspend fun SyncDataStore.clearDropbox() {
    dataStore.edit { prefs ->
        prefs.remove(SyncDataStore.DROPBOX_ACCESS_TOKEN)
        prefs.remove(SyncDataStore.DROPBOX_REFRESH_TOKEN)
        prefs.remove(SyncDataStore.DROPBOX_EXPIRES_AT)
        prefs.remove(SyncDataStore.DROPBOX_ENABLED)
        prefs.remove(SyncDataStore.DROPBOX_LAST_REV)
        prefs.remove(SyncDataStore.DROPBOX_BASE_SNAPSHOT)
    }
}

/** The base as versions before the sync_base table kept it. */
internal suspend fun SyncDataStore.saveSyncMetadata(rev: String, baseSnapshot: String) {
    dataStore.edit { prefs ->
        prefs[SyncDataStore.DROPBOX_LAST_REV] = rev
        prefs[SyncDataStore.DROPBOX_BASE_SNAPSHOT] = baseSnapshot
    }
}

/** The unparsed value, so a test sees that an unreadable list was left in place. */
internal suspend fun SyncDataStore.rawLocalDeletions(): String? = dataStore.data.first()[SyncDataStore.LOCAL_DELETIONS]

internal suspend fun SyncDataStore.saveEvtLastUploadTs(ts: Long) {
    dataStore.edit { it[SyncDataStore.EVT_LAST_UPLOAD_TS] = ts }
}

internal suspend fun SyncDataStore.saveExportIntervalDays(days: Int) {
    dataStore.edit { it[SyncDataStore.EXPORT_INTERVAL_DAYS] = days }
}

internal suspend fun SyncDataStore.saveAccountId(id: String?) {
    dataStore.edit { prefs ->
        if (id.isNullOrEmpty()) prefs.remove(SyncKeys.ACCOUNT_ID) else prefs[SyncKeys.ACCOUNT_ID] = id
    }
}

internal suspend fun SyncDataStore.saveAuthState(state: AuthState) {
    dataStore.edit { it[SyncKeys.AUTH_STATE] = state.name }
}

internal suspend fun SyncDataStore.repsReplayBoundary(): Long? = dataStore.data.first()[SyncDataStore.REPS_REPLAY_BOUNDARY]

internal suspend fun SyncDataStore.isRepsReplayDone(): Boolean = dataStore.data.first()[SyncDataStore.REPS_REPLAY_DONE] == true
