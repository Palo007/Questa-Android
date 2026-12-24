package com.example.data.sync

import kotlinx.serialization.json.JsonObject

/**
 * WP-8.6 -- the round primitives that 8.9's force push / force pull / first-connect reuse
 * (Opti `_syncForcePushAttempt` / `_syncForcePullAttempt`, sync.js:2560-2700). Each call goes
 * through the D7 interlock inside DropboxService. None of them takes [SyncLock]: the caller
 * runs them inside `SyncLock.singleFlight` (Opti `_withSyncLock`, sync.js:2342).
 */
interface SyncEngineInternals {
    /** Download `/state.json` with the round's token (NotFound = no file yet). */
    suspend fun download(): DownloadResult

    /** Upload [body] (a frozen `state` JSON string, wrapped here) in update mode at [rev], or add mode when null. */
    suspend fun uploadFrozen(body: String, rev: String?): UploadOutcome

    /**
     * Apply [remote] (a `state` object) to Room as Opti `syncApply(raw remote)` does. With [rev] it
     * becomes the base in the SAME transaction: with the rows stored and the old base left, the next
     * round would count everything Dropbox had gained once more. [BaseWriteFailed] = nothing was written.
     */
    suspend fun applyRemoteAsLocal(remote: JsonObject, rev: String? = null)

    /** F73: [local] as it is uploaded by a force push, stamped to hold against [was], the state it replaces. */
    suspend fun forcedState(local: JsonObject, was: JsonObject?): JsonObject

    /** After that upload: this device gets the stamps of [forced], except for what changed since [sent]. */
    suspend fun keepForced(sent: JsonObject, forced: JsonObject)

    /** Write the base for (APP_KEY, linked account) atomically. [body] is the frozen state string. */
    suspend fun writeBase(rev: String, body: String)
}

/** The base could not be stored; the transaction it belongs to was undone. */
class BaseWriteFailed(cause: Exception) : Exception(cause)
