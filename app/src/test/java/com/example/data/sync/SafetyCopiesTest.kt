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

    /** The clock was ahead when the older copies were made, and is right again now. */
    @Test fun aNewCopyStays_alsoWhenTheOlderOnesAreFromTheFuture() {
        val c = copies()
        at = 1000L
        repeat(SafetyCopies.KEEP) { c.save(ofDropbox = false, "old$it") }
        at = 10L
        c.save(ofDropbox = false, "new")
        assertEquals("new", c.kept.value.first().file.readText())
        assertEquals(SafetyCopies.KEEP, c.kept.value.size)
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

    @Test fun theSameTextAgainDoesNotPushOutOlderCopies() {
        val c = copies()
        c.save(ofDropbox = true, "old")
        repeat(SafetyCopies.KEEP + 1) { c.save(ofDropbox = true, "now"); c.saveDamaged("bad") }
        assertEquals(listOf("now", "old"), c.all().map { it.file.readText() })
        assertEquals("one damaged file", 1, c.damaged.value!!.file.parentFile!!.listFiles()!!.count { it.name.endsWith(".txt") })
        c.save(ofDropbox = false, "now")
        assertEquals("the other kind has its own copy", 3, c.all().size)
        c.save(ofDropbox = true, "old")
        assertEquals("an older text is saved again", 4, c.all().size)
    }

    @Test fun noPartsOfFilesStay() {
        val dir = createTempDirectory("safety").toFile()
        java.io.File(dir, "5-device.json.tmp").writeText("half")
        var t = 10L
        val c = SafetyCopies(dir) { t }
        c.save(ofDropbox = false, "a")
        assertEquals(listOf("10-device.json"), dir.list()!!.toList())
        t = 11L
        // A folder with something in it stands in the way, so the rename fails.
        java.io.File(dir, "11-damaged.txt/x").mkdirs()
        assertTrue(runCatching { c.saveDamaged("b") }.exceptionOrNull() is java.io.IOException)
        assertEquals(listOf("10-device.json", "11-damaged.txt"), dir.list()!!.sorted())
    }

    @Test fun theDamagedFileIsOfferedOnItsOwn_alsoAfterARestart() {
        val dir = createTempDirectory("safety").toFile()
        val c = SafetyCopies(dir) { ++at }
        c.saveDamaged("first"); c.saveDamaged("second")
        for (x in listOf(c, SafetyCopies(dir) { ++at })) {
            assertEquals("second", x.damaged.value!!.file.readText())
            assertTrue(x.kept.value.isEmpty() && x.latest.value == null)
        }
    }
}
