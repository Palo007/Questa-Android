package com.example.data.sync

import com.example.data.sync.merge.OptiSnapshotMerger
import com.example.data.sync.merge.OptiMergeVectorsTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the phone clears is gone in the synced task, as in the web app; old subtasks get the web's id. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClearedFieldsTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private val web = """{"id":"d1","type":"daily","title":"Read","value":1,"done":true,"doneAt":1798000000000,"doneDay":20261223,"missedOn":20261220,
        "repeat":[true,true,true,true,true,false,false],"resetFreq":"daily","repsPerTap":5,"updatedAt":5,"createdAt":5,
        "history":[{"date":5,"completed":true,"scored":true,"reward":{"xp":1,"gold":2,"mp":0,"delta":1}}]}"""

    @Test fun anUntickedDaily_hasNoDoneAt() {
        val t = SerializationEngine.parseTaskEntity(obj(web))
        val out = SerializationEngine.buildTaskJson(t.copy(done = false, doneAt = null, doneDay = null, missedOn = null, repeat = null, resetFreq = null, repsPerTap = null,
            history = t.history.map { it.copy(reward = null, completed = null, scored = null) }))
        assertEquals(emptySet<String>(), out.keys intersect setOf("doneAt", "doneDay", "missedOn", "repeat", "resetFreq", "repsPerTap"))
        assertEquals(setOf("date"), ((out["history"] as JsonArray)[0] as JsonObject).keys)
    }

    @Test fun whatDidNotChange_keepsItsText() {
        val odd = web.replace("\"missedOn\":20261220", "\"missedOn\":\"20261220\"").replace("\"resetFreq\":\"daily\"", "\"resetFreq\":null").replace("\"scored\":true", "\"scored\":null")
        for (s in listOf(web, odd)) assertEquals(obj(s).toString(), SerializationEngine.buildTaskJson(SerializationEngine.parseTaskEntity(obj(s))).toString())
    }

    /** The ids come from the web app: legacySubtaskId('t1','milk',0), ('t1','milk',1), ('t1','',0), ('t1','čaj 🍵',0). */
    @Test fun oldSubtasks_getTheIdOfTheWebApp() {
        val t = SerializationEngine.parseTaskEntity(obj("""{"id":"t1","type":"todo","title":"x","updatedAt":5,"checklist":[
            {"text":"milk","done":false},{"text":"milk","done":true},{"id":"","text":""},{"text":"čaj 🍵"},{"id":"own","text":"milk"}]}"""))
        val ids = listOf("lg-j3yfar", "lg-j3yfaq", "lg-31wpsg", "lg-7k7s4f", "own")
        assertEquals(ids, t.checklist.map { it.id })
        assertEquals(ids, (SerializationEngine.buildTaskJson(t)["checklist"] as JsonArray).map { ((it as JsonObject)["id"] as kotlinx.serialization.json.JsonPrimitive).content })
    }
}
