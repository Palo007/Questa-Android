package com.example.saga.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Merge rules on random games. Ported from the model the rules were planned with. */
class LanternModelTest {

    private val virtues = listOf("", "grit", "heart", "might", "wit")
    private val classes = listOf("", "Warrior", "Mage", "Ranger", "Bard")

    private fun <T> some(count: Int, one: () -> T): List<T> = List(count) { one() }

    private fun Random.story(gen: Long, epoch: Long): LanternStory {
        val walked = nextInt(4)
        return LanternStory(
            epoch = epoch,
            run = gen * RUNS_PER_GEN + nextInt(2),
            content = 1,
            at = nextInt(4).toLong(),
            dev = "d${nextInt(3)}",
            prologueWalked = nextInt(4).toLong(),
            walked = walked.toLong(),
            spent = nextInt(3).toLong(),
            open = if (nextBoolean()) LanternOpen("s", "road", "${nextInt(9)}", nextBoolean()) else null,
            choices = some(walked + nextInt(3)) { LanternChoice("s", "c", 0) },
            shades = some(nextInt(3)) { LanternShade(nextInt(3) + 1L, 20, fellBy = if (nextBoolean()) "t" else null) }
                .distinctBy { it.stage },
        )
    }

    private fun Random.pack(id: String, epoch: Long): LanternPack {
        val gen = nextInt(5) / 4L
        return LanternPack(
            id = id,
            gen = gen,
            burnt = nextInt(3).toLong(),
            on = nextBoolean(),
            onAt = nextInt(4).toLong(),
            name = LanternName(nextInt(3).toLong(), "T${nextInt(2)}"),
            gear = some(4) { GearRow("i${nextInt(4)}", virtues[nextInt(5)], 1L + nextInt(2), nextInt(3).toLong(), nextInt(3).toLong()) }
                .distinctBy { it.item },
            finds = some(3) { 20260101 + nextInt(5) to "f${nextInt(9)}" }.distinctBy { it.first },
            story = if (nextInt(6) == 0) null else story(gen, epoch),
        )
    }

    private fun Random.hit(): LanternHit {
        val pack = if (nextBoolean()) LANTERN_ROAD else "moss"
        return LanternHit(1L + nextInt(6), ref(pack, nextInt(4).toLong()), nextInt(3) - 1L)
    }

    private fun Random.links() = some(3) { LanternLink("g${nextInt(4)}", virtues[nextInt(5)], nextInt(5).toLong()) }
        .distinctBy { it.key }

    private fun Random.game(epoch: Long): LanternGame {
        val start = 20260101 + nextInt(4)
        val days = (start until start + 5).mapNotNull { day ->
            val tasks = some(nextInt(10)) { "t${nextInt(9)}" to virtues[nextInt(5)] }.distinctBy { it.first }
            if (tasks.isEmpty()) null else LanternDay(day, nextInt(4) == 0, tasks)
        }
        return LanternGame(
            gameId = "g",
            zone = if (nextBoolean()) "Europe/Bratislava" else "Asia/Tokyo",
            startDay = start,
            strikeFrom = nextInt(5).toLong(),
            packs = listOf(LANTERN_ROAD, "moss", "fen").filter { nextInt(4) > 0 }.map { pack(it, epoch) },
            epoch = epoch,
            saved = nextInt(5).toLong(),
            comeback = nextInt(3).toLong() to nextInt(3).toLong(),
            days = days,
            heroClass = LanternClass(classes[nextInt(5)], nextInt(3).toLong(), nextInt(4).toLong()),
            active = LanternActive(listOf("", LANTERN_ROAD, "moss")[nextInt(3)], nextInt(3).toLong()),
            strikes = some(8) { LanternRow(20260101 + nextInt(5), "t${nextInt(5)}", some(nextInt(4)) { hit() }) }
                .distinctBy { it.day to it.task },
            links = links(),
            taskLinks = links(),
            hero = links(),
        ).sorted()
    }

    /** FIRST is a single act: only the order of the two is free. The other's epoch and gameId are taken. */
    @Test
    fun firstContactMerge() {
        val random = Random(2)
        repeat(3000) { round ->
            val a = random.game(0)
            val b = random.game(0).copy(gameId = if (round % 2 == 0) "g" else "h")
            val swapped = merge(b, a, MergeMode.FIRST).copy(gameId = b.gameId)
            assertEquals("commute round $round", canon(merge(a, b, MergeMode.FIRST)), canon(swapped))
        }
    }

    @Test
    fun syncMerge() {
        val mode = MergeMode.SYNC
        val random = Random(1)
        fun epoch() = if (random.nextInt(4) == 0) 1L + random.nextInt(2) else 0L
        repeat(3000) { round ->
            val a = random.game(epoch())
            val b = random.game(epoch())
            val c = random.game(epoch())
            val ab = merge(a, b, mode)
            val at = "round $round"
            assertEquals("commute $at", canon(ab), canon(merge(b, a, mode)))
            assertEquals("order of three $at", canon(merge(ab, c, mode)), canon(merge(a, merge(b, c, mode), mode)))
            assertEquals("twice $at", canon(ab), canon(merge(ab, a, mode)))
            assertEquals("itself $at", canon(a), canon(merge(a, a, mode)))
            if (a.epoch == b.epoch) assertTrue("embers $at", earned(ab) >= maxOf(earned(a), earned(b)))
            if (a.epoch == b.epoch) checkHits(at, a, ab)
            assertEquals("parse $at", canon(ab), canon((parseLantern(canon(ab)) as LanternParse.Ok).game))
        }
    }

    /** Every tap stays covered and strikes at least as hard, in whichever story. */
    private fun checkHits(at: String, before: LanternGame, merged: LanternGame) {
        for (row in before.strikes) {
            val hits = merged.strikes.first { it.day == row.day && it.task == row.task }.hits
            row.hits.forEachIndexed { i, hit -> assertTrue("tap $at", hits[i].strikes >= hit.strikes) }
        }
    }

    @Test
    fun `the game takes only a later rebirth`() {
        val game = Random(4).game(0).copy(heroClass = LanternClass("Mage", 0, 3))
        val once = rebirth(game, "Bard", 500)
        assertEquals(LanternClass("Bard", 500, 0), once.heroClass)
        assertEquals("known already", once, rebirth(once, "Mage", 500))
        val twice = rebirth(once, "Mage", 501)
        assertEquals(LanternClass("Mage", 501, 0), twice.heroClass)
        assertEquals("the rest stays", game, twice.copy(heroClass = game.heroClass))
        val fresh = game.copy(heroClass = LanternClass())
        assertEquals("no class yet: chosen at the end of the prologue", fresh, rebirth(fresh, "Bard", 500))
    }

    @Test
    fun `the later rebirth wins a merge`() {
        val game = Random(5).game(0)
        val early = game.copy(heroClass = LanternClass("Warrior", 1, 9))
        val late = game.copy(heroClass = LanternClass("Bard", 2, 0))
        for (mode in MergeMode.entries) {
            assertEquals(late.heroClass, merge(early, late, mode).heroClass)
            assertEquals(late.heroClass, merge(late, early, mode).heroClass)
        }
    }
}
