package com.example.saga

import com.example.saga.packs.PackLang
import com.example.saga.packs.StrictJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Walks the shipped story: no dead ends, nothing missing, and the writing limits of the plan. */
class SagaContentTest {
    private val book: SagaBook = SagaContent.load(
        File("src/main/assets/${SagaContent.DIR}").listFiles { f -> f.extension == "json" }!!
            .sortedBy { it.name }
            .map { it.readText() },
    )
    private val words: Map<String, String> =
        book.scenes.flatMap { it.inputs }.associate { it.key to it.default }

    private fun Choice.all() = listOfNotNull(result, triumph, cost, setback)
    private fun wordCount(text: String) = text.trim().split(Regex("\\s+")).size

    /** A damaged or incomplete file would be left out by the app without a word, so it must not get released. */
    @Test
    fun everyTranslationIsComplete() {
        File("src/main/assets/${SagaContent.ROOT}").listFiles()!!
            .filter { PackLang.isFile("${it.name}/text.json") && File(it, "text.json").exists() }
            .forEach {
                val tree = StrictJson.parse(File(it, "text.json").readBytes())
                assertNotNull("${it.name}/text.json", PackLang.checked(tree, book, null))
            }
    }

    @Test
    fun aTranslationNeedsEveryTextAndHasNoManifest() {
        fun checked(texts: Map<String, String>) = PackLang.checked(
            JsonObject(mapOf("v" to JsonPrimitive(1), "texts" to JsonObject(texts.mapValues { JsonPrimitive(it.value) }))),
            book,
            null,
        )
        val english = PackLang.english(book).mapValues { it.value.first }
        assertNotNull(checked(english))
        assertNull(checked(english - english.keys.first()))
        assertNull(checked(english + ("manifest/title" to "Road")))
        assertEquals(book, PackLang.lay(book, english))
    }

    @Test
    fun theBookIsSound() {
        assertEquals(emptyList<String>(), SagaContent.validate(book))
    }

    @Test
    fun theBookHasThePlannedShape() {
        assertEquals(3, book.prologue.size)
        assertEquals(listOf(1, 2, 3, 4, 5), book.stages.map { it.number })
        book.stages.forEach { assertEquals("stage ${it.number}", 4, it.scenes.size) }
        assertEquals(4, book.classes.size)
    }

    @Test
    fun everyPictureExists() {
        val drawables = File("src/main/res/drawable-nodpi").list()!!.map { it.substringBeforeLast('.') }.toSet()
        val wanted = book.scenes.mapNotNull { it.picture } + book.items.mapNotNull { it.picture }
        assertEquals(emptyList<String>(), wanted.filter { it !in drawables })
    }

    @Test
    fun everyMemoryIsSetAndUsedLater() {
        val order = book.prologue + book.road.flatMap { listOfNotNull(it, book.scene(it)?.otherwise) }
        book.memories.forEach { memory ->
            val set = order.indexOfFirst { id ->
                book.scene(id)!!.choices.any { c -> c.all().any { memory.id in it.memories } }
            }
            val used = order.indexOfLast { id ->
                val scene = book.scene(id)!!
                scene.requires?.memory == memory.id || scene.choices.any { it.requires?.memory == memory.id }
            }
            assertTrue("${memory.id} is never set", set >= 0)
            assertTrue("${memory.id} is not used after it is set", used > set)
        }
    }

    @Test
    fun everyClassHasALockedChoiceOfItsOwn() {
        val locked = book.scenes.flatMap { it.choices }.mapNotNull { it.requires?.cls }
        assertEquals(book.classes.map { it.id }.toSet(), locked.toSet())
        assertTrue(locked.size >= 4)
    }

    @Test
    fun textsKeepTheirLength() {
        val wrong = mutableListOf<String>()
        book.scenes.forEach { scene ->
            if (wordCount(scene.text) !in 45..90) wrong += "${scene.id}: ${wordCount(scene.text)} words"
            if (scene.id != book.roadGoesOn && scene.choices.size < 2) wrong += "${scene.id}: one choice"
            scene.choices.forEach { c ->
                c.all().forEach {
                    if (wordCount(it.text) !in 20..45) wrong += "${scene.id}/${c.id}: ${wordCount(it.text)} words"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun noPlaceholderIsLeftUnfilled() {
        val texts = book.scenes.flatMap { s ->
            listOf(s.title, s.text) + s.choices.flatMap { c ->
                listOfNotNull(c.text, c.lockedHint) + c.all().map { it.text }
            }
        }
        assertEquals(emptyList<String>(), texts.map { SagaContent.fill(it, words) }.filter { '{' in it || '}' in it })
    }

    /** Every class, every choice it can take, with every combination of memories and items that can result. */
    @Test
    fun everyPathReachesTheEndOfTheRoad() {
        book.classes.forEach { info ->
            val virtues = SagaEngine.virtues(Virtue.of(info.virtue), emptyMap())
            var states = setOf(emptySet<String>() to emptySet<String>())
            (book.prologue + book.road).forEach { id ->
                states = states.flatMapTo(HashSet()) { (memories, items) ->
                    val hero = HeroFacts(info.id, virtues, memories, items)
                    val scene = SagaEngine.resolve(book, id, hero)
                    assertNotNull("${info.id} cannot pass $id with $memories $items", scene)
                    val open = scene!!.choices.filter { SagaEngine.meets(it.requires, hero) }
                    assertTrue("${info.id} is stuck at ${scene.id}", open.isNotEmpty())
                    open.flatMap { c ->
                        c.all().map { (memories + it.memories) to (items + it.items) }
                    }
                }
            }
        }
    }

    @Test
    fun theExtraPagesCanAlwaysBeLeft() {
        listOf(book.comeback, book.welcomeBack).forEach { id ->
            assertTrue(id, book.scene(id)!!.choices.any { it.requires == null })
        }
    }

    @Test
    fun everyStageHasAShadeWithAPicture() {
        assertEquals(book.stages.map { it.number }, book.shades.map { it.stage })
        val drawables = File("src/main/res/drawable-nodpi").list()!!.map { it.substringBeforeLast('.') }.toSet()
        book.shades.forEach { s ->
            assertTrue(s.name, s.picture in drawables)
            assertTrue(s.name, "{task}" in s.falls && "{task}" !in s.arrives)
            assertTrue(s.name, wordCount(s.arrives) in 35..60 && wordCount(s.falls) in 30..60)
            val filled = listOf(s.name, s.arrives, s.falls.replace("{task}", "x")).map { SagaContent.fill(it, words) }
            assertTrue(s.name, filled.none { '{' in it || '}' in it })
        }
    }

    @Test
    fun thereAreThirtyFindsAndNoneNeedsAWord() {
        assertEquals(30, book.finds.size)
        assertEquals(30, book.finds.map { it.text }.toSet().size)
        assertTrue(book.finds.none { '{' in it.text })
    }
}
