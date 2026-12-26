package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.saga.EmberEvent
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Migration2To3
import com.example.saga.data.StrikeNote
import com.example.saga.data.Stored
import com.example.saga.shared.CountContext
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternRow
import com.example.saga.shared.count
import com.example.saga.shared.damage
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.startOfDay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

/** A game of version 2 becomes the shared game of version 3, and with the next migration that of version 4. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternMigration2to3Test {
    private val name = "lantern-2-3-test"
    private val zone = "Europe/Bratislava"
    private val now = startOfDay(20261224, ZoneId.of(zone)) + 3_600_000
    private var migration = Migration2To3({ now }, { zone }, { "new-id" }, { "" })

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), LanternDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val path: String get() = context.getDatabasePath(name).absolutePath

    @After fun tearDown() { context.deleteDatabase(name) }

    /** The strike rows of version 3: day, task, stage, strikes, taps. */
    private var strikesOf3 = emptyList<List<Any>>()

    private fun migrated(fill: SupportSQLiteDatabase.() -> Unit): Stored = runBlocking {
        helper.createDatabase(path, 2).apply {
            fill()
            close()
        }
        helper.runMigrationsAndValidate(path, 3, true, migration).use { db ->
            strikesOf3 = db.query("SELECT day, task, stage, strikes, taps FROM game_strike ORDER BY day, task, stage").use { c ->
                buildList { while (c.moveToNext()) add(listOf(c.getInt(0), c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4))) }
            }
        }
        val db = Room.databaseBuilder(context, LanternDatabase::class.java, name)
            .addMigrations(migration, LanternDatabase.MIGRATION_3_4).build()
        try {
            LanternStore(db).read()
        } finally {
            db.close()
        }
    }

    private fun SupportSQLiteDatabase.strike(key: String, day: Int, strikes: Int, at: Long, notes: String, title: String, task: String = "t") = execSQL(
        "INSERT INTO strike (eventKey, localDay, taskId, title, strikes, at, todo, notes, stage) " +
            "VALUES ('$key', $day, '$task', '$title', $strikes, $at, 0, '$notes', 1)",
    )

    @Test fun `a game keeps its state, days, strikes and finds`() {
        val stored = migrated {
            execSQL(
                "INSERT INTO saga_state (id, startDay, embersSpent, classId, prologueWalked, walked, openSeed, comebackPending, " +
                    "deathNoted, welcomePending, pausedFrom, pausedTo, skillUsedStage, wordsJson, tagLinksJson, strikeDay, " +
                    "allyUsedStage, taskLinksJson) VALUES (1, 20261220, 2, 'Bard', 3, 2, 0, 1, 1, 0, 20261201, 20261205, 1, " +
                    "'{\"nemesis\":\"Soon\"}', '{}', 20261221, 0, '{\"t\":\"wit\"}')",
            )
            execSQL("INSERT INTO ember_credit (localDay, taskId, eventKey, embers) VALUES (20261223, 't', 'e', 2)")
            execSQL(
                "INSERT INTO saga_choice (seq, sceneId, choiceId, die1, die2, bonus, target, skillUsed, at) " +
                    "VALUES (4, 's1_lamp', 'a', 0, 0, 0, 0, 0, 9)",
            )
            execSQL("INSERT INTO saga_item (seq, itemId) VALUES (1, 'rope')")
            strike("a", 20261224, 1, at(24, 0, 10), "streak", "Old title")
            strike("b", 20261224, 2, at(24, 0, 20), "vow,streak", "Read")
            strike("c", 20261223, 1, at(23, 12, 0), "neglected", "Read")
            strike("d", 20261220, 2, at(20, 12, 0), "", "Read")
            execSQL("INSERT INTO shade (stage, health, carried) VALUES (1, 9, 0)")
            execSQL("INSERT INTO road_find (localDay, findId) VALUES (20261223, 'feather')")
        }
        val game = stored.game!!
        assertEquals("new-id", game.gameId)
        val pack = game.packs.single()
        val story = pack.story!!
        assertEquals("Bard", game.heroClass.id)
        assertEquals(2L, story.walked)
        assertEquals(9L, story.at)
        assertEquals(listOf("rope"), story.items)
        assertEquals(listOf("nemesis" to "Soon"), story.words)
        assertEquals(9L, story.shades.single().health)
        assertEquals(now to 0L, game.comeback)
        assertEquals(at(24, 0, 20) + 1, game.strikeFrom)
        assertEquals(listOf(LanternDay(20261223, true, listOf("t" to ""))), game.days)
        val rows = listOf(listOf(20261220, "t", 1L, 2L, 1L), listOf(20261223, "t", 1L, 1L, 0L), listOf(20261224, "t", 1L, 3L, 0L))
        assertEquals(rows, strikesOf3)
        val hits = listOf(LanternRow(20261220, "t", listOf(LanternHit(2, "1", 0))), LanternRow(20261223, "t", emptyList()), LanternRow(20261224, "t", emptyList()))
        assertEquals(hits, game.strikes)
        // Strikes without a tap to cover stay as damage of the Shade.
        assertEquals(4L, story.shades.single().carried)
        assertEquals(6L, damage(game, LANTERN_ROAD, 1))
        assertEquals(listOf(20261223 to "feather"), pack.finds)
        assertEquals("wit", game.taskLinks.single().virtue)
        assertEquals(true, stored.local.deathNoted)
        assertEquals(20261201 to 20261205, stored.local.pausedFrom to stored.local.pausedTo)
        assertEquals(listOf(StrikeNote(20261224, "t", "Read", listOf("streak", "vow"))), stored.notes)
    }

    @Test fun `without old strikes, strikes start with the strike day`() {
        val stored = migrated { state() }
        assertEquals(startOfDay(20261221, ZoneId.of(zone)), stored.game!!.strikeFrom)
    }

    @Test fun `strikes never start later than now`() {
        val stored = migrated {
            state()
            strike("a", 20261224, 1, now + 100_000, "", "h", "h")
        }
        assertEquals(now, stored.game!!.strikeFrom)
    }

    @Test fun `events counted before the update never strike again, here`() = countsAfterUpdate(zone)

    @Test fun `events counted before the update never strike again, far east`() = countsAfterUpdate("Pacific/Auckland")

    @Test fun `events counted before the update never strike again, far west`() = countsAfterUpdate("America/Los_Angeles")

    /** The phone struck in Bratislava and is in [phoneZone] when it updates. */
    private fun countsAfterUpdate(phoneZone: String) {
        val night = at(23, 23, 30)
        val widget = at(24, 0, 10)
        val first = at(24, 9, 0)
        val second = at(24, 9, 1)
        val done = at(24, 9, 2)
        migration = Migration2To3({ at(24, 9, 30) }, { phoneZone }, { "new-id" }, { "" })
        val game = migrated {
            state()
            strike("n", 20261223, 2, night, "", "n", "n")
            // The widget's late tap, which old rows booked a day early.
            strike("w", 20261223, 1, widget, "", "w", "w")
            strike("h1", 20261224, 1, first, "", "h", "h")
            strike("h2", 20261224, 1, second, "", "h", "h")
            strike("t", 20261224, 2, done, "", "t", "t")
            strike("all", 20261224, 3, done, "", "All", "")
        }.game!!

        fun tap(at: Long, task: String, late: Boolean = false) =
            EmberEvent("k$at$task", at, "habitTap", task, direction = 1, taskType = "habit", title = task, late = late)
        fun complete(at: Long, task: String) =
            EmberEvent("k$at$task", at, "complete", task, taskType = "daily", title = task)

        val before = listOf(complete(night, "n"), tap(widget, "w", late = true), tap(first, "h"), tap(second, "h"), complete(done, "t"))
        val same = count(game, context(before, phoneZone, at(24, 9, 31), done))
        assertEquals(0L, same.report.strikes)
        assertEquals(false, same.report.fullLantern)

        val more = before + tap(at(24, 10, 0), "h")
        val third = count(same.game, context(more, phoneZone, at(24, 10, 1), done))
        assertEquals(1L, third.report.strikes)

        val again = count(third.game, context(more, phoneZone, at(24, 10, 2), at(24, 10, 0)))
        assertEquals(0L, again.report.strikes)
        assertEquals(false, again.report.fullLantern)
        assertEquals(1L, again.game.strikes.single { it.task == "" }.hits.size.toLong())
    }

    private fun at(day: Int, hour: Int, minute: Int) =
        startOfDay(20261200 + day, ZoneId.of(zone)) + hour * 3_600_000L + minute * 60_000L

    private fun context(events: List<EmberEvent>, phoneZone: String, now: Long, full: Long) = CountContext(
        events, emptyList(), now, ZoneId.of(phoneZone), emptySet(), false, { "" }, emptyList(), emptyList(), { 0L }, full, false,
    )

    private fun SupportSQLiteDatabase.state() = execSQL(
        "INSERT INTO saga_state (id, startDay, embersSpent, prologueWalked, walked, openSeed, comebackPending, deathNoted, " +
            "welcomePending, pausedFrom, pausedTo, skillUsedStage, wordsJson, tagLinksJson, strikeDay, allyUsedStage, taskLinksJson) " +
            "VALUES (1, 20261201, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, '{}', '{}', 20261221, 0, '{}')",
    )

    @Test fun `without a game the new tables are empty`() = assertEquals(Stored(), migrated {})
}
