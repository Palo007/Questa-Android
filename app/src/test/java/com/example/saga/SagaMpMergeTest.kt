package com.example.saga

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
 * Why the class skill is free in phase 1. The existing merge (which the game does not change) keeps
 * spent MP spent, but after an old watermark it takes off more than was spent: see the last test.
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

    /**
     * Existing merge behaviour, documented: with an absorption watermark (`abs`) above the base mp,
     * a two-sided merge takes off more than was spent: 10 of 20 were spent, and nothing is left.
     */
    @Test
    fun `an old watermark takes more mp than was spent`() {
        val abs = """"abs":{"devA":{"ua":50,"xp":0,"gold":0,"mp":30},"devB":{"ua":50,"xp":0,"gold":0,"mp":30}}"""
        val b = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":20,"updatedAt":100,$abs}"""
        val mine = """{"id":1,"lvl":2,"xp":5,"gold":20,"mp":10,"updatedAt":200,$abs}"""
        val other = """{"id":1,"lvl":2,"xp":15,"gold":22,"mp":20,"updatedAt":300,$abs}"""
        assertEquals(listOf(0.0, 0.0), mergedMp(b, mine, other))
    }
}
