package com.example.saga.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Merge rules on random games. Ported from the model the rules were planned with. */
class LanternModelTest {

    private val virtues = listOf("", "grit", "heart", "might", "wit")

    private fun <T> some(count: Int, one: () -> T): List<T> = List(count) { one() }

    private fun Random.story(): LanternStory {
        val walked = nextInt(4)
        return LanternStory(
            dev = "d${nextInt(3)}",
            at = nextInt(4).toLong(),
            classId = if (nextBoolean()) "Mage" else null,
            prologueWalked = nextInt(4).toLong(),
            walked = walked.toLong(),
            open = if (nextBoolean()) LanternOpen("s", "road", "${nextInt(9)}", nextBoolean()) else null,
            choices = some(walked + nextInt(3)) { LanternChoice("s", "c", 0) },
            shades = some(nextInt(3)) { LanternShade(nextInt(3) + 1L, 20, fellBy = if (nextBoolean()) "t" else null) }
                .distinctBy { it.stage },
        )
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
            story = story(),
            epoch = epoch,
            saved = nextInt(5).toLong(),
            comeback = nextInt(3).toLong() to nextInt(3).toLong(),
            days = days,
            strikes = some(8) {
                LanternRow(20260101 + nextInt(5), "t${nextInt(5)}", nextInt(4).toLong(), 1L + nextInt(6), 1L + nextInt(3))
            }.distinctBy { Triple(it.day, it.task, it.stage) },
            finds = some(3) { 20260101 + nextInt(5) to "f${nextInt(9)}" }.distinctBy { it.first },
            links = links(),
            taskLinks = links(),
            gear = some(4) { GearRow("i${nextInt(4)}", virtues[nextInt(5)], 1L + nextInt(2), nextInt(3).toLong(), nextInt(3).toLong()) }
                .distinctBy { it.item },
            hero = links(),
        ).sorted()
    }

    private fun damage(g: LanternGame) = g.strikes.filter { it.stage == g.story.walked }.sumOf { it.strikes }

    @Test
    fun syncMerge() = rounds(MergeMode.SYNC, seed = 1) { if (nextInt(4) == 0) 1L + nextInt(2) else 0L }

    /** FIRST takes the other's epoch, so the order is only free with one epoch. */
    @Test
    fun firstContactMerge() = rounds(MergeMode.FIRST, seed = 2) { 0L }

    private fun rounds(mode: MergeMode, seed: Int, epoch: Random.() -> Long) {
        val random = Random(seed)
        repeat(3000) { round ->
            val a = random.game(random.epoch())
            val b = random.game(random.epoch())
            val c = random.game(random.epoch())
            val ab = merge(a, b, mode)
            val at = "round $round"
            assertEquals("commute $at", canon(ab), canon(merge(b, a, mode)))
            assertEquals("order of three $at", canon(merge(ab, c, mode)), canon(merge(a, merge(b, c, mode), mode)))
            assertEquals("twice $at", canon(ab), canon(merge(ab, a, mode)))
            assertEquals("itself $at", canon(a), canon(merge(a, a, mode)))
            if (a.epoch == b.epoch) assertTrue("embers $at", earned(ab) >= maxOf(earned(a), earned(b)))
            for (g in listOf(a, b)) {
                if (g.epoch == ab.epoch && canonStory(g.story) == canonStory(ab.story)) {
                    assertTrue("strikes $at", damage(ab) >= damage(g))
                }
            }
        }
    }

    @Test
    fun `rebirths merge the same in any order`() {
        val random = Random(3)
        val classes = listOf("Warrior", "Mage", "Ranger", "Bard")
        fun game(at: Long): LanternGame {
            val g = random.game(0)
            val cls = classes[random.nextInt(4)]
            val reborn = if (random.nextBoolean()) random.nextInt(4).toLong() to cls else null
            return g.copy(story = g.story.copy(at = at, classId = cls, reborn = reborn))
        }
        for (mode in listOf(MergeMode.SYNC, MergeMode.FIRST)) repeat(1000) { round ->
            val (a, b, c) = listOf(game(1), game(2), game(3))
            val ab = merge(a, b, mode)
            assertEquals("commute $round", canon(ab), canon(merge(b, a, mode)))
            assertEquals("order of three $round", canon(merge(ab, c, mode)), canon(merge(a, merge(b, c, mode), mode)))
            val last = listOfNotNull(a.story.reborn, b.story.reborn).maxWithOrNull(compareBy({ it.first }, { it.second }))
            if (last != null) assertEquals("class $round", last.second, ab.story.classId)
        }
    }

    @Test
    fun `the story takes only a later rebirth`() {
        val game = Random(4).game(0).let { it.copy(story = it.story.copy(classId = "Mage")) }
        val once = rebirth(game, "Bard", 500)
        assertEquals("known already", once, rebirth(once, "Mage", 500))
        val twice = rebirth(once, "Mage", 501)
        assertEquals(500L to "Bard", once.story.reborn)
        assertEquals(501L to "Mage", twice.story.reborn)
        assertEquals("Mage", twice.story.classId)
        assertEquals("the rest stays", game, twice.copy(story = twice.story.copy(reborn = null)))
        val fresh = game.copy(story = game.story.copy(classId = null))
        assertEquals("no class yet: chosen at the end of the prologue", fresh, rebirth(fresh, "Bard", 500))
    }
}
