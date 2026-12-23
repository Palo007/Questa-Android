package com.example.saga.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** The Lantern Road's own database. Separate from the app's: never synced, never in its backups. */
@Database(
    entities = [
        SagaStateEntity::class,
        EmberCreditEntity::class,
        SagaChoiceEntity::class,
        SagaMemoryEntity::class,
        SagaItemEntity::class,
        StrikeEntity::class,
        ShadeEntity::class,
        FindEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class LanternDatabase : RoomDatabase() {
    abstract fun dao(): LanternDao

    companion object {
        /** Adds Shades, strikes and finds; a game already begun keeps everything it had. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `strikeDay` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `allyUsedStage` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `saga_state` ADD COLUMN `taskLinksJson` TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE `saga_choice` ADD COLUMN `allyTitle` TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `strike` (`eventKey` TEXT NOT NULL, `localDay` INTEGER NOT NULL, " +
                        "`taskId` TEXT NOT NULL, `title` TEXT NOT NULL, `strikes` INTEGER NOT NULL, `at` INTEGER NOT NULL, " +
                        "`todo` INTEGER NOT NULL, `notes` TEXT NOT NULL, `stage` INTEGER NOT NULL, PRIMARY KEY(`eventKey`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `shade` (`stage` INTEGER NOT NULL, `health` INTEGER NOT NULL, " +
                        "`carried` INTEGER NOT NULL, `vowTaskId` TEXT, `vowTitle` TEXT, `fellBy` TEXT, PRIMARY KEY(`stage`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `road_find` (`localDay` INTEGER NOT NULL, `findId` TEXT NOT NULL, " +
                        "PRIMARY KEY(`localDay`))",
                )
            }
        }

        @Volatile private var instance: LanternDatabase? = null

        fun getDatabase(context: Context): LanternDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                LanternDatabase::class.java,
                "lantern_road.db",
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
