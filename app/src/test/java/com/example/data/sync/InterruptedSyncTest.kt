package com.example.data.sync

import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.auth.DropboxConfigRule
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A sync action that is cut off, or that meets a damaged file, neither doubles nor loses anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InterruptedSyncTest : Wp89TestBase() {
    private suspend fun Wp89Device.gold() = db.characterDao().getCharacterSync()!!.gold
    private suspend fun Wp89Device.earn(n: Int) {
        val c = db.characterDao().getCharacterSync()!!
        db.characterDao().updateCharacter(c.copy(gold = c.gold + n, updatedAt = hlc.now()))
        repository.stampLocalSaved()
    }

    /** Two devices in step, 100 gold; then b earns 50 and uploads it. */
    private suspend fun pair(): Pair<Wp89Device, Wp89Device> {
        val a = device89("dev-a", merger = OptiSnapshotMerger()); val b = device89("dev-b", merger = OptiSnapshotMerger())
        a.link(); b.link()
        a.db.characterDao().insertCharacter(CharacterEntity(name = "h", gold = 100.0, updatedAt = 1000))
        a.db.taskDao().insertTask(TaskEntity(id = "t", type = "todo", title = "mine", updatedAt = 1000, createdAt = 1000))
        a.repository.stampLocalSaved()
        a.manager.sync()
        assertEquals(SyncResult.Ok, b.force.forcePull())
        b.earn(50); b.manager.sync()
        return a to b
    }

    @Test fun forcePull_whoseBaseCannotBeStored_changesNothing() = runBlocking {
        val (a, _) = pair()
        a.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_base BEFORE INSERT ON sync_base BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        val r = a.force.forcePull()
        assertTrue("$r", r is SyncResult.Error && r.kind == ErrorKind.BASE_WRITE)
        a.db.openHelper.writableDatabase.execSQL("DROP TRIGGER no_base")
        a.manager.sync()
        assertEquals("the 50 count once", 150.0, a.gold(), 0.0)
    }

    @Test fun forcePush_repairsADamagedFile() = runBlocking {
        for (damaged in listOf("not json", "[]", "{\"state\":5}")) {
            val (a, b) = pair()
            fake.seedState(damaged)
            assertTrue(a.manager.sync() is SyncResult.Error)
            assertEquals(damaged, SyncResult.Ok, a.force.forcePush())
            assertEquals(SyncResult.NothingToPush, a.manager.sync())
            assertTrue("the file is sound again", fake.stateFile!!.content.contains("\"mine\""))
            b.manager.sync()
            assertEquals(null, b.syncDataStore.lastSyncError.first())
            fake.stateFile = null
        }
    }

    @Test fun forcePush_withoutAnAnswerFromDropbox_uploadsNothing() = runBlocking {
        val (a, _) = pair()
        fake.requests.clear()
        fake.scriptNext("/2/files/download", 500, "{}")
        val r = a.force.forcePush()
        assertTrue("$r", r is SyncResult.Error && r.kind == ErrorKind.HTTP)
        assertEquals(0, fake.stateUploads().size)
    }

    @Test fun disconnectDuringADownload_keepsBothSides() = runBlocking {
        val (a, _) = pair()
        a.earn(7)
        val base = a.base()
        fake.duringStateDownload = { runBlocking { a.manager.disconnect() } }
        a.manager.sync()
        assertEquals("nothing is merged without the base", 107.0, a.gold(), 0.0)
        assertEquals("the base stays", base, a.base())
        a.link()
        a.manager.sync()
        assertEquals("both gains after connecting again", 157.0, a.gold(), 0.0)
    }

    @Test fun disconnectDuringAnUpload_keepsBothSides() = runBlocking {
        val (a, b) = pair()
        a.earn(7)
        fake.beforeStateUpload = { runBlocking { a.manager.disconnect() } }
        a.manager.sync()
        a.link()
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        assertEquals(listOf(157.0, 157.0), listOf(a.gold(), b.gold()))
    }
}
