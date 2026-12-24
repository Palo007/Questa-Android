package com.example.data.sync

import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.merge.ClampPolicy
import com.example.data.sync.merge.ConflictThrottle
import com.example.data.sync.merge.MergeContext
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F73, F6, F96 with two devices (the web app has tests/force-push-holds.test.js). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForcePushHoldsTest : Wp89TestBase() {

    private fun remote() = Json.parseToJsonElement(fake.stateFile!!.content).jsonObject["state"]!!.jsonObject
    private fun titles(st: JsonObject) = st["tasks"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content }.sorted()
    private suspend fun titles(d: Wp89Device) = d.repository.getAllTasksSync().map { it.title }.sorted()
    private fun todo(id: String, title: String, at: Long) = TaskEntity(id = id, type = "todo", title = title, updatedAt = at, createdAt = 1L)
    private suspend fun edit(d: Wp89Device, id: String, title: String) {
        d.repository.insertTask(d.repository.getAllTasksSync().single { it.id == id }.copy(title = title, updatedAt = d.hlc.now()))
    }

    /** Two devices with the same three tasks. */
    private suspend fun pair(): Pair<Wp89Device, Wp89Device> {
        val a = device89("dev-a", merger = OptiSnapshotMerger())
        val b = device89("dev-b", merger = OptiSnapshotMerger())
        a.link(); b.link()
        a.repository.insertTask(todo("k", "keep", 1)); a.repository.insertTask(todo("e", "right", 1)); a.repository.insertTask(todo("j", "deleted by B", 1))
        a.manager.sync()
        b.force.forcePull()
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        assertEquals(titles(a), titles(b))
        return a to b
    }

    /** B makes changes and uploads them. A never saw them. */
    private suspend fun wrongBy(b: Wp89Device) {
        edit(b, "e", "wrong")
        b.repository.deleteTask(b.repository.getAllTasksSync().single { it.id == "j" })
        b.repository.insertTask(todo("n", "unwanted", b.hlc.now()))
        b.manager.sync()
        assertEquals(listOf("keep", "unwanted", "wrong"), titles(remote()))
    }

    private val right = listOf("deleted by B", "keep", "right")

    @Test fun thePushedStateHoldsOnBothDevices() = runBlocking {
        val (a, b) = pair()
        wrongBy(b)
        assertEquals(SyncResult.Ok, a.force.forcePush())
        assertEquals(right, titles(remote()))
        b.manager.sync(); a.manager.sync(); b.manager.sync()
        assertEquals("Dropbox", right, titles(remote()))
        assertEquals("B", right, titles(b))
        assertEquals("A", right, titles(a))
        val rev = fake.stateFile!!.rev
        repeat(3) { a.manager.sync(); b.manager.sync() }
        assertEquals("then it is quiet", rev, fake.stateFile!!.rev)
    }

    @Test fun aLaterChangeOfTheOtherDeviceStillCounts() = runBlocking {
        val (a, b) = pair()
        wrongBy(b)
        a.force.forcePush()
        b.hlc.ratchet(a.hlc.now())
        edit(b, "k", "edited later")
        b.manager.sync(); a.manager.sync()
        assertEquals(listOf("deleted by B", "edited later", "right"), titles(a))
    }

    @Test fun aPushWithoutDifferences_changesNoStamps() = runBlocking {
        val (a, _) = pair()
        val before = remote()
        a.force.forcePush()
        assertEquals(before["tasks"], remote()["tasks"])
        assertEquals(before["deletions"], remote()["deletions"])
    }

    @Test fun aDamagedFileIsReplaced() = runBlocking {
        val (a, _) = pair()
        fake.seedState("{\"state\":")
        assertEquals(SyncResult.Ok, a.force.forcePush())
        assertEquals(right, titles(remote()))
    }

    @Test fun dataOfANewerAppIsLeftAlone() = runBlocking {
        val (a, _) = pair()
        fake.seedState("""{"schema":2,"savedAt":1,"deviceId":"x","state":{"tasks":[]}}""")
        val content = fake.stateFile!!.content
        for (r in listOf(a.force.forcePush(), a.force.forcePull(), a.manager.sync())) {
            assertTrue("$r", r.toString().contains(NEWER_DATA_MESSAGE))
        }
        assertEquals(content, fake.stateFile!!.content)
        assertEquals(right, titles(a))
    }

    @Test fun aFreshStartHolds_theOldCharacterDoesNotComeBack() = runBlocking {
        val (a, b) = pair()
        suspend fun lvl(d: Wp89Device) = d.repository.getCharacterSync().lvl
        fun remoteLvl() = remote()["char"]!!.jsonObject["lvl"]!!.jsonPrimitive.content.toDouble().toInt()
        a.repository.insertCharacter(a.repository.getCharacterSync().copy(lvl = 9, xp = 50, updatedAt = a.hlc.now()))
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        assertEquals(9, lvl(b))
        a.repository.insertCharacter(CharacterEntity(updatedAt = a.hlc.now()))
        assertEquals(SyncResult.Ok, a.force.forcePush())
        b.manager.sync(); a.manager.sync(); b.manager.sync()
        assertEquals("level 1 everywhere", listOf(1, 1, 1), listOf(remoteLvl(), lvl(a), lvl(b)))
        b.repository.insertCharacter(b.repository.getCharacterSync().copy(xp = 7, updatedAt = b.hlc.now()))
        b.manager.sync(); a.manager.sync()
        assertEquals("new progress counts", 7, a.repository.getCharacterSync().xp)
    }

    @Test fun aFailedPushChangesNothing_nowAndLater() = runBlocking {
        val (a, b) = pair()
        wrongBy(b)
        val before = a.manager.buildLocalSnapshot()
        fake.scriptNext("/2/files/upload", 400, "no")
        assertTrue(a.force.forcePush() is SyncResult.Error)
        assertEquals("no new stamps, no deletion marks", before, a.manager.buildLocalSnapshot())
        a.manager.sync(); b.manager.sync()
        assertEquals("what B did is still there", listOf("keep", "unwanted", "wrong"), titles(remote()))
        assertEquals(listOf("keep", "unwanted", "wrong"), titles(a))
    }

    @Test fun aChangeMadeDuringTheUploadIsKept() = runBlocking {
        val (a, b) = pair()
        wrongBy(b)
        fake.beforeStateUpload = { fake.beforeStateUpload = null; runBlocking { edit(a, "k", "edited meanwhile") } }
        assertEquals(SyncResult.Ok, a.force.forcePush())
        assertTrue(titles(a).contains("edited meanwhile"))
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        for (t in listOf(titles(remote()), titles(a), titles(b))) assertEquals(listOf("deleted by B", "edited meanwhile", "right"), t)
    }

    /** The same cases as C9 in the web's tests/char-merge.test.js. */
    @Test fun theMarkOfAFreshStart_onlyAnOlderCharacterYields() {
        val at = 1_790_251_200_000L
        fun st(c: String, mark: Boolean = false) = Json.parseToJsonElement(
            """{"char":$c,"tasks":[],"rewards":[],"tags":[],"devices":[],"lastCron":20260924,"deletions":${if (mark) """[{"id":"char","at":$at}]""" else "[]"}}""").jsonObject
        fun real(t: Long) = """{"lvl":14,"xp":20,"gold":30,"hp":40,"maxHp":50,"updatedAt":$t}"""
        val old = real(at - 5); val later = real(at + 5)
        val fresh = """{"lvl":1,"xp":0,"gold":0,"hp":50,"maxHp":50,"updatedAt":$at}"""
        fun lvl(b: JsonObject, l: JsonObject, r: JsonObject): Int {
            val ctx = MergeContext(localDev = "devA", remoteDev = "devB", futureCeil = at + ClampPolicy.MAX_FUTURE_SKEW_MS, nowPhysical = at,
                localToday = 20260924, zone = java.time.ZoneId.of("UTC"), throttle = ConflictThrottle())
            return OptiSnapshotMerger().merge(b, l, r, ctx) { }["char"]!!.jsonObject["lvl"]!!.jsonPrimitive.content.toInt()
        }
        assertEquals("a marked fresh remote wins", 1, lvl(st(old), st(old), st(fresh, true)))
        assertEquals("also without a base", 1, lvl(st("{}"), st(old), st(fresh, true)))
        assertEquals("a marked fresh local too", 1, lvl(st(fresh, true), st(fresh, true), st(old)))
        assertEquals("changed after the mark: stays", 14, lvl(st(old), st(later), st(fresh, true)))
        assertEquals("the same from the other side", 14, lvl(st(fresh, true), st(fresh, true), st(later)))
        assertEquals("without a mark the real one stays", 14, lvl(st(old), st(old), st(fresh)))
    }

    @Test fun theStampedFields() {
        fun o(vararg p: Pair<String, Any?>) = JsonObject(p.associate { (k, v) ->
            k to when (v) { is JsonObject -> v; is JsonArray -> v; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v as String?) }
        })
        fun l(vararg e: JsonObject) = JsonArray(e.toList())
        fun st(x: String, paused: Boolean) = o(
            "tasks" to l(o("id" to "t", "updatedAt" to 1)), "rewards" to l(o("id" to "r", "title" to x, "updatedAt" to 1)), "tags" to l(),
            "char" to o("gold" to x, "updatedAt" to 1), "pause" to o("paused" to paused, "pausedDays" to l(), "at" to 1),
            "an" to o("views" to l(o("id" to "v$x", "updatedAt" to 1)), "metrics" to l()), "deletions" to l(),
        )
        var t = 100L
        val s = ForcedStamper.stamp(st("mine", false), st("theirs", true)) { ++t }
        fun at(e: JsonObject, k: String = "updatedAt") = e[k]!!.jsonPrimitive.contentOrNull!!.toLong()
        assertEquals("equal rows keep their stamp", 1L, at(s["tasks"]!!.jsonArray[0].jsonObject))
        assertTrue(at(s["rewards"]!!.jsonArray[0].jsonObject) > 100)
        assertTrue(at(s["char"]!!.jsonObject) > 100)
        assertTrue(at(s["pause"]!!.jsonObject, "at") > 100)
        assertTrue(at(s["an"]!!.jsonObject["views"]!!.jsonArray[0].jsonObject) > 100)
        assertEquals(listOf("vtheirs"), s["deletions"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertEquals("the same state gives the same state", st("mine", false), ForcedStamper.stamp(st("mine", false), st("mine", false)) { ++t })
    }

    /** A device whose clock was ahead left the mark. Web: force-push-holds.test.js. */
    @Test fun playIsKept_whenTheMarkOfAFreshStartIsAheadOfTheClock() = runBlocking {
        val (a, b) = pair()
        val ahead = a.hlc.now() + 30 * 60_000L
        a.repository.insertTombstone(com.example.data.local.entities.TombstoneEntity("char", ahead))
        a.repository.insertTask(TaskEntity(id = "h", type = "habit", title = "h", updatedAt = a.hlc.now(), createdAt = 1L))
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        assertTrue(a.repository.scoreHabitUp("h"))
        val xp = a.repository.getCharacterSync().xp
        assertTrue("the tap gives xp", xp > 0)
        assertEquals(ahead + 1, a.repository.getCharacterSync().updatedAt)
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        assertEquals("on both devices", listOf(xp, xp), listOf(a, b).map { it.repository.getCharacterSync().xp })
        b.repository.editCharacter { it.copy(name = "New name") }
        assertEquals(ahead + 1, b.repository.getCharacterSync().updatedAt)
    }

    @Test fun theStampOfTheCharacterAndTheMark() {
        fun st(char: String, mark: Long? = null) = Json.parseToJsonElement(
            """{"char":$char,"deletions":${if (mark != null) """[{"id":"char","at":$mark}]""" else "[]"}}""").jsonObject
        fun real(t: Long) = """{"lvl":9,"xp":5,"gold":3,"updatedAt":$t}"""
        val fresh = """{"lvl":1,"xp":0,"gold":0,"updatedAt":1}"""
        fun charAt(s: JsonObject) = s["char"]!!.jsonObject["updatedAt"]!!.jsonPrimitive.content.toLong()
        fun markAt(s: JsonObject) = s["deletions"]!!.jsonArray.single().jsonObject["at"]!!.jsonPrimitive.content.toLong()
        val now = { 100L }
        assertEquals("pushed over a fresh start", 501L, charAt(ForcedStamper.stamp(st(real(1)), st(fresh, 500), now)))
        assertEquals("the mark is only here", 501L, charAt(ForcedStamper.stamp(st(real(1), 500), st(fresh), now)))
        assertEquals("Dropbox has the same one", 501L, charAt(ForcedStamper.stamp(st(real(1), 500), st(real(1), 500), now)))
        assertEquals("newer than the mark already", 600L, charAt(ForcedStamper.stamp(st(real(600), 500), st(real(600), 500), now)))
        assertEquals("no mark", 100L, charAt(ForcedStamper.stamp(st(real(1)), st(fresh), now)))
        assertEquals("another fresh start", 700L, markAt(ForcedStamper.stamp(st(fresh, 500), st(real(700), 500), now)))
        fun imported(mark: Long?, mode: ImportMode, connected: Boolean) =
            charAt(ImportStamper.stamp(st(fresh, mark), st(real(1)), setOf(Section.CHAR), mode, connected, now))
        assertEquals("imported", 501L, imported(500, ImportMode.MERGE, false))
        assertEquals("imported, Replace", 501L, imported(500, ImportMode.REPLACE, true))
        assertEquals("imported without a mark", 1L, imported(null, ImportMode.MERGE, true))
    }
}
