package com.example.data.sync.events

import com.example.data.local.entities.EventLogEntity
import com.example.data.sync.DropboxService.FileEntry
import com.example.data.sync.EventSyncEngine
import com.example.data.sync.RoundContext
import com.example.data.sync.merge.MergeContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The event log in Dropbox never gets poorer, and one bad file, event or clock stops nothing for good. */
class EventLossTest {
    private val now = 1_798_000_000_000L // Dec 2026
    private val day = 86_400_000L
    private val month = EventSyncEngine.evtMonthKey(now)
    private val own = "dev-me-$month.json"
    private fun ev(n: Int, dev: String = "dev-me") = EvtTestData.ev("$dev-$n", now - day + n, dev)
    private fun file(vararg e: EventLogEntity) = RawEventFile(JsonArray(e.map { EvtTestData.jsonOf(it) }).toString(), "r1")
    private fun uids(text: String) = (Json.parseToJsonElement(text) as JsonArray).map { it.jsonObject["uid"].toString().trim('"') }
    private fun diag() = DiagRing({ now })
    private fun pusher(store: FakeEventStore, cfg: EvtCfgStore, w: FakeWatermark = FakeWatermark()) = EventPusher(w, cfg, store, { "dev-me" }, { now }, diag())
    private val old = (1..10).map { ev(it) }
    private fun uploadedOnce() = InMemoryEvtCfgStore(EvtCfg(fullPushAt = now - 1000, fileCounts = mapOf<String, JsonElement>(own to EvtPushGuard.fileCountEntry(old))))

    /** F68: the database is lost, the settings are not. With as many new events as before the old month was overwritten. */
    @Test fun lostEvents_comeBackFromDropbox_insteadOfBeingDeletedThere() = runBlocking {
        for (count in listOf(3, 10, 12)) for (force in listOf(false, true)) {
            val store = FakeEventStore((101..100 + count).map { ev(it) })
            val remote = FakeEventsRemote().apply { downloads[own] = file(*old.toTypedArray()) }
            pusher(store, uploadedOnce()).push(remote, PushOpts(force, force))
            assertEquals("$count $force", (old + (101..100 + count).map { ev(it) }).map { it.uid }.toSet(), uids(remote.uploads.single().second).toSet())
            assertEquals(10 + count, store.rows.size)
        }
    }

    @Test fun whenTheFileCannotBeRead_nothingIsUploaded() = runBlocking {
        val remote = FakeEventsRemote().apply { downloadFails[own] = 500 }
        val r = pusher(FakeEventStore(listOf(ev(101))), uploadedOnce()).push(remote)
        assertEquals(listOf(own), r.blocked)
        try { pusher(FakeEventStore(listOf(ev(101))), uploadedOnce()).push(remote, PushOpts(true, true)); fail("no error") } catch (e: EventsHttpException) { }
        assertTrue(remote.uploads.isEmpty())
    }

    /** As in the web app (sync-open-findings.test.js): or they are counted for ever. */
    @Test fun blockedMonthsPastTheAgeLimit_areForgotten() = runBlocking {
        val mark = Json.parseToJsonElement("""{"at":1,"local":1,"known":2}""")
        val cfg = InMemoryEvtCfgStore(EvtCfg(fullPushAt = now - 1000, pushBlocked = mapOf("dev-me-202301.json" to mark, "dev-c-$month.json" to mark)))
        val r = pusher(FakeEventStore(listOf(ev(1))), cfg).push(FakeEventsRemote())
        assertEquals(setOf("dev-c-$month.json"), cfg.cfg.pushBlocked.keys)
        assertEquals(listOf("dev-c-$month.json"), r.blocked)
    }

    /** F84. */
    @Test fun marksFromAClockThatWasAhead_stopNothing() = runBlocking {
        val ahead = now + 365 * day
        val remote = FakeEventsRemote(listOf(FileEntry("dev-b-$month.json", "r1"))).apply { downloads["dev-b-$month.json"] = file(ev(1, "dev-b")) }
        val store = FakeEventStore(listOf(ev(1)))
        val cfg = InMemoryEvtCfgStore(EvtCfg(fullPushAt = ahead, lastPullAt = ahead, fullScanAt = ahead, badRevs = mapOf("dev-b-$month.json" to EvtPullHealer.badRev("r1", ahead))))
        val w = FakeWatermark(ahead)
        assertEquals(1, pusher(store, cfg, w).push(remote).uploaded.size)
        assertTrue(w.value <= now); assertTrue(cfg.cfg.fullPushAt <= now)
        EventPuller(cfg, store, { "dev-me" }, { now }, diag()).pull(remote)
        assertEquals(listOf("dev-b-1"), store.inserted.map { it.uid })
        assertTrue(cfg.cfg.lastPullAt <= now); assertTrue(cfg.cfg.fullScanAt <= now)
    }

