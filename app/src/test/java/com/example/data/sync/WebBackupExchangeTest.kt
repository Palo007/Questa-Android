package com.example.data.sync

import com.example.data.local.entities.EventLogEntity
import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Backup files travel between the web app and this app. The fixtures were written by the real web
 * app with made-up data: web_old.json by 3581f49, whose events still hold `src`, `was` and `to`,
 * and web_new.json by 01b86f6, which leaves these three fields out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebBackupExchangeTest : Wp89TestBase() {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("fixtures/web-backup/$name")!!.readText()

    @Test fun aBackupOfTheWebApp_isRestored_oldAndNew() = runBlocking {
        for (name in listOf("web_old.json", "web_new.json")) {
            val d = device89("dev-$name")
            val r = d.importer.importBackupText(fixture(name), Section.entries.toSet(), ImportMode.REPLACE)
            assertEquals(name, 5, r.eventsAdded)
            assertEquals(name, listOf("h1", "d1", "o1"), d.repository.getAllTasksSync().sortedBy { it.orderIndex }.map { it.id })
            assertEquals(name, listOf("Mira", 9, 500.5), d.repository.getCharacterSync().let { listOf(it.name, it.lvl, it.gold) })
            assertEquals(name, listOf("v1"), d.repository.getAllCustomViewsSync().filter { it.source != null }.map { it.id })
        }
    }

    /** A clock correction logs `was` and `to`; without the strip this app refused its own backup. */
    @Test fun aClockCorrectionInTheHistory_keepsTheBackupReadable() = runBlocking {
        val src = device89("dev-src")
        src.repository.insertTask(TaskEntity(id = "h1", type = "habit", title = "Drink water", createdAt = 1L, updatedAt = 2L))
        src.repository.insertLog(EventLogEntity(timestamp = 1_782_900_000_000L, kind = "hlcReset",
            payloadJson = """{"was":1782909000000,"to":1782900000000,"driftMs":9000000}"""))
        src.repository.insertLog(EventLogEntity(timestamp = 1_782_900_001_000L, kind = "habitTap", taskId = "h1", taskTitle = "Drink water", direction = 1,
            payloadJson = """{"src":"android-shortcut","late":false}"""))
        val text = src.live.backupText(src.live.exporter { 1_782_900_002_000L })
        val events = (Json.parseToJsonElement(text) as JsonObject)["E"]!!.jsonArray.map { it.jsonObject }
        assertTrue(events.none { e -> listOf("src", "was", "to").any { it in e } })
        assertTrue("the rest of the event stays", events.any { "driftMs" in it })
        assertTrue("the history on the device keeps the fields", src.repository.allLogs.first().any { it.payloadJson.orEmpty().contains("\"was\"") })
        // Read by the web app in a manual check (tools/verify_with_pwa.mjs --import takes it too).
        File(if (File("../fixtures").isDirectory) "build" else "app/build", "kotlin_backup_for_web.json").writeText(text)

        val d = device89("dev-dst")
        assertEquals(2, d.importer.importBackupText(text, Section.entries.toSet(), ImportMode.REPLACE).eventsAdded)
    }
}
