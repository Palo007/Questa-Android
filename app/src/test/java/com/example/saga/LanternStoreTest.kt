package com.example.saga

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.saga.data.LanternDatabase
import com.example.saga.data.LanternLocal
import com.example.saga.data.LanternStore
import com.example.saga.data.StrikeNote
import com.example.saga.data.Stored
import com.example.saga.shared.LanternChoice
import com.example.saga.shared.LanternClass
import com.example.saga.shared.LanternDay
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternHit
import com.example.saga.shared.LanternLink
import com.example.saga.shared.LanternRow
import com.example.saga.shared.newGame
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanternStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, LanternDatabase::class.java).build()
    private val store = LanternStore(db)

    private val base = newGame(1_766_000_000_000L, "Europe/Bratislava", "dev", "g1")
    private val road = base.packs.single()
    private val game: LanternGame = base.copy(
        heroClass = LanternClass("Bard"),
        packs = listOf(
            road.copy(
                finds = listOf(20261223 to "feather"),
                story = road.story!!.copy(choices = listOf(LanternChoice("s1", "a", 5)), memories = listOf("m2", "m1")),
            ),
        ),
        days = listOf(LanternDay(20261222, false, listOf("a" to "", "b" to "wit")), LanternDay(20261223, true, listOf("a" to ""))),
        strikes = listOf(LanternRow(20261223, "a", listOf(LanternHit(2, "1", 0), LanternHit(1, "moss:1", 1_000_000)))),
        links = listOf(LanternLink("tag", "wit", 3)),
    )
    private val full = Stored(
        game,
        LanternLocal(known = "g1", playSeq = 2, continued = true, comebackOpen = "7" to 9L, pausedFrom = 20261201),
        listOf(StrikeNote(20261223, "a", "Read", listOf("streak", "vow"))),
    )

    @After fun tearDown() = db.close()

    private fun sql(text: String) = db.openHelper.writableDatabase.execSQL(text)

    private fun texts(query: String): List<String> = db.openHelper.writableDatabase.query(query).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    @Test fun `what is written is read back`() = runBlocking {
        assertEquals(Stored(), store.read())
        store.write(Stored(), full)
        assertEquals(full, store.read())
    }

    @Test fun `only changed rows are written and vanished ones deleted`() = runBlocking {
        store.write(Stored(), full)
        sql("CREATE TABLE seen (what TEXT)")
        for (table in listOf("game_head", "game_day", "game_day_task", "game_strike", "game_local", "strike_note")) {
            sql("CREATE TRIGGER ${table}_i AFTER INSERT ON $table BEGIN INSERT INTO seen VALUES ('+$table'); END")
            sql("CREATE TRIGGER ${table}_d AFTER DELETE ON $table BEGIN INSERT INTO seen VALUES ('-$table'); END")
        }
        val days = listOf(game.days[0].copy(tasks = game.days[0].tasks + ("c" to "")), game.days[1])
        val next = full.copy(game = game.copy(days = days, strikes = emptyList()))
        store.write(full, next)
        assertEquals(listOf("+game_day_task", "-game_strike"), texts("SELECT what FROM seen ORDER BY what"))
        assertEquals(next, store.read())
    }

    @Test fun `a game this app cannot read stays until it is replaced on purpose`() = runBlocking {
        store.write(Stored(), full)
        sql("UPDATE game_head SET text = '{\"v\":3}'")
        val broken = store.read()
        assertTrue(broken.broken)
        assertNull(broken.game)
        val noted = broken.copy(local = broken.local.copy(newer = true))
        store.write(broken, noted)
        assertEquals(listOf("{\"v\":3}"), texts("SELECT text FROM game_head"))
        assertTrue(store.read().local.newer)
        assertTrue(runCatching { store.write(noted, noted.copy(game = base)) }.isFailure)
        store.write(noted, noted.copy(game = base, broken = false), replaceBroken = true)
        assertEquals(base, store.read().game)
    }

    @Test fun `the copy of a game it cannot read holds the head text and every row`() = runBlocking {
        assertNull(store.rawText())
        store.write(Stored(), full)
        sql("UPDATE game_head SET text = '{\"v\":3}'")
        assertTrue(store.read().ofNewerApp)
        assertEquals(
            "{\"v\":3}\n" +
                """{"days":[[20261222,0],[20261223,1]],""" +
                """"tasks":[[20261222,"a",""],[20261222,"b","wit"],[20261223,"a",""]],""" +
                """"strikes":[[20261223,"a",[[2,"1",0],[1,"moss:1",1000000]]]]}""",
            store.rawText(),
        )
        sql("UPDATE game_head SET text = 'broken'")
        assertTrue(!store.read().ofNewerApp)
        sql("DROP TABLE game_day")
        assertTrue("strikes" in store.rawText()!!)
    }

    @Test fun `a strike row that cannot be read breaks the game and stays`() = runBlocking {
        store.write(Stored(), full)
        sql("UPDATE game_strike SET hits = '[[1]]'")
        val broken = store.read()
        assertTrue(broken.broken)
        assertNull(broken.game)
        assertTrue(runCatching { store.write(broken, broken.copy(game = base)) }.isFailure)
        assertEquals(listOf("[[1]]"), texts("SELECT hits FROM game_strike"))
        assertTrue("[[20261223,\"a\",[[1]]]]" in store.rawText()!!)
    }

    @Test fun `watch shows the latest write`() = runBlocking {
        assertEquals(Stored(), store.watch().first())
        store.write(Stored(), full)
        assertEquals(full, store.watch().first())
    }

    @Test fun `clear removes everything`() = runBlocking {
        store.write(Stored(), full)
        store.clear()
        assertEquals(Stored(), store.read())
    }
}
