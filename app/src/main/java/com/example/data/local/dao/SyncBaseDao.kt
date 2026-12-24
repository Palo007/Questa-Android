package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.local.entities.SyncBaseEntity

/**
 * WP-8.2 (Wave 1, schema v7) -- Room access for the single-row `sync_base` table (D8/D16). Backs
 * [com.example.data.sync.BaseStore]. Uses raw `INSERT OR REPLACE` (not `@Insert`) so
 * `writeAtomic`'s single-row upsert is one statement, matching D8's "the base is never missing
 * mid-write" intent as closely as SQLite's single-writer transaction model allows.
 */
@Dao
interface SyncBaseDao {
    /**
     * The base row. Android hands rows over in a window of about 2 MB; a longer one cannot be read at
     * all, and then every round and every force action fails. So the text comes in pieces.
     */
    @Transaction
    suspend fun read(): SyncBaseEntity? = readInPieces(PIECE)

    @Transaction
    suspend fun readInPieces(size: Int): SyncBaseEntity? {
        val head = head() ?: return null
        val json = StringBuilder(head.json) // head.json is empty
        var from = 1
        while (true) {
            val part = piece(from, size)
            if (part.isNullOrEmpty()) return head.copy(json = json.toString())
            json.append(part)
            from += size
        }
    }

    @Query("SELECT id, appKey, accountId, rev, '' AS json FROM sync_base WHERE id = 0")
    suspend fun head(): SyncBaseEntity?

    /** [size] characters from [from] on (the first is 1), as SQLite counts them. */
    @Query("SELECT substr(json, :from, :size) FROM sync_base WHERE id = 0")
    suspend fun piece(from: Int, size: Int): String?

    @Transaction
    suspend fun writeAtomic(appKey: String, accountId: String?, rev: String, frozenJson: String) {
        upsert(SyncBaseEntity(id = 0, appKey = appKey, accountId = accountId, rev = rev, json = frozenJson))
    }

    @Query(
        "INSERT OR REPLACE INTO sync_base (id, appKey, accountId, rev, json) " +
            "VALUES (0, :appKey, :accountId, :rev, :json)"
    )
    suspend fun upsertRaw(appKey: String, accountId: String?, rev: String, json: String)

    suspend fun upsert(entity: SyncBaseEntity) {
        upsertRaw(entity.appKey, entity.accountId, entity.rev, entity.json)
    }

    @Query("DELETE FROM sync_base")
    suspend fun wipe()

    companion object {
        /** Characters: at most 1.6 MB, a character has up to 4 bytes. */
        const val PIECE = 400_000
    }
}
