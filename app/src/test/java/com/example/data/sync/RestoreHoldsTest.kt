package com.example.data.sync

import com.example.data.clock.PhysicalClock
import com.example.data.local.entities.RewardEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.local.entities.TombstoneEntity
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A restore must hold in the next sync rounds. Port of the PWA's restore-sync.test.js (01b86f6):
 * real import, real merge, a fake Dropbox. The PWA's snapshot cases have no counterpart here,
 * because the app has no local snapshots.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestoreHoldsTest : Wp89TestBase() {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val t0 = PhysicalClock.nowMs()
    private val old = t0 - 5 * day

    private fun dev(id: String) = device89(id, merger = OptiSnapshotMerger())
    private fun todo(id: String, title: String = id, at: Long = old) =
        TaskEntity(id = id, type = "todo", title = title, createdAt = t0 - 40 * day, updatedAt = at)

    /** Links all devices and makes the first one's state the state of all and of Dropbox. */
    private suspend fun agree(vararg ds: Wp89Device) {
        ds.forEach { it.link() }
        val snap = ds[0].manager.buildLocalSnapshot()
        ds.drop(1).forEach { it.manager.applyRemoteAsLocal(snap) }
        val rev = fake.seedState(CanonicalJson.canonicalJsonString(wrap(snap, ds[0].deviceId, 1L)))
        ds.forEach {
            it.db.syncBaseDao().writeAtomic(
                com.example.data.sync.auth.DropboxConfigRule.TEST_APP_KEY, FakeDropboxServer.SCRATCH_ACCOUNT_ID, rev,
                CanonicalJson.canonicalJsonString(snap))
        }
    }

    private suspend fun sync(vararg ds: Wp89Device) = ds.forEach {
        val r = it.manager.sync(SyncTrigger.MANUAL)
        assertTrue("${it.deviceId}: $r", r == SyncResult.Ok || r == SyncResult.NothingToPush)
    }

    private suspend fun Wp89Device.task(id: String) = repository.getAllTasksSync().firstOrNull { it.id == id }
    private suspend fun Wp89Device.title(id: String) = task(id)?.title
    private suspend fun Wp89Device.rename(id: String, title: String, at: Long) = repository.updateTask(task(id)!!.copy(title = title, updatedAt = at))
    private suspend fun Wp89Device.level(lvl: Int, gold: Double, at: Long) =
        repository.insertCharacter(repository.getCharacterSync().copy(lvl = lvl, gold = gold, updatedAt = at))
    private suspend fun Wp89Device.backup() = live.exporter { t0 }.export(null)
    private suspend fun Wp89Device.restored() = repository.getCharacterSync().let { c ->
        listOf(title("gone"), title("text"), repository.getAllRewardsSync().joinToString { it.title }, c.lvl, c.gold)
    }

    private class Three(val a: Wp89Device, val b: Wp89Device, val c: Wp89Device, val two: List<List<Any?>>) { val all get() = listOf(a, b, c) }

    /** The backup is made on A, then things go wrong on A and B. C is offline the whole time. */
    private suspend fun threeDevices(restore: suspend (Wp89Device, JsonObject) -> Unit): Three {
        val a = dev("dev-a"); val b = dev("dev-b"); val c = dev("dev-c")
        listOf(todo("gone"), todo("text", "good text"), todo("f"), todo("g"), todo("d").copy(type = "daily", streak = 7))
            .forEachIndexed { i, t -> a.repository.insertTask(t.copy(orderIndex = i.toLong())) }
        a.repository.insertReward(RewardEntity(id = "r", title = "good reward", cost = 5.0, createdAt = old, updatedAt = old))
        a.level(9, 500.0, old)
        agree(a, b, c)
        val file = a.backup()

        val bad = t0 - hour
        a.repository.deleteTaskById("gone"); a.rename("text", "bad text", bad)
        a.repository.deleteReward(a.repository.getAllRewardsSync().single()); a.level(3, 20.0, bad)
        a.repository.insertTask(todo("newA", at = bad)); b.repository.insertTask(todo("newB", at = bad)); c.repository.insertTask(todo("newC", at = bad))
        c.rename("f", "f edited on C", bad); c.rename("text", "offline text", t0 - hour / 2)
        sync(a, b, a, b)
        b.repository.insertTask(todo("newB2", at = t0 - 1000))
        restore(a, file)
        sync(a, b, a, b)
        val two = listOf(a.restored(), b.restored())
        c.rename("g", "g edited later", c.hlc.now())
        sync(c, a, b, c, a, b)
        return Three(a, b, c, two)
    }

    @Test fun replaceAll_whileConnected_holdsOnAllDevices_andKeepsNewerTasks() = runBlocking {
        val r = threeDevices { d, f -> d.importer.importBackup(f, Section.entries.toSet(), ImportMode.REPLACE) }
        val want = listOf<Any?>("gone", "good text", "good reward", 9, 500.0)
        assertEquals("both devices show the restored state after syncing", listOf(want, want), r.two)
        assertEquals("a device that was offline does not undo it", listOf(want, want, want), r.all.map { it.restored() })
        for (id in listOf("newA", "newB", "newB2", "newC")) assertEquals("$id is not lost", listOf(id, id, id), r.all.map { it.title(id) })
        assertEquals("an edit of a record the restore did not change is kept", List(3) { "f edited on C" }, r.all.map { it.title("f") })
        assertEquals(List(3) { "g edited later" }, r.all.map { it.title("g") })
        assertEquals("the daily keeps its streak", listOf(7, 7, 7), r.all.map { it.task("d")!!.streak })
    }

    /** Web: restore-sync.test.js F1. */
    @Test fun theOldCharacterIsImportedAgain_afterAPushedFreshStart() = runBlocking {
        val a = dev("dev-a"); val b = dev("dev-b")
        a.level(9, 500.0, old)
        agree(a, b)
        val file = a.backup()
        a.repository.insertCharacter(com.example.data.local.entities.CharacterEntity(updatedAt = a.hlc.now()))
        assertEquals(SyncResult.Ok, a.force.forcePush())
        sync(b)
        assertEquals(1, b.repository.getCharacterSync().lvl)
        a.importer.importBackup(file, setOf(Section.CHAR), ImportMode.MERGE)
        assertEquals("imported", 9, a.repository.getCharacterSync().lvl)
        sync(a, b, a)
        assertEquals("level 9 is back and stays", listOf(9, 9), listOf(a, b).map { it.repository.getCharacterSync().lvl })
    }

    @Test fun replaceOfSomeSections_holds_andTouchesNothingElse() = runBlocking {
        val r = threeDevices { d, f -> d.importer.importBackup(f, setOf(Section.TODOS, Section.REWARDS), ImportMode.REPLACE) }
        val want = listOf<Any?>("gone", "good text", "good reward", 3, 20.0)
        assertEquals(listOf(want, want), r.two)
        assertEquals(List(3) { "good text" }, r.all.map { it.title("text") })
    }

    @Test fun merge_bringsDeletedRecordsBackForGood_andTheNewerTextWins() = runBlocking {
        val r = threeDevices { d, f -> d.importer.importBackup(f, Section.entries.toSet(), ImportMode.MERGE) }
        assertEquals(List(3) { "gone" }, r.all.map { it.title("gone") })
        assertEquals(listOf(1, 1, 1), r.all.map { it.repository.getAllRewardsSync().size })
        assertTrue(r.all.none { it.repository.getAllTasksSync().any { t -> t.title == "good text" } })
        assertEquals("Merge keeps the character of this device", listOf(3, 3), r.two.map { it[3] })
    }

    @Test fun replace_whileConnected_stampsOnlyWhatChanged() = runBlocking {
        val a = dev("dev-a")
        listOf("same", "text").forEach { a.repository.insertTask(todo(it)) }
        a.level(9, 500.0, old)
        a.link()
        val file = a.backup()
        a.rename("text", "bad", t0 - hour)
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertEquals("unchanged: the stamp stays, so newer edits elsewhere still win", old, a.task("same")!!.updatedAt)
        assertTrue(a.task("text")!!.updatedAt >= t0)
        assertTrue(a.repository.getCharacterSync().updatedAt >= t0)
    }

    @Test fun replace_whileConnected_keepsWhatWasNeverUploaded_andRestoresThePause() = runBlocking {
        val a = dev("dev-a"); val b = dev("dev-b")
        fun view(id: String) = SerializationEngine.parseViewEntity(
            Json.parseToJsonElement("""{"id":"$id","name":"$id","createdAt":1,"updatedAt":$old}""").jsonObject)
        a.repository.insertTask(todo("old")); a.repository.insertTask(todo("dead"))
        a.repository.insertCustomView(view("v0"))
        agree(a, b)
        val file = a.backup()
        a.repository.setPause(true)
        sync(a, b)
        assertTrue(b.repository.pauseState().paused)
        a.repository.insertTask(todo("fresh", at = a.hlc.now()))
        a.repository.insertReward(RewardEntity(id = "rw", title = "rw", cost = 1.0, createdAt = t0, updatedAt = a.hlc.now()))
        a.repository.insertCustomView(view("v1"))
        a.repository.insertTask(todo("binned", at = a.hlc.now())); a.repository.deleteTaskById("binned")
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        sync(a, b, a, b)
        for (d in listOf(a, b)) {
            assertEquals(d.deviceId, listOf("dead", "fresh", "old"), d.repository.getAllTasksSync().map { it.id }.sorted())
            assertEquals(d.deviceId, listOf("rw"), d.repository.getAllRewardsSync().map { it.id })
            assertEquals(d.deviceId, listOf("v0", "v1"), d.repository.getAllCustomViewsSync().filter { it.source != null }.map { it.id }.sorted())
            assertEquals("${d.deviceId}: not paused, as in the backup", false, d.repository.pauseState().paused)
        }
    }

    @Test fun replace_notConnected_keepsTheStampsOfTheFile() = runBlocking {
        val a = dev("dev-a")
        listOf("x", "y").forEach { a.repository.insertTask(todo(it)) }
        a.level(5, 100.0, old)
        val file = a.backup()
        a.rename("x", "new x", t0 - hour); a.repository.deleteTaskById("y"); a.level(1, 0.0, t0 - hour)
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertEquals(listOf("x", old), a.task("x")!!.let { listOf(it.title, it.updatedAt) })
        val tomb = a.repository.getAllTombstonesSync().single { it.id == "y" }
        assertTrue("deleted here: stamped, or the deletion would win at a later connect", a.task("y")!!.updatedAt > tomb.at)
        assertEquals("an old backup must not beat the character in Dropbox later", listOf<Any>(5, old),
            a.repository.getCharacterSync().let { listOf(it.lvl, it.updatedAt) })
    }

    @Test fun deletionMarks_areTheUnionOfBothSides_theNewestPerId() = runBlocking {
        val a = dev("dev-a")
        a.repository.insertTombstone(TombstoneEntity("both", 5L)); a.repository.insertTombstone(TombstoneEntity("file", 7L))
        val file = a.backup()
        a.repository.deleteTombstoneRowOnly("file")
        a.repository.insertTombstone(TombstoneEntity("both", 9L)); a.repository.insertTombstone(TombstoneEntity("here", 3L))
        for (sections in listOf(setOf(Section.DEVICES), Section.entries.toSet())) {
            a.importer.importBackup(file, sections, ImportMode.REPLACE)
            assertEquals("$sections", mapOf("both" to 9L, "file" to 7L, "here" to 3L), a.repository.getAllTombstonesSync().associate { it.id to it.at })
        }
    }

    @Test fun mergeIntoAFreshInstall_takesTheCharacterWithItsOwnStamp() = runBlocking {
        val src = dev("dev-a"); src.level(5, 100.0, old)
        val d = dev("dev-b"); d.link(); d.repository.getCharacterSync()
        d.importer.importBackup(src.backup(), Section.entries.toSet(), ImportMode.MERGE)
        assertEquals("the first sync decides between it and the one in Dropbox", listOf<Any>(5, old),
            d.repository.getCharacterSync().let { listOf(it.lvl, it.updatedAt) })
    }

    @Test fun anImport_isAnEditOfTheUser_soASyncFollows() = runBlocking {
        val a = dev("dev-a"); a.link()
        a.repository.insertTask(todo("x"))
        val file = a.backup()
        a.rename("x", "bad", t0 - hour)
        var writes = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) { a.repository.localWrites.collect { writes++ } }
        yield(); writes = 0
        a.importer.importBackup(file, setOf(Section.TODOS), ImportMode.REPLACE)
        repeat(10) { yield() }
        job.cancel()
        assertEquals(1, writes)
    }

    @Test fun recordsWithoutAStamp_countFromTheirCreation() = runBlocking {
        val a = dev("dev-a")
        val file = Json.parseToJsonElement("""{"char":{"name":"Mira"},"prefs":{},"tasks":[{"id":"x","type":"todo","title":"x","createdAt":$old}],
            "rewards":[{"id":"r","title":"r","cost":1,"createdAt":$old}],"tags":[{"id":"g","name":"g","color":"#fff","createdAt":$old}]}""").jsonObject
        suspend fun stamps() = listOf(a.task("x")!!.updatedAt, a.repository.getAllRewardsSync().single().updatedAt, a.repository.getAllTagsSync().single().updatedAt)
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertEquals(listOf(old, old, old), stamps())
        a.link()
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertEquals("nothing changed, so nothing is stamped", listOf(old, old, old), stamps())
        // stored by an earlier version, which kept the missing stamp as 0
        a.repository.insertTask(a.task("x")!!.copy(updatedAt = 0L))
        a.repository.insertReward(a.repository.getAllRewardsSync().single().copy(updatedAt = 0L))
        a.repository.insertTag(a.repository.getAllTagsSync().single().copy(updatedAt = 0L))
        a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertEquals("still nothing changed", listOf(old, old, old), stamps())
    }

    @Test fun aCharacterWithoutAStamp_countsAsOld() = runBlocking {
        val a = dev("dev-a")
        for (stamp in listOf("", ""","updatedAt":$JsonNull""")) {
            val file = Json.parseToJsonElement("""{"char":{"name":"Mira","lvl":5$stamp},"tasks":[],"rewards":[],"prefs":{},"tags":[]}""").jsonObject
            a.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
            assertEquals(0L, a.repository.getCharacterSync().updatedAt)
        }
    }
}
