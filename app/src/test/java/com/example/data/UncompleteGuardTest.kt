package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.AppBootQuiesce
import com.example.data.boot.BootGate
import com.example.data.clock.DefaultHlcClock
import com.example.data.local.AppDatabase
import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.ChecklistItem
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.SyncDataStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.Executor

/**
 * The PWA un-ticks only a done task: `toggle` calls uncompleteDaily/uncompleteTodo behind
 * `t.done` (Opti 3581f49 app.js:6268, 6272), so un-ticking a task that is not done writes no
 * character, no task and no `uncomplete` activity event. A double tap must not log a second
 * `uncomplete` (HistoryBackfill pairs complete/uncomplete LIFO and would drop an older day).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UncompleteGuardTest {

    private val nowMs = 1_792_144_800_000L

    private lateinit var db: AppDatabase
    private lateinit var repository: RpgRepository
    private lateinit var savedClock: () -> Long
    private lateinit var savedZone: () -> ZoneId

    @Before
    fun setUp() {
        AppBootQuiesce.quiesce()
        savedClock = BootGate.clock
        savedZone = BootGate.zoneProvider
        BootGate.clock = { nowMs }
        BootGate.zoneProvider = { ZoneId.of("UTC") }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val same = Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().setQueryExecutor(same).setTransactionExecutor(same).build()
        repository = RpgRepository(
            db.characterDao(), db.taskDao(), db.rewardDao(), db.eventLogDao(),
            db.tagDao(), db.deviceDao(), db.charHistoryDao(), db.tombstoneDao(),
            db.customViewDao(), db.snapshotExtrasDao(), db.metricsExtrasDao(),
            SyncDataStore(context), database = db, hlc = DefaultHlcClock(1_000L) { }
        )
        runBlocking {
            repository.insertCharacter(
                CharacterEntity(lvl = 2, xp = 100, gold = 50.0, mp = 5, hp = 50.0, maxHp = 50.0, updatedAt = 0L)
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        BootGate.clock = savedClock
        BootGate.zoneProvider = savedZone
        AppBootQuiesce.quiesce()
    }

    private fun daily(id: String) = TaskEntity(
        id = id, type = "daily", title = "D", difficulty = "easy", value = 1.0,
        streak = 4, repeat = List(7) { true }, createdAt = 1, updatedAt = 1
    )

    private fun todo(id: String) = TaskEntity(
        id = id, type = "todo", title = "T", difficulty = "easy", value = 1.0, createdAt = 1, updatedAt = 1
    )

    private fun events(kind: String) =
        runBlocking { db.eventLogDao().getLogsInRangeSync(0L, Long.MAX_VALUE) }.filter { it.kind == kind }

    private fun stored(id: String) = runBlocking { db.taskDao().getTaskByIdSync(id) }!!

    @Test
    fun `un-tick of a not-done task writes nothing and logs no event`() {
        for (t in listOf(daily("d1"), todo("t1"))) {
            runBlocking { repository.insertTask(t) }
            val before = stored(t.id)
            val charBefore = runBlocking { repository.getCharacterSync() }

            assertFalse(runBlocking { repository.uncompleteTask(t.id) })

            assertEquals("task row unchanged for ${t.type}", before, stored(t.id))
            assertEquals("character unchanged for ${t.type}", charBefore, runBlocking { repository.getCharacterSync() })
        }
        assertTrue("no uncomplete event", events("uncomplete").isEmpty())
    }

    @Test
    fun `double un-tick after one completion logs exactly one uncomplete event`() {
        runBlocking {
            repository.insertTask(daily("d1"))
            assertTrue(repository.completeTask("d1"))
            assertTrue(repository.uncompleteTask("d1"))
            val afterFirst = stored("d1")
            val charAfterFirst = repository.getCharacterSync()
            assertFalse(repository.uncompleteTask("d1"))
            assertEquals(afterFirst, stored("d1"))
            assertEquals(charAfterFirst, repository.getCharacterSync())
        }
        assertEquals(1, events("complete").size)
        assertEquals(1, events("uncomplete").size)
    }

    /** The web's logEvent objects for the same actions (app.js completeTask, uncompleteDaily). */
    @Test
    fun `complete and uncomplete events say what was given and taken back`() {
        runBlocking {
            repository.insertTask(daily("d1").copy(value = 0.0, checklist = listOf(ChecklistItem("s1", "one", true), ChecklistItem("s2", "two", false))))
            repository.insertTask(todo("t1").copy(value = 0.0, createdAt = 5L))
            repository.completeTask("d1")
            repository.completeTask("t1")
            repository.uncompleteTask("d1")
        }
        val reward = """"reward":{"xp":7,"gold":1.2,"mp":1,"delta":1}"""
        val complete = events("complete").associate { it.taskId to Json.parseToJsonElement(it.payloadJson!!) }
        assertEquals(
            Json.parseToJsonElement("""{$reward,"repeat":[true,true,true,true,true,true,true],
                "checklist":[{"id":"s1","text":"one","done":true},{"id":"s2","text":"two","done":false}]}"""),
            complete["d1"]
        )
        assertEquals(Json.parseToJsonElement("""{$reward,"createdAt":5,"completedAt":$nowMs}"""), complete["t1"])
        assertEquals(
            Json.parseToJsonElement("""{"clawback":{"xp":7,"gold":1.2,"mp":1}}"""),
            Json.parseToJsonElement(events("uncomplete").single().payloadJson!!)
        )
    }
}
