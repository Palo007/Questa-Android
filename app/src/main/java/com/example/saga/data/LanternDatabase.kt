package com.example.saga.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** The Lantern Road's own database. Separate from the app's: never synced, never in its backups. */
@Database(
    entities = [
        SagaStateEntity::class,
        EmberCreditEntity::class,
        SagaChoiceEntity::class,
        SagaMemoryEntity::class,
        SagaItemEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class LanternDatabase : RoomDatabase() {
    abstract fun dao(): LanternDao

    companion object {
        @Volatile private var instance: LanternDatabase? = null

        fun getDatabase(context: Context): LanternDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                LanternDatabase::class.java,
                "lantern_road.db",
            ).build().also { instance = it }
        }
    }
}
