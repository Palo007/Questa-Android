package com.example.data.sync

import com.example.data.local.entities.TaskEntity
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
}
