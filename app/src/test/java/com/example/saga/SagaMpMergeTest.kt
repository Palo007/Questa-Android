package com.example.saga

import kotlinx.serialization.json.JsonPrimitive
import com.example.data.sync.merge.ConflictSink
import com.example.data.sync.merge.MergeContext
import com.example.data.sync.merge.MergeTestSupport
import com.example.data.sync.merge.MergeTestSupport.num
import com.example.data.sync.merge.MergeTestSupport.obj
import com.example.data.sync.merge.OptiSnapshotMerger
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The merge keeps spent MP spent, also after an old watermark (which took off too much until the
 * merge rules of December 2026; the class skill is free in phase 1 for that reason).
 */
class SagaMpMergeTest {

    private val base = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":30,"updatedAt":100}"""
    private val spent = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":20,"updatedAt":200}"""
    private val earnedElsewhere = """{"id":1,"lvl":2,"xp":15,"gold":22,"mp":30,"updatedAt":300}"""

    private fun snap(char: String): JsonObject = obj(
        """{"tasks":[],"rewards":[],"tags":[],"devices":[],"an":{"views":[],"metrics":[]},""" +
            """"history":[],"charHistory":[],"monthlyBackups":[],"deletions":[],"lastCron":0,"char":$char}"""
    )

    /** The merged character's mp, through the real merger, with the spender local and then remote. */
    private fun mergedMp(base: String, spender: String, other: String): List<Double> {
        fun run(local: String, remote: String, ld: String, rd: String): Double {
            val ctx = MergeContext(ld, rd, futureCeil = 10_000L, nowPhysical = 9_880L, localToday = 20261223)
            val out = OptiSnapshotMerger().merge(snap(base), snap(local), snap(remote), ctx, ConflictSink { })
            return num(out["char"] as JsonObject, "mp")
        }
        return listOf(run(spender, other, "devA", "devB"), run(other, spender, "devB", "devA"))
    }

    @Test
    fun `lowered mp survives when the other side did not change the character`() {
        assertEquals(listOf(20.0, 20.0), mergedMp(base, spent, base))
    }

    @Test
    fun `lowered mp survives when the other side changed other things`() {
        assertEquals(listOf(20.0, 20.0), mergedMp(base, spent, earnedElsewhere))
    }

    @Test
    fun `lowered mp survives the char pipeline of CharTiebreak and CharAccumulate`() {
        val out = MergeTestSupport.mergeChar(snap(base), snap(spent), snap(earnedElsewhere), "devA", "devB")
        assertEquals(20.0, num(out.char, "mp"), 0.0)
    }

    /** An absorption watermark (`abs`) above the base mp once took off more than was spent (0 left). */
    @Test
    fun `an old watermark takes only the mp that was spent`() {
        val abs = """"abs":{"devA":{"ua":50,"xp":0,"gold":0,"mp":30},"devB":{"ua":50,"xp":0,"gold":0,"mp":30}}"""
        val b = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":20,"updatedAt":100,$abs}"""
        val mine = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":10,"updatedAt":200,$abs}"""
        val other = """{"id":1,"lvl":2,"xp":15,"gold":22,"mp":20,"updatedAt":300,$abs}"""
        assertEquals(listOf(10.0, 10.0), mergedMp(b, mine, other))
    }

    /** The Orb of Rebirth here while the other device goes on: level 1 with what was earned there meanwhile. */
    @Test
    fun `a rebirth holds against a device that went on`() {
        val b = """{"cls":"Mage","lvl":42,"xp":50,"hp":20,"maxHp":50,"mp":7,"gold":300,"updatedAt":1000}"""
        val born = """{"cls":"Bard","lvl":1,"xp":0,"hp":50,"maxHp":50,"mp":7,"gold":200,"updatedAt":3000}"""
        val on = """{"cls":"Mage","lvl":42,"xp":80,"hp":20,"maxHp":50,"mp":7,"gold":305,"updatedAt":2000}"""
        for (sides in listOf(listOf(born, on, "devA", "devB"), listOf(on, born, "devB", "devA"))) {
            val ctx = MergeContext(sides[2], sides[3], futureCeil = 10_000L, nowPhysical = 9_880L, localToday = 20261223)
            val c = OptiSnapshotMerger().merge(snap(b), snap(sides[0]), snap(sides[1]), ctx, ConflictSink { })["char"] as JsonObject
            assertEquals(listOf(1.0, 30.0, 205.0), listOf(num(c, "lvl"), num(c, "xp"), num(c, "gold")))
            assertEquals("Bard", (c["cls"] as JsonPrimitive).content)
        }
    }

