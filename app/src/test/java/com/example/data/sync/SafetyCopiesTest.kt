package com.example.data.sync

import com.example.data.local.entities.TaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafetyCopiesTest : Wp89TestBase() {

    private var at = 0L
    private fun copies() = SafetyCopies(createTempDirectory("safety").toFile()) { ++at }

    @Test fun theNewestOfEachKindStay() {
        val c = copies()
        repeat(SafetyCopies.KEEP + 2) { c.save(ofDropbox = false, "d$it") }
        c.save(ofDropbox = true, "x")
        assertEquals(SafetyCopies.KEEP, c.all().count { !it.ofDropbox })
        assertEquals("x", c.latest.value!!.file.readText())
        assertEquals("d" + (SafetyCopies.KEEP + 1), c.all().first { !it.ofDropbox }.file.readText())
    }

    @Test fun everyKeptCopyIsListedNewestFirst() {
        val c = copies()
        c.save(ofDropbox = false, "a")
        c.save(ofDropbox = true, "b")
        c.save(ofDropbox = false, "c")
        assertEquals(listOf("c", "b", "a"), c.kept.value.map { it.file.readText() })
    }

    @Test fun aDamagedDropboxFileIsKeptBeforeAForcePush_butNotAsABackup() = runBlocking {
        val d = device89()
        d.link()
        d.repository.insertTask(todo("mine"))
        fake.seedState("{\"state\": broken")
        val dir = createTempDirectory("safety").toFile()
        val c = SafetyCopies(dir) { ++at }
        val eng = ForceOpsEngine(
            internals = d.manager, syncDataStore = d.syncDataStore, localSubset = { d.manager.buildLocalSnapshot() },
            isConfigured = { true }, keepDamaged = { c.saveDamaged(it) },
        )
        assertEquals(SyncResult.Ok, eng.forcePush())
        val kept = dir.listFiles().orEmpty().single()
        assertEquals("{\"state\": broken", kept.readText())
        assertTrue(c.all().isEmpty())
    }

    private fun engine(d: Wp89Device, keep: suspend (kotlinx.serialization.json.JsonObject?) -> Unit) = ForceOpsEngine(
        internals = d.manager, syncDataStore = d.syncDataStore, localSubset = { d.manager.buildLocalSnapshot() },
        isConfigured = { true }, keepCopy = keep,
    )

    private fun todo(id: String) = TaskEntity(id = id, type = "todo", title = id, updatedAt = 1L, createdAt = 1L)

    @Test fun aForcePullCanBeTakenBackByImportingTheCopy() = runBlocking {
        val d = device89()
        d.link()
        d.repository.insertTask(todo("mine"))
        seedRemote(state(task("theirs", "Theirs", 5)))
        val c = copies()
        val eng = engine(d) { dropbox ->
            if (dropbox == null) c.save(false, CanonicalJson.stringifyPretty(d.live.exporter().export(Section.entries.filter { it != Section.EVENTS }.toSet())))
        }
        assertEquals(SyncResult.Ok, eng.forcePull())
        assertEquals(listOf("theirs"), d.repository.getAllTasksSync().map { it.id })
        val file = kotlinx.serialization.json.Json.parseToJsonElement(c.all().single().file.readText()) as kotlinx.serialization.json.JsonObject
        d.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertTrue("mine" in d.repository.getAllTasksSync().map { it.id })
    }

    @Test fun whatAForcePushOverwritesIsKept_andCanBeImported() = runBlocking {
        val d = device89()
        d.link()
        d.repository.insertTask(todo("mine"))
        seedRemote(state(task("theirs", "Theirs", 5)))
        val c = copies()
        val eng = engine(d) { dropbox -> if (dropbox != null) c.save(true, d.importer.asBackupText(dropbox)) }
        assertEquals(SyncResult.Ok, eng.forcePush())
        val file = kotlinx.serialization.json.Json.parseToJsonElement(c.all().single().file.readText()) as kotlinx.serialization.json.JsonObject
        d.importer.importBackup(file, Section.entries.toSet(), ImportMode.REPLACE)
        assertTrue("theirs" in d.repository.getAllTasksSync().map { it.id })
    }

    @Test fun withoutACopyNothingIsReplaced() = runBlocking {
        val d = device89()
        d.link()
        d.repository.insertTask(todo("mine"))
        seedRemote(state(task("theirs", "Theirs", 5)))
        val before = fake.stateFile!!.content
        val eng = engine(d) { throw java.io.IOException("disk full") }
        for (r in listOf(eng.forcePull(), eng.forcePush())) assertTrue("$r", r.toString().contains("disk full"))
        assertEquals(listOf("mine"), d.repository.getAllTasksSync().map { it.id })
        assertEquals(before, fake.stateFile!!.content)
    }
}
