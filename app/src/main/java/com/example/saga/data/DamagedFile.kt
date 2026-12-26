package com.example.saga.data

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File

/**
 * What happens when Android finds the database file damaged. Its default deletes the file, and the game would
 * start again from nothing. Here the file is moved aside, and the new database holds [DAMAGED_HEAD]: a game that
 * can't be read. The screens, the sync and an import then treat it like every other damaged game.
 */
internal class DamagedFileFactory(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    private val framework = FrameworkSQLiteOpenHelperFactory()

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper = framework.create(
        SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(KeepDamaged(configuration.callback))
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
            .build(),
    )

    private inner class KeepDamaged(private val room: SupportSQLiteOpenHelper.Callback) :
        SupportSQLiteOpenHelper.Callback(room.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

        /** Only for a new file: after [onCorruption], also when the app was stopped in between. */
        override fun onCreate(db: SupportSQLiteDatabase) {
            room.onCreate(db)
            if (damagedFile(context).exists()) db.execSQL("INSERT INTO game_head (id, text) VALUES (1, ?)", arrayOf(DAMAGED_HEAD))
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            room.onUpgrade(db, oldVersion, newVersion)

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            room.onDowngrade(db, oldVersion, newVersion)

        override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

        override fun onCorruption(db: SupportSQLiteDatabase) {
            val file = db.path?.let(::File) ?: return
            Log.e("LanternRoad", "the game's database is damaged")
            try {
                if (db.isOpen) db.close()
            } catch (e: Exception) {
                Log.w("LanternRoad", "closing the damaged database failed", e)
            }
            // Side files first: on their own they would be played into the new database.
            for (end in listOf("-journal", "-shm", "-wal", "")) {
                val from = File(file.path + end)
                val to = File(damagedFile(context).path + end)
                to.delete()
                if (from.exists() && !from.renameTo(to)) Log.e("LanternRoad", "moving ${from.name} aside failed")
            }
        }
    }

    companion object {
        /** No game can be read from this text; it is what "Save damaged game" writes. */
        const val DAMAGED_HEAD = "The database of the game was damaged. Its file was moved aside on this phone."

        /** Not in Google's backup: a new phone must not take its fresh game for a damaged one. */
        fun damagedFile(context: Context) = File(context.noBackupFilesDir, "lantern_road.db.damaged")

        /** For the reset: nothing of the game stays. */
        fun drop(context: Context) {
            for (end in listOf("-journal", "-shm", "-wal", "")) File(damagedFile(context).path + end).delete()
        }
    }
}
