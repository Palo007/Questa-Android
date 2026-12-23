package com.example.data.sync

import com.example.data.local.entities.CharacterEntity
import com.example.data.local.entities.TaskEntity
import com.example.data.sync.merge.MergeTestSupport
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * CR-PWA-005 (F1, F63): gold, XP and habit counters stay right whatever happens to an upload.
 * The real SyncManager, merger and Room on two devices with one simulated Dropbox; the truth is
 * the sum of all operations. The web app has the same test: `tests/sync-totals.test.js`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncTotalsTest : RoundTestBase() {

    private data class Sums(var gold: Double, var xp: Int, var taps: Int)

    private suspend fun RoundDevice.char(): CharacterEntity = db.characterDao().getCharacterSync()!!
    private suspend fun RoundDevice.habit(): TaskEntity = db.taskDao().getTaskByIdSync("h1")!!
    private suspend fun RoundDevice.sums() = char().let { Sums(it.gold, total(it), habit().cUp) }
    private fun total(c: CharacterEntity) = MergeTestSupport.totalXp(JsonObject(mapOf("lvl" to JsonPrimitive(c.lvl), "xp" to JsonPrimitive(c.xp)))).toInt()

    private suspend fun RoundDevice.earn(gold: Int, xp: Int = 0) {
        val c = char()
        val (lvl, rest) = MergeTestSupport.levelFor((total(c) + xp).toDouble())
        db.characterDao().updateCharacter(c.copy(gold = c.gold + gold, lvl = lvl, xp = rest.toInt(), updatedAt = hlc.now()))
        repository.stampLocalSaved()
    }

    private suspend fun RoundDevice.tap(n: Int = 1, title: String? = null, at: Long = hlc.now()) {
        val t = habit()
        db.taskDao().updateTask(t.copy(cUp = t.cUp + n, title = title ?: t.title, updatedAt = at))
        repository.stampLocalSaved()
    }

    private suspend fun RoundDevice.start(first: Boolean): RoundDevice {
        link()
        if (first) {
            db.characterDao().insertCharacter(CharacterEntity(name = "h", gold = 5000.0, updatedAt = 1000))
            db.taskDao().insertTask(TaskEntity(id = "h1", type = "habit", title = "Walk", cUp = 50, cResetOn = 20261201, updatedAt = 1000, createdAt = 1000))
            repository.stampLocalSaved()
        } else {
            seedBase("none", "{}") // past the first-connect question
        }
        manager.sync()
        return this
    }

    /** A third device that is faster than the upload under way: it earns on top of the stored state. */
    private fun otherDeviceEarns(gold: Int, taps: Int) {
        val file = Json.parseToJsonElement(fake.stateFile!!.content).jsonObject
        val st = file["state"]!!.jsonObject
        fun JsonObject.plus(key: String, n: Int, at: Long) = JsonObject(this + mapOf(
            key to JsonPrimitive(MergeTestSupport.num(this, key) + n), "updatedAt" to JsonPrimitive(at)))
        val at = com.example.data.clock.PhysicalClock.nowMs()
        val tasks = JsonArray((st["tasks"] as JsonArray).map { it.jsonObject.plus("cUp", taps, at) })
        val next = JsonObject(st + mapOf("char" to st["char"]!!.jsonObject.plus("gold", gold, at), "tasks" to tasks))
        fake.seedState(CanonicalJson.canonicalJsonString(wrap(next, "dev-c", at)))
    }

    private fun run(seed: Int, lost: Boolean) = runBlocking {
        val rnd = Random(seed)
        val devs = listOf(device("dev-a$seed", OptiSnapshotMerger()).start(true), device("dev-b$seed", OptiSnapshotMerger()).start(false))
        val truth = Sums(5000.0, 0, 50)
        assertEquals("start", truth, devs[1].sums())
        repeat(40) {
            val d = devs.random(rnd)
            val x = rnd.nextDouble()
            when {
                x < .3 -> { val g = rnd.nextInt(1, 10); val e = rnd.nextInt(1, 21); d.earn(g, e); truth.gold += g; truth.xp += e }
                x < .4 -> { val g = rnd.nextInt(1, 31); d.earn(-g); truth.gold -= g }
                x < .45 -> { val e = minOf(5, d.sums().xp); d.tap(-1); d.earn(-3, -e); truth.taps--; truth.gold -= 3; truth.xp -= e }
                x < .6 -> { d.tap(); truth.taps++ }
                else -> {
                    val y = rnd.nextDouble()
                    var again = false
                    when {
                        y < .2 -> fake.scriptNext("/2/files/upload", 500, "{}")
                        // Known limit, as on the web: when another device uploads before this one tries
                        // again, a lost answer still counts twice. So this device tries again first.
                        y < .35 && lost -> { fake.loseNextUploadAnswer = true; again = true }
                        y < .6 -> { val g = rnd.nextInt(1, 10); fake.beforeStateUpload = { otherDeviceEarns(g, 1); truth.gold += g; truth.taps++ } }
                    }
                    d.manager.sync()
                    fake.script.clear(); fake.beforeStateUpload = null; fake.loseNextUploadAnswer = false
                    if (again) d.manager.sync()
                }
            }
        }
        repeat(3) { devs.forEach { it.manager.sync() } }
        for (d in devs) assertEquals("seed $seed ${d.deviceId}", truth, d.sums())
        val uploads = fake.stateUploadAttempts
        devs.forEach { assertEquals(SyncResult.NothingToPush, it.manager.sync()) }
        assertEquals("quiet afterwards", uploads, fake.stateUploadAttempts)
        fake.stateFile = null
    }

    @Test fun failedUploadsAndConflicts_countEverythingOnce() { for (seed in 1..8) run(seed, lost = false) }

    @Test fun lostAnswers_countEverythingOnce() { for (seed in 11..18) run(seed, lost = true) }

    /** The upload fails after the gain of the other device was merged in, then the app is closed. */
    @Test fun failedUpload_thenSpending_isNeitherDoubledNorUndone() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger()).start(true)
        val b = device("dev-b", OptiSnapshotMerger()).start(false)
        b.earn(50); b.manager.sync()
        a.earn(100)
        fake.scriptNext("/2/files/upload", 500, "{}")
        a.manager.sync()
        assertEquals(5150.0, a.char().gold, 0.0)
        assertEquals("the state merged in is the base", fake.stateFile!!.rev, a.base()!!.rev)
        a.earn(-5100); a.manager.sync(); b.manager.sync()
        assertEquals(listOf(50.0, 50.0), listOf(a.char().gold, b.char().gold))
    }

    /** F63: a local edit made after the last sync stays, although an older save time is around. */
    @Test fun editOfATaskWithAFutureStamp_staysOnBothDevices() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger()).start(true)
        val b = device("dev-b", OptiSnapshotMerger()).start(false)
        a.tap(title = "old", at = com.example.data.clock.PhysicalClock.nowMs() + 86_400_000L)
        a.manager.sync(); b.manager.sync(); a.manager.sync()
        b.tap(title = "my edit")
        b.manager.sync(); a.manager.sync(); b.manager.sync()
        assertEquals(listOf("my edit", "my edit"), listOf(a.habit().title, b.habit().title))
    }

    /** F63: the save times of a device are lower after its clock was corrected. */
    @Test fun ownEditsAfterAClockCorrection_stay() = runBlocking {
        val a = device("dev-a", OptiSnapshotMerger()).start(true)
        val ahead = com.example.data.clock.PhysicalClock.nowMs() + 86_400_000L
        a.tap(title = "ahead", at = ahead)
        a.syncDataStore.saveLocalSavedAt(ahead)
        a.manager.sync()
        for (title in listOf("one", "two", "three")) {
            a.tap(title = title)
            a.manager.sync()
            assertEquals(title, a.habit().title)
        }
    }
}