    /** F99. */
    @Test fun oneFailingFile_keepsNoOtherAway() = runBlocking {
        val names = listOf("dev-a", "dev-b", "dev-c").map { "$it-$month.json" }
        val remote = FakeEventsRemote(names.map { FileEntry(it, "r1") })
        remote.downloads[names[0]] = file(ev(1, "dev-a")); remote.downloadFails[names[1]] = 500; remote.downloads[names[2]] = file(ev(1, "dev-c"))
        val store = FakeEventStore(); val cfg = InMemoryEvtCfgStore()
        try { EventPuller(cfg, store, { "dev-me" }, { now }, diag()).pull(remote); fail("the error is reported") } catch (e: EventsHttpException) { assertEquals(500, e.status) }
        assertEquals(listOf("dev-a-1", "dev-c-1"), store.inserted.map { it.uid })
        assertEquals(setOf(names[0], names[2]), cfg.cfg.fileRevs.keys)
    }

    @Test fun aFailedUpload_doesNotStopTheDownload() = runBlocking {
        val name = "dev-b-$month.json"
        val remote = FakeEventsRemote(listOf(FileEntry(name, "r1"))).apply { downloads[name] = file(ev(1, "dev-b")); uploadFails = true }
        val store = FakeEventStore(listOf(ev(1)))
        val errors = mutableListOf<String>()
        val step = EventsStep(FakeWatermark(), InMemoryEvtCfgStore(), store, { "dev-me" }, { remote }, { now }, diag(), { errors += it })
        val r = step.run(RoundContext(remote = null, local = JsonObject(emptyMap()), merged = null,
            ctx = MergeContext.forRound(localDev = "dev-me", remoteDev = null, nowPhysical = now, localSavedAt = null)))
        assertEquals(listOf("dev-b-1"), store.inserted.map { it.uid })
        assertTrue("$r $errors", errors.single().contains("upload failed: 500"))
    }

    /** An object in a known field stopped all downloads; a number that does not fit was lost and the event stored twice. */
    @Test fun oddValues_areKeptAndStoredOnce() = runBlocking {
        val name = "dev-b-$month.json"
        val text = """[{"ts":${now - day},"uid":"b-1","dev":"dev-b","kind":"complete","value":{"a":1}},{"ts":${now - day + 1},"uid":"b-2","dev":"dev-b","kind":"habitTap","reps":2.5}]"""
        val remote = FakeEventsRemote(listOf(FileEntry(name, "r1"))).apply { downloads[name] = RawEventFile(text, "r1") }
        val store = FakeEventStore(); val cfg = InMemoryEvtCfgStore()
        repeat(2) { EventPuller(cfg, store, { "dev-me" }, { now }, diag()).pull(remote, force = true) }
        assertEquals(listOf("b-1", "b-2"), store.rows.map { it.uid })
        assertEquals(Json.parseToJsonElement(text).let { (it as JsonArray).map { e -> e.jsonObject.toMap() } }, store.rows.map { EvtTestData.jsonOf(it).toMap() })
    }

    /** F115: the whole history went up every day, and an event in the future in every round. */
    @Test fun whatDidNotChange_isNotUploadedAgain() = runBlocking {
        val store = FakeEventStore(old + ev(2).copy(uid = "far", timestamp = now + 400 * day) + ev(3).copy(uid = "soon", timestamp = now + 5 * 60_000))
        val cfg = InMemoryEvtCfgStore(); val w = FakeWatermark(); val remote = FakeEventsRemote()
        repeat(4) { pusher(store, cfg, w).push(remote) }
        assertEquals(listOf("/events/$own"), remote.uploads.map { it.first })
        cfg.cfg = cfg.cfg.copy(fullPushAt = now - 2 * day)
        pusher(store, cfg, w).push(remote)
        assertEquals("nothing new at the daily upload", 1, remote.uploads.size)
        EventPuller(cfg, store, { "dev-me" }, { now }, diag()).pull(remote) // the listing has no own file: somebody deleted it
        cfg.cfg = cfg.cfg.copy(fullPushAt = now - 2 * day)
        pusher(store, cfg, w).push(remote)
        assertEquals("a deleted file comes back", 2, remote.uploads.size)
    }

    /** F101: a late tap from the widget lowers the mark while an upload runs. */
    @Test fun aMarkLoweredDuringAnUpload_staysLow() = runBlocking {
        val w = FakeWatermark()
        val remote = FakeEventsRemote()
        val slow = object : EventsRemote by remote {
            override suspend fun uploadText(path: String, text: String) { remote.uploadText(path, text); w.value = now - 2 * day }
        }
        w.value = now - day // older ones are up already
        pusher(FakeEventStore(old), uploadedOnce().apply { cfg = cfg.copy(fileCounts = emptyMap()) }, w).push(slow)
        assertEquals(now - 2 * day, w.value)
    }
}
