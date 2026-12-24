package com.example.data.sync

import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.TagEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * One damaged value in Dropbox must not stop the sync of the phone (F86, F90 and values the task
 * columns cannot hold). The web app has the same test: `tests/sync-damaged-rows.test.js`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DamagedRemoteTest : RoundTestBase() {
    private fun j(s: String): JsonElement = Json.parseToJsonElement(s)
    private fun other(extra: String) = """[{"id":"n","type":"daily","title":"new","updatedAt":5,"createdAt":5,$extra}]"""

    private val kinds: Map<String, Map<String, JsonElement>> = buildMap {
        for (k in listOf("tasks", "rewards", "tags", "devices", "deletions", "charHistory"))
            for (v in listOf("[null]", "{}", "\"x\"", "[1,\"a\"]", """[{"title":"no id"}]""")) put("$k $v", mapOf(k to j(v)))
        put("an null", mapOf("an" to j("null")))
        put("an.views [null]", mapOf("an" to j("""{"views":[null],"metrics":{}}""")))
        put("monthlyBackups {}", mapOf("monthlyBackups" to j("{}")))
        for (x in listOf(""""checklist":{}""", """"checklist":[null,"a"]""", """"repeat":[1,0,null,true,"x",{},false]""", """"tags":[null,{},"g"]""",
            """"history":[null,5,{"date":5,"repeat":[1,null],"checklist":[null]}]""")) put(x, mapOf("tasks" to j(other(x))))
    }

    @Test fun oneDamagedValue_neverStopsTheSync() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger())
        a.link()
        a.db.characterDao().insertCharacter(CharacterEntity(name = "h", gold = 5.0, updatedAt = 1000))
        a.repository.insertTask(TaskEntity(id = "t", type = "todo", title = "mine", updatedAt = 1000, createdAt = 1000))
        a.repository.insertTag(TagEntity(id = "g", name = "home", color = "", updatedAt = 1000, createdAt = 1000))
        a.manager.sync()
        val file = Json.parseToJsonElement(fake.stateFile!!.content).jsonObject
        val bad = mutableListOf<String>()
        for ((name, damage) in kinds) {
            val st = JsonObject(file["state"]!!.jsonObject + damage)
            fake.seedState(CanonicalJson.canonicalJsonString(wrap(st, "dev-b", 1L)))
            val r = a.manager.sync()
            if (r != SyncResult.Ok && r != SyncResult.NothingToPush) { bad += "$name: $r"; continue }
            if (a.db.taskDao().getTaskByIdSync("t") == null || a.repository.getAllTagsSync().isEmpty()) bad += "$name: lost data"
            val now = Json.parseToJsonElement(fake.stateFile!!.content).jsonObject["state"]!!.jsonObject
            for (k in listOf("tasks", "rewards", "tags", "devices", "deletions"))
                if ((now[k] as? JsonArray)?.all { (it as? JsonObject)?.get("id") is JsonPrimitive } != true) bad += "$name: $k in Dropbox still damaged"
            a.manager.sync() // uploads the values as the phone holds them now
            val again = a.manager.sync()
            if (again != SyncResult.NothingToPush) bad += "$name: not quiet afterwards, $again"
        }
        assertTrue("${bad.size} of ${kinds.size}:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun aTaskWithOddValues_arrivesWithTheRest() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger())
        a.link(); a.seedBase("none", "{}")
        fake.seedState(CanonicalJson.canonicalJsonString(wrap(JsonObject(mapOf("tasks" to j(other(
            """"repeat":[1,0,null,true,1,0,false],"checklist":[null,{"id":"c","text":"step","done":false}],"tags":["g",null]""")))), "dev-b", 1L)))
        a.manager.sync()
        val t = a.db.taskDao().getTaskByIdSync("n")!!
        assertEquals(listOf(true, false, false, true, true, false, false), t.repeat)
        assertEquals(listOf("step"), t.checklist.map { it.text })
        assertEquals(listOf("g"), t.tags)
    }
}
