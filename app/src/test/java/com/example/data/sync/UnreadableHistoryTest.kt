package com.example.data.sync

import com.example.data.sync.backup.AutoBackupEnabled
import com.example.data.sync.backup.FakeBackupRemote
import com.example.data.sync.backup.TieredBackupEngine
import com.example.data.sync.events.DiagRing
import com.example.data.sync.events.EventPusher
import com.example.data.sync.events.EvtCfg
import com.example.data.sync.events.FakeEventsRemote
import com.example.data.sync.events.FakeWatermark
import com.example.data.sync.events.InMemoryEvtCfgStore
import com.example.data.sync.events.PushOpts
import com.example.data.sync.events.RoomEventStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An event log that cannot be read is an error, never an empty log. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnreadableHistoryTest : Wp89TestBase() {
    private fun broken() = device89("dev-a").also { it.db.openHelper.writableDatabase.execSQL("DROP TABLE event_logs") }

    /** F31 */
    @Test fun noBackupWithoutTheHistory() = runBlocking {
        val d = broken()
        d.backupPrefs.setAutoBackupEnabled(AutoBackupEnabled(daily = true))
        val remote = FakeBackupRemote()
        var error: String? = null
        TieredBackupEngine(d.backupPrefs, { d.live.backupText() }, { d.deviceId }, { }, { error }, { error = it }, { _, _ -> })
            .maybeAutoExport(remote)
        assertTrue(remote.uploads.isEmpty())
        assertNotNull("the user is told", error)
    }

    /** F89 */
    @Test fun aForcedEventPush_fails_andOverwritesNothing() = runBlocking {
        val d = broken()
        val remote = FakeEventsRemote()
        val pusher = EventPusher(FakeWatermark(), InMemoryEvtCfgStore(EvtCfg()), RoomEventStore(d.db), { d.deviceId }, { 1L }, DiagRing({ 1L }))
        try {
            pusher.push(remote, PushOpts(force = true, forceFullPush = true))
        } catch (e: Exception) {
            assertTrue(remote.uploads.isEmpty())
            return@runBlocking
        }
        fail("an unreadable event log must not look like nothing to send")
    }
}