    /** The cases of the web's tests/rebirth.test.js. */
    @Test
    fun `the class and level of the last rebirth hold in every merge`() {
        fun char(cls: String, lvl: Int, xp: Int, gold: Int, at: Long, reborn: Long = 0, hp: Int = 20) =
            """{"cls":"$cls","lvl":$lvl,"xp":$xp,"hp":$hp,"maxHp":50,"mp":7,"gold":$gold,"updatedAt":$at${if (reborn > 0) ""","reborn":$reborn""" else ""}}"""
        fun check(name: String, b: String, x: String, y: String, cls: String, lvl: Int, xp: Int, goneAt: Long = 0, reborn: Long? = 3000) {
            for (sides in listOf(listOf(x, y, "devA", "devB"), listOf(y, x, "devB", "devA"))) {
                val ctx = MergeContext(sides[2], sides[3], futureCeil = 10_000L, nowPhysical = 9_880L, localToday = 20261223)
                val marks = if (goneAt > 0) """[{"id":"char","at":$goneAt}]""" else "[]"
                val mine = JsonObject(snap(sides[0]) + ("deletions" to kotlinx.serialization.json.Json.parseToJsonElement(marks)))
                val c = OptiSnapshotMerger().merge(snap(b), mine, snap(sides[1]), ctx, ConflictSink { })["char"] as JsonObject
                assertEquals(name, listOf(cls, lvl.toString(), xp.toString()), listOf((c["cls"] as JsonPrimitive).content, num(c, "lvl").toInt().toString(), num(c, "xp").toInt().toString()))
                assertEquals(name, reborn, (c["reborn"] as? JsonPrimitive)?.content?.toLong())
            }
        }
        val old = char("Mage", 42, 50, 300, 1000)
        val born = char("Bard", 1, 0, 200, 3000, 3000)
        check("a later tick elsewhere", old, born, char("Mage", 42, 57, 300, 9000), "Bard", 1, 7)
        check("all gold spent: still no new installation", old, char("Bard", 1, 0, 0, 3000, 3000), old, "Bard", 1, 0)
        check("two rebirths: the later class", old, char("Bard", 1, 0, 0, 3000, 3000), char("Ranger", 1, 0, 0, 5000, 2500), "Bard", 1, 0)
        check("reborn there, and the clock here was ahead", char("Mage", 42, 50, 300, 9000), born, char("Mage", 42, 50, 300, 9000), "Bard", 1, 0)
        check("two rebirths: the XP earned after them counts", old, char("Bard", 1, 100, 200, 3000, 3000), char("Ranger", 1, 20, 200, 5000, 3500), "Ranger", 1, 120, reborn = 3500)
        check("the same rebirth on both: its XP counts once", old, char("Bard", 1, 100, 200, 3000, 3000), char("Bard", 1, 60, 200, 5000, 3000), "Bard", 1, 100)
        check("nothing to add up", char("Mage", 42, 99999, 300, 1000), born, char("Mage", 42, 99999, 310, 9000), "Bard", 1, 0)
        check("no common base", "{}", born, char("Mage", 42, 50, 300, 9000), "Bard", 1, 0)
        check("an older version dropped the mark", born, born, char("Mage", 1, 30, 300, 9000), "Bard", 1, 30)
        check("a fresh start pushed by force still wins", born, born, char("Warrior", 1, 5, 2, 9000), "Warrior", 1, 5, goneAt = 3000, reborn = null)
    }

    @Test
    fun `an older character that is restored or pushed by force holds against the rebirth`() {
        fun state(c: String) = snap(c)
        val born = """{"cls":"Bard","lvl":1,"xp":0,"hp":50,"maxHp":50,"mp":7,"gold":200,"updatedAt":3000,"reborn":3000}"""
        val old = """{"cls":"Mage","lvl":42,"xp":50,"hp":20,"maxHp":50,"mp":7,"gold":300,"updatedAt":1000}"""
        fun reborn(s: JsonObject) = ((s["char"] as JsonObject)["reborn"] as? JsonPrimitive)?.content?.toLong()
        assertEquals(5000L, reborn(com.example.data.sync.ForcedStamper.stamp(state(old), state(born)) { 5000L }))
        val keys = listOf(com.example.data.sync.Section.CHAR)
        fun import(connected: Boolean, mode: com.example.data.sync.ImportMode) =
            reborn(com.example.data.sync.ImportStamper.stamp(state(born), state(old), keys, mode, connected) { 5000L })
        assertEquals(5000L, import(true, com.example.data.sync.ImportMode.REPLACE))
        assertEquals("not connected: decided at the next connect", null, import(false, com.example.data.sync.ImportMode.REPLACE))
        val sections = { a: String, b: String -> com.example.data.sync.ExportSections.applySectionsToState(state(a), state(b), keys, com.example.data.sync.ImportMode.MERGE) }
        assertEquals("the reborn character stays", state(born)["char"], sections(born, old)["char"])
        assertEquals("a rebirth only in the file is none", null, reborn(sections(old, born)))
    }
}
