package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.local.entities.SnapshotExtrasEntity

@Dao
interface SnapshotExtrasDao {
    /** In pieces, like [SyncBaseDao.read]: after a full restore this row holds the whole backup. */
    @Transaction
    suspend fun getSync(): SnapshotExtrasEntity? {
        val head = head() ?: return null
        val first = piece(1, SyncBaseDao.PIECE) ?: return head
        val json = StringBuilder(first)
        var from = 1
        while (true) {
            from += SyncBaseDao.PIECE
            val part = piece(from, SyncBaseDao.PIECE)
            if (part.isNullOrEmpty()) return head.copy(extraJson = json.toString())
            json.append(part)
        }
    }

    @Query("SELECT id, NULL AS extraJson FROM snapshot_extras WHERE id = 1")
    suspend fun head(): SnapshotExtrasEntity?

    @Query("SELECT substr(extraJson, :from, :size) FROM snapshot_extras WHERE id = 1")
    suspend fun piece(from: Int, size: Int): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SnapshotExtrasEntity)
}
