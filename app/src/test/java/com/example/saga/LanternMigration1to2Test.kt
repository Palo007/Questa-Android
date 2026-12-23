package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.saga.data.LanternDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A game begun before the Shades keeps everything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternMigration1to2Test {
    private val name = "lantern-1-2-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), LanternDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val path: String get() = context.getDatabasePath(name).absolutePath

    @After fun tearDown() { context.deleteDatabase(name) }

    @Test fun `a game of version 1 keeps its state, embers and choices`() = runBlocking {
        helper.createDatabase(path, 1).apply {
            execSQL(
                "INSERT INTO saga_state (id, startDay, embersSpent, classId, prologueWalked, walked, openSeed, comebackPending, " +
                    "deathNoted, welcomePending, pausedFrom, pausedTo, skillUsedStage, wordsJson, tagLinksJson) " +
                    "VALUES (1, 20261223, 2, 'Bard', 3, 2, 0, 0, 0, 0, 0, 0, 1, '{\"nemesis\":\"Soon\"}', '{}')",
            )
            execSQL("INSERT INTO ember_credit (localDay, taskId, eventKey, embers) VALUES (20261223, 't', 'e', 1)")
            execSQL(
                "INSERT INTO saga_choice (seq, sceneId, choiceId, die1, die2, bonus, target, skillUsed, at) " +
                    "VALUES (4, 's1_lamp', 'a', 0, 0, 0, 0, 0, 9)",
            )
            close()
        }
        helper.runMigrationsAndValidate(path, 2, true, LanternDatabase.MIGRATION_1_2).close()

        val db = Room.databaseBuilder(context, LanternDatabase::class.java, name).addMigrations(LanternDatabase.MIGRATION_1_2).build()
        try {
            val state = db.dao().state()!!
            assertEquals("Bard", state.classId)
            assertEquals(2, state.walked)
            assertEquals("{\"nemesis\":\"Soon\"}", state.wordsJson)
            assertEquals(0, state.strikeDay)
            assertEquals("{}", state.taskLinksJson)
            assertEquals(1, db.dao().credits().single().embers)
            assertNull(db.dao().choices().single().allyTitle)
            assertEquals(0, db.dao().strikes().size + db.dao().shades().size + db.dao().finds().size)
        } finally {
            db.close()
        }
    }
}
