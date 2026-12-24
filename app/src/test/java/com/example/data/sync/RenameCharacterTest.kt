package com.example.data.sync

import com.example.data.local.entities.CharacterEntity
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Renamed on the phone after the PC had changed the character: the old name came back everywhere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RenameCharacterTest : RoundTestBase() {
    @Test fun theNewName_winsOverAnEarlierChangeElsewhere() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger())
        a.link()
        a.db.characterDao().insertCharacter(CharacterEntity(name = "old", gold = 5.0, updatedAt = 1000))
        a.manager.sync()
        val st = Json.parseToJsonElement(fake.stateFile!!.content).jsonObject["state"]!!.jsonObject
        val char = JsonObject(st["char"]!!.jsonObject + mapOf("gold" to JsonPrimitive(9), "updatedAt" to JsonPrimitive(2000)))
        fake.seedState(CanonicalJson.canonicalJsonString(wrap(JsonObject(st + ("char" to char)), "dev-b", 1L)))
        a.repository.editCharacter { it.copy(name = "new") }
        a.manager.sync()
        val c = a.db.characterDao().getCharacterSync()!!
        assertEquals("new", c.name)
        assertEquals("the gold of the PC is kept", 9.0, c.gold, 0.0)
    }
}
