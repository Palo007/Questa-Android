package com.example.data.sync

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.example.data.sync.events.DataStoreEvtCfgStore
import com.example.data.sync.events.DiagRing
import com.example.data.sync.events.EventPuller
import com.example.data.sync.events.EventPusher
import com.example.data.sync.events.EventsRemote
import com.example.data.sync.events.EvtTestData
import com.example.data.sync.events.FakeEventStore
import com.example.data.sync.events.FakeEventsRemote
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What belongs to one Dropbox folder never reaches the next account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionMarksTest : Wp89TestBase() {
    private val marks: List<Preferences.Key<*>> = listOf(
        SyncDataStore.EVT_LAST_UPLOAD_TS, SyncDataStore.EVT_FILE_REVS, SyncDataStore.EVT_LAST_PULL_AT,
        SyncKeys.EVT_FULL_SCAN_AT, SyncKeys.EVT_BAD_REVS, SyncKeys.EVT_FULL_PUSH_AT,
        SyncKeys.INBOX_HABITS_HASH, SyncKeys.INBOX_REMINDERS_HASH,
    )
    private val now = 1_790_000_000_000L

    private suspend fun Wp89Device.setMarks() {
        prefsStore.edit {
            it[SyncDataStore.EVT_LAST_UPLOAD_TS] = 5L
            it[SyncDataStore.EVT_FILE_REVS] = "{\"a.json\":\"r1\"}"
            it[SyncDataStore.EVT_LAST_PULL_AT] = 6L
            it[SyncKeys.EVT_FULL_SCAN_AT] = 7L
            it[SyncKeys.EVT_BAD_REVS] = "{}"
            it[SyncKeys.EVT_FULL_PUSH_AT] = now
            it[SyncKeys.INBOX_HABITS_HASH] = "h"
            it[SyncKeys.INBOX_REMINDERS_HASH] = "r"
        }
    }

    private suspend fun Wp89Device.marksLeft() = prefsStore.data.first().let { p -> marks.filter { p.contains(it) }.map { it.name } }

    @Test fun anotherAccount_startsWithoutTheMarksOfTheOldOne() = runBlocking {
        val d = device89(); d.link(); d.setMarks()
        d.syncDataStore.markLinked("dbid:other")
        assertEquals(emptyList<String>(), d.marksLeft())
    }

    @Test fun theSameAccountAgain_keepsItsMarks() = runBlocking {
        val d = device89(); d.link(); d.setMarks()
        d.syncDataStore.markLinked(FakeDropboxServer.SCRATCH_ACCOUNT_ID)
        assertEquals(marks.map { it.name }, d.marksLeft())
    }

    @Test fun disconnect_removesTheInboxHashesToo() = runBlocking {
        val d = device89(); d.link(); d.setMarks()
        d.syncDataStore.clearForDisconnect()
        assertEquals(emptyList<String>(), d.marksLeft())
    }

    @Test fun disconnectDuringAPush_savesNoMarks() = runBlocking {
        val d = device89(); d.link(); d.setMarks()
        val inner = FakeEventsRemote()
        val remote = object : EventsRemote by inner {
            override suspend fun uploadText(path: String, text: String) {
                inner.uploadText(path, text)
                d.syncDataStore.clearForDisconnect()
            }
        }
        val pusher = EventPusher(
            DataStoreEventWatermark(d.syncDataStore), DataStoreEvtCfgStore(d.prefsStore),
            FakeEventStore(listOf(EvtTestData.ev("u1", now - 1000))), { "dev-me" }, { now }, DiagRing({ now }),
        )
        pusher.push(remote)
        assertEquals("the push reached the upload", 1, inner.uploads.size)
        assertEquals(emptyList<String>(), d.marksLeft())
        assertNull(d.prefsStore.data.first()[SyncKeys.EVT_FILE_COUNTS])
    }

    @Test fun disconnectDuringAPull_savesNoMarks() = runBlocking {
        val d = device89(); d.link(); d.setMarks()
        val inner = FakeEventsRemote()
        val remote = object : EventsRemote by inner {
            override suspend fun listEvents(): List<DropboxService.FileEntry> {
                d.syncDataStore.clearForDisconnect()
                return inner.listEvents()
            }
        }
        EventPuller(DataStoreEvtCfgStore(d.prefsStore), FakeEventStore(), { "dev-me" }, { now }, DiagRing({ now })).pull(remote)
        assertEquals(1, inner.listCalls)
        assertEquals(emptyList<String>(), d.marksLeft())
    }
}
