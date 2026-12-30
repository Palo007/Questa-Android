package com.example.saga

import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.EXPORT_DAMAGED
import com.example.saga.ui.SagaWords
import com.example.saga.ui.ScreenText
import com.example.saga.ui.STEP_FAILED
import com.example.saga.ui.StoryState
import com.example.saga.ui.StoryStep
import com.example.saga.ui.targetWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The wording of the story screens and `lantern-ui/sk.json`. */
class ScreenTextTest {
    private val texts = ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText())
    private val src = "src/main/java/com/example/saga"

    /** SagaSettings stays English: its `say` is a toast. */
    private val sources: List<File> =
        File("$src/ui").listFiles { f -> f.extension == "kt" && f.name != "SagaSettings.kt" }!!.toList() + File("$src/SagaRepository.kt")

    @Test fun `every text given to the helper is a key`() {
        val found = sources.flatMap { file -> keysIn(file.readText()).map { it to file.name } }
        assertTrue("the scan found only ${found.size} texts", found.size > 80)
        assertEquals(emptyList<Pair<String, String>>(), found.filter { it.first !in texts }.distinct())
    }

    @Test fun `every label that is translated when drawn is a key`() {
        val labels = Virtue.entries.map { it.label } + Tier.entries.map { it.label } + StrikeNote.entries.map { it.label } +
            listOf(7, 9, 11, 13).map { targetWord(it)!! } +
            StoryStep.entries.flatMap { listOf(it.label, it.means) } + StoryState.entries.map { it.line } +
            SagaContent.CLASSES.flatMap { listOf(it.line, it.fit, it.skill) } +
            listOf(STEP_FAILED, EXPORT_DAMAGED, "Warrior", "Mage", "Ranger", "Bard", "habit", "daily", "None", "opponent", "road")
        val gear = File("$src/ui/SagaGear.kt").readText()
        val looks = Regex("""(?:SLOT|LOOK)_LABELS = mapOf\((.*)\)""").findAll(gear)
            .flatMap { line -> Regex("""to "([^"]*)"""").findAll(line.groupValues[1]).map { it.groupValues[1] } }.toList()
        assertEquals(8, looks.size)
        assertEquals(emptyList<String>(), (labels + looks).filter { it.isNotEmpty() && it !in texts })
    }

    @Test fun `translations name the same values as their keys and have their forms`() {
        val names = { text: String ->
            Regex("""\{([^{}]+)\}""").findAll(text).map { it.groupValues[1] }
                .filterNot { Regex("(an )?(opponent|road)s?", RegexOption.IGNORE_CASE).matches(it) }.toSet()
        }
        val wrong = texts.filter { (key, forms) -> forms.values.any { names(it) != names(key) } }.keys
        assertEquals(emptySet<String>(), wrong)
        val incomplete = texts.filter { (_, forms) -> forms.keys != setOf("other") && forms.keys != setOf("one", "few", "other") }.keys
        assertEquals(emptySet<String>(), incomplete)
    }

    private val road = ScreenText("sk", texts)

    private fun ScreenText.sparks(n: Int) = n("{n} spark", "{n} sparks", n)

    private fun ScreenText.next(n: Int) = n("Next spark: {n} more task.", "Next spark: {n} more tasks.", n)

    private val guarded = "{An opponent} stands in the way. Your tasks wear it down."

    @Test fun `the Lantern Road in Slovak`() {
        assertEquals(listOf("1 iskra", "2 iskry", "5 iskier"), listOf(1, 2, 5).map { road.sparks(it) })
        assertEquals("Cesta pokračuje", road("The {road} goes on"))
        assertEquals("Ďalšia iskra: ešte 2 úlohy.", road.next(2))
        assertEquals("Nobody has this sentence.", road("Nobody has this sentence."))
    }

    private val moss = mapOf("ember" to "spore", "opponent" to "owl", "road" to "stair")

    private fun mossInfo() = PackInfo(
        PackLabel("moss", 1, 1, "The Moss Stair", "A short climb.", "Ann", "CC0", 7, "art/cover.webp", files = emptyList()),
        null,
        "",
        0,
        mapOf("sk" to mapOf(
            "manifest/words/ember/one" to "spóra", "manifest/words/ember/few" to "spóry", "manifest/words/ember/other" to "spór",
            "manifest/words/opponent/one" to "sova", "manifest/words/opponent/other" to "sov",
        )),
    )

    @Test fun `a story with Slovak forms of its words`() {
        val say = road.of(SagaWords.of("moss", moss, mossInfo()))
        assertEquals(listOf("1 iskra", "2 iskry", "5 iskier"), listOf(1, 2, 5).map { say.sparks(it) })
        assertEquals("Ďalšia iskra: ešte 2 úlohy.", say.next(2))
        assertEquals("Cesta ešte nie je voľná (sova). Pomôže plnenie úloh.", say(guarded))
    }

    @Test fun `a story with only English words`() {
        val say = road.of(SagaWords.of("moss", moss))
        assertEquals("2 iskry", say.sparks(2))
        assertEquals("Cesta ešte nie je voľná (owl). Pomôže plnenie úloh.", say(guarded))
        assertEquals("Ďalšia iskra: ešte 2 úlohy.", say.next(2))
    }

    @Test fun `a story with the default words`() {
        val say = road.of(SagaWords.of("moss", emptyMap()))
        assertEquals("2 iskry", say.sparks(2))
        assertEquals("Ďalšia iskra: ešte 2 úlohy.", say.next(2))
        assertEquals("Cesta ešte nie je voľná (súper). Pomôže plnenie úloh.", say(guarded))
    }

    @Test fun `the same calls in English`() {
        val say = ScreenText.ENGLISH.of(SagaWords.of(LANTERN_ROAD, moss))
        assertEquals(listOf("1 spark", "2 sparks", "5 sparks"), listOf(1, 2, 5).map { say.sparks(it) })
        assertEquals("The road goes on", say("The {road} goes on"))
        assertEquals("Next spark: 1 more task.", say.next(1))
        assertEquals("Next spark: 2 more tasks.", say.next(2))
        assertEquals("A Shade stands in the way. Your tasks wear it down.", say(guarded))

        val story = say.of(SagaWords.of("moss", moss))
        assertEquals(listOf("1 spark", "2 sparks"), listOf(1, 2).map { story.sparks(it) })
        assertEquals("An owl stands in the way. Your tasks wear it down.", story(guarded))
        assertEquals("a Shade", say("{an opponent}"))
        assertEquals("an owl", story("{an opponent}"))
    }

    /** A token of Kotlin source: a string literal with its value, or a name or sign. */
    private data class Token(val text: String, val literal: Boolean = false)

    private fun tokens(code: String): List<Token> {
        // Comments and characters are matched so that quotes in them start no string.
        val pattern = Regex("""//[^\n]*|/\*[\s\S]*?\*/|'(?:\\.|[^'\\])+'|"((?:\\.|\$\{(?:[^{}"]|"[^"]*")*\}|[^"\\])*)"|\w+|\S""")
        return pattern.findAll(code).mapNotNull { m ->
            val string = m.groups[1]
            when {
                string != null -> Token(string.value.replace("\\\"", "\"").replace("\\n", "\n"), literal = true)
                m.value.startsWith("//") || m.value.startsWith("/*") || m.value.startsWith("'") -> null
                else -> Token(m.value)
            }
        }.toList()
    }

    /** The literals of `say(..)`, `.styled(..)` and, the second argument, of `.n(one, other, ..)`. */
    private fun keysIn(code: String): List<String> {
        val all = tokens(code)
        val keys = mutableListOf<String>()
        for (i in 1 until all.size - 1) {
            val name = all[i].text
            val dotted = all[i - 1].text == "."
            val called = (name == "say" && all[i - 1].text != "fun") || (dotted && (name == "styled" || name == "n"))
            if (all[i].literal || all[i + 1].text != "(" || !called) continue
            val arguments = mutableListOf(mutableListOf<Token>())
            var depth = 0
            for (token in all.subList(i + 2, all.size)) {
                val sign = if (token.literal) "" else token.text
                if (sign in listOf("(", "[", "{")) depth++
                if (sign in listOf(")", "]", "}")) depth--
                if (depth < 0) break
                if (depth == 0 && sign == ",") arguments.add(mutableListOf()) else arguments.last().add(token)
            }
            val argument = arguments.getOrNull(if (name == "n") 1 else 0).orEmpty()
            // Literals joined with + are one text; an if or ?: gives several.
            var text: String? = null
            var joined = false
            for (token in argument) {
                when {
                    token.literal && joined -> text += token.text
                    token.literal -> {
                        text?.let { keys.add(it) }
                        text = token.text
                    }
                }
                joined = !token.literal && token.text == "+" && text != null
            }
            text?.let { keys.add(it) }
        }
        return keys
    }
}
