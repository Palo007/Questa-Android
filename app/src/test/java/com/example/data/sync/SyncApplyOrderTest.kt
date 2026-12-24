package com.example.data.sync

import com.example.data.local.entities.RewardEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The stored position numbers have gaps and negative values (new tasks go above the first one).
 * Writing the list index into the changed rows only mixed both kinds, and a task jumped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncApplyOrderTest : RoundTestBase() {

    private fun task(id: String, at: Long) = TaskEntity(id = id, type = "todo", title = id, createdAt = 1L, updatedAt = 10L, orderIndex = at)

    private fun JsonObject.list(key: String) = (getValue(key) as JsonArray).map { it.jsonObject }
    private fun JsonObject.id() = (getValue("id") as JsonPrimitive).content
    private fun JsonObject.with(vararg f: Pair<String, JsonPrimitive>) = JsonObject(this + f)

    @Test fun aChangedTask_keepsItsPlace() = runBlocking {
        val d = device(merger = OptiSnapshotMerger())
        d.link()
        listOf(task("a", -7), task("b", -3), task("c", 5)).forEach { d.repository.insertTask(it) }
        val local = d.manager.buildLocalSnapshot()
        val remote = local.list("tasks").map { if (it.id() == "a") it.with("title" to JsonPrimitive("new"), "updatedAt" to JsonPrimitive(20L)) else it }
        val rev = seedRemote(JsonObject(local + ("tasks" to JsonArray(remote))))
        d.seedBase(rev, CanonicalJson.canonicalJsonString(local))

        d.manager.sync()
        val now = d.repository.getAllTasksSync()
        assertEquals("new", now.single { it.id == "a" }.title)
        assertEquals(listOf("a", "b", "c"), now.map { it.id })
    }

    @Test fun aNewRewardFromTheOtherDevice_comesWhereItIsThere() = runBlocking {
        val d = device(merger = OptiSnapshotMerger())
        d.link()
        d.db.rewardDao().getAllRewardsSync().forEach { d.repository.deleteRewardRowOnly(it.id) }
        listOf("a" to 4L, "b" to 9L).forEach { (id, at) -> d.repository.insertReward(RewardEntity(id = id, title = id, cost = 1.0, createdAt = 1L, updatedAt = 10L, orderIndex = at)) }
        val local = d.manager.buildLocalSnapshot()
        val (a, b) = local.list("rewards")
        val c = a.with("id" to JsonPrimitive("c"), "title" to JsonPrimitive("c"), "updatedAt" to JsonPrimitive(20L))
        val rev = seedRemote(JsonObject(local + ("rewards" to JsonArray(listOf(a, b, c)))))
        d.seedBase(rev, CanonicalJson.canonicalJsonString(local))

        d.manager.sync()

        assertEquals(listOf("a", "b", "c"), d.repository.getAllRewardsSync().map { it.id })
    }
}
