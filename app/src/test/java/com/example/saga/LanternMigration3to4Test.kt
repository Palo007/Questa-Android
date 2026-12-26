package com.example.saga

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternStore
import com.example.saga.data.Stored
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternRow
import com.example.saga.shared.damage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The game of Questa 1.11 becomes version 2. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternMigration3to4Test {
    private val name = "lantern-3-4-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), LanternDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val path: String get() = context.getDatabasePath(name).absolutePath
    private val head = """{"v":1,"content":1,"gameId":"g1","epoch":3,"saved":8,"zone":"Europe/Bratislava","startDay":20261201,""" +
        """"comeback":[0,0],"story":{"at":5,"dev":"d","classId":"Bard","reborn":[4,"Wizard"],"prologueWalked":3,"walked":2,"spent":6,""" +
        """"skillUsedStage":1,"allyUsedStage":0,"welcome":false,"open":null,"choices":[],"shades":[{"stage":1,"health":20,"carried":1,""" +
        """"vow":["a","Read"],"fellBy":null}],"memories":["m2","m1"],"items":["rope"],"words":[["nemesis","Soon"]],"later":7},""" +
        """"days":[],"strikeFrom":9,"strikes":[],"finds":[],"links":[["tag","wit",3]],"taskLinks":[],""" +
        """"gear":[["lamp","wit",1,6,1]],"hero":[["hand","lamp",7]],"unknown":{"b":1}}"""

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun create(text: String?) = helper.createDatabase(path, 3).use { db ->
        if (text != null) db.execSQL("INSERT INTO game_head (id, text) VALUES (1, ?)", arrayOf<Any>(text))
        if (text != null) rows(db)
        db.execSQL(
            "INSERT INTO game_local (id, known, linkNo, playSeq, sentSeq, continued, newer, deathNoted, comebackAt, pausedFrom, pausedTo) " +
                "VALUES (1, 'g1', 2, 5, 4, 0, 1, 1, 0, 0, 0)",
        )
        db.execSQL("INSERT INTO strike_note (day, task, title, names) VALUES (20261223, 'a', 'Read', '[\"vow\"]')")
    }

    private fun rows(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO game_day (day, back) VALUES (20261222, 0), (20261223, 1)")
        db.execSQL("INSERT INTO game_day_task (day, task, virtue) VALUES (20261222, 'a', ''), (20261223, 'a', 'wit'), (20261223, 'b', '')")
        db.execSQL(
            "INSERT INTO game_strike (day, task, stage, strikes, taps) VALUES (20261222, 'b', 1, 1, 0), (20261223, 'a', 1, 6, 3), " +
                "(20261223, 'b', 1, 2, 1)",
        )
        db.execSQL("INSERT INTO game_find (day, find) VALUES (20261223, 'feather')")
    }

    /** Runs the migration, checks the tables against the schema and opens the game like the app. */
    private fun <T> migrated(look: suspend (LanternStore) -> T): T = runBlocking {
        helper.runMigrationsAndValidate(path, 4, true, LanternDatabase.MIGRATION_3_4).close()
        val db = Room.databaseBuilder(context, LanternDatabase::class.java, name).addMigrations(LanternDatabase.MIGRATION_3_4).build()
        try {
            look(LanternStore(db))
        } finally {
            db.close()
        }
    }

    @Test fun `a game keeps its story, embers, damage, gear, finds and notes`() {
        create(head)
        val stored = migrated { it.read() }
        val game = stored.game!!
        val pack = game.packs.single()
        val story = pack.story!!
        assertEquals("g1" to 3L, game.gameId to game.epoch)
        assertEquals(listOf("Bard", 4L, 2L), game.heroClass.let { listOf(it.id, it.rebornAt, it.steps) })
        assertEquals(LANTERN_ROAD, game.active.pack)
        assertEquals(listOf(3L, 2L, 6L), listOf(story.prologueWalked, story.walked, story.spent))
        assertEquals(listOf("m2", "m1"), story.memories)
        assertEquals("7", story.extra.getValue("later").toString())
        assertEquals("""{"b":1}""", game.extra.getValue("unknown").toString())
        assertEquals("lamp", pack.gear.single().item)
        assertEquals("lamp", game.hero.single().virtue)
        assertEquals(listOf(20261223 to "feather"), pack.finds)
        val days = listOf(LanternDay(20261222, false, listOf("a" to "")), LanternDay(20261223, true, listOf("a" to "wit", "b" to "")))
        assertEquals(days, game.days)
        val hit = LanternHit(2, "1", 0)
        val rows = listOf(LanternRow(20261222, "b", emptyList()), LanternRow(20261223, "a", listOf(hit, hit, hit)), LanternRow(20261223, "b", listOf(hit)))
        assertEquals(rows, game.strikes)
        assertEquals("1 carried + 9 strikes", 10L, damage(game, LANTERN_ROAD, 1))
        assertEquals("g1", stored.local.known)
        assertEquals(listOf(2L, 5L, 4L), stored.local.let { listOf(it.linkNo, it.playSeq, it.sentSeq) })
        assertTrue(stored.local.deathNoted)
        assertFalse("this app can read what 1.11 could not", stored.local.newer)
        assertEquals(listOf("vow"), stored.notes.single().names)
    }

    @Test fun `a game that cannot be read stays broken with all its rows`() {
        for ((text, newer) in listOf("{oops" to false, "{\"v\":99}" to true)) {
            create(text)
            val (stored, raw) = migrated { it.read() to it.rawText() }
            assertTrue(stored.broken)
            assertNull(stored.game)
            assertEquals(newer, stored.ofNewerApp)
            assertEquals("g1", stored.local.known)
            assertEquals(
                text + "\n" + """{"days":[[20261222,0],[20261223,1]],""" +
                    """"tasks":[[20261222,"a",""],[20261223,"a","wit"],[20261223,"b",""]],""" +
                    """"strikes":[[20261222,"b",1,1,0],[20261223,"a",1,6,3],[20261223,"b",1,2,1]],"finds":[[20261223,"feather"]]}""",
                raw,
            )
            context.deleteDatabase(name)
        }
    }

    @Test fun `without a game the tables are empty and the notes stay`() {
        create(null)
        val stored = migrated { it.read() }
        assertEquals(Stored(local = stored.local, notes = stored.notes), stored)
        assertEquals("g1", stored.local.known)
    }

    @Test fun `a migration that fails half way leaves the old game`() {
        create(head)
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("CREATE TRIGGER stop BEFORE UPDATE ON game_head BEGIN SELECT RAISE(ABORT, 'stop'); END")
        }
        val db = Room.databaseBuilder(context, LanternDatabase::class.java, name).addMigrations(LanternDatabase.MIGRATION_3_4).build()
        assertTrue(runCatching { runBlocking { LanternStore(db).read() } }.isFailure)
        runCatching { db.close() }
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { old ->
            assertEquals(3, old.version)
            fun one(sql: String) = old.rawQuery(sql, null).use { c -> c.moveToFirst(); c.getString(0) }
            assertEquals(head, one("SELECT text FROM game_head"))
            assertEquals("9", one("SELECT SUM(strikes) FROM game_strike WHERE taps >= 0"))
            assertEquals("feather", one("SELECT find FROM game_find"))
            old.execSQL("DROP TRIGGER stop")
        }
        assertEquals("g1", migrated { it.read() }.game!!.gameId)
    }
}
