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
        assertEquals((1..12).toList(), book.stages.map { it.number })
        book.stages.forEach { assertEquals("stage ${it.number}", 4, it.scenes.size) }
        assertEquals(4, book.classes.size)
    }

    @Test
    fun everyPictureExists() {
        val drawables = File("src/main/res/drawable-nodpi").list()!!.map { it.substringBeforeLast('.') }.toSet()
        val wanted = book.scenes.mapNotNull { it.picture } + book.items.mapNotNull { it.picture } +
            book.memories.mapNotNull { it.picture } + book.finds.mapNotNull { it.picture } + book.stages.mapNotNull { it.opening } +
            book.shades.mapNotNull { it.fallPicture } + book.progress.map { it.picture } + listOfNotNull(book.finder?.picture)
        assertEquals(emptyList<String>(), wanted.filter { it !in drawables })
    }

    /** Kept for the journal alone, so nothing asks for them later on the road. */
    private val journalOnly = setOf("INN", "RIVAL", "LASTLAMP", "TREAT", "BREATH")

    @Test
    fun everyMemoryIsSetAndUsedLater() {
        val order = book.prologue + book.road.flatMap { listOfNotNull(it, book.scene(it)?.otherwise) }
        book.memories.forEach { memory ->
            val set = order.indexOfFirst { id ->
                book.scene(id)!!.choices.any { c -> c.all().any { memory.id in it.memories } }
            }
            val used = order.indexOfLast { id ->
                val scene = book.scene(id)!!
                scene.requires?.memory == memory.id || scene.choices.any { it.requires?.memory == memory.id } ||
                    scene.also.any { it.requires.memory == memory.id || it.requires.notMemory == memory.id }
            }
            assertTrue("${memory.id} is never set", set >= 0)
            if (memory.id in journalOnly) assertTrue("${memory.id} is used, so it is no longer an exception", used < 0)
            else assertTrue("${memory.id} is not used after it is set", used > set)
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
        val texts = listOfNotNull(book.finder?.line) + book.scenes.flatMap { s ->
            listOf(s.title, s.text) + s.also.map { it.text } + s.choices.flatMap { c ->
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

    /** Of the new stages; s3_later and s5_rope of the old ones have only rolls that are open to all. */
    @Test
    fun aRollHasAFreeChoiceBesideIt() {
        val bare = book.stages.filter { it.number >= 6 }.flatMap { it.scenes }.flatMap { id -> listOfNotNull(id, book.scene(id)!!.otherwise) }
            .map { book.scene(it)!! }
            .filter { s -> s.choices.any { it.roll != null } && s.choices.none { it.roll == null && it.requires == null } }
        assertEquals(emptyList<String>(), bare.map { it.id })
    }

    @Test
    fun noChoiceAddsAParagraphToItsOwnScene() {
        val wrong = book.scenes.filter { s ->
            val gained = s.choices.flatMap { it.all() }.let { all -> all.flatMap { it.memories } + all.flatMap { it.items } }
            s.also.any { it.requires.memory in gained || it.requires.notMemory in gained || it.requires.item in gained }
        }
        assertEquals(emptyList<String>(), wrong.map { it.id })
    }

    @Test
    fun theNewFieldsPointAtSomethingThatIsThere() {
        val keys = book.scenes.flatMap { it.inputs }.map { it.key }.toSet()
        assertEquals(listOf("wardThen"), book.stages.mapNotNull { it.ward })
        assertTrue(book.stages.all { it.ward == null || it.ward in keys })
        assertTrue(book.stages.all { (it.opening == null) == it.openingAlt.isNullOrBlank() })
        assertTrue(book.shades.all { it.fallPicture != null && !it.fallPictureAlt.isNullOrBlank() })
        assertEquals(emptyList<String?>(), book.scenes.mapNotNull { it.show }.filter { it !in setOf(Scene.ITEMS, Scene.HELPERS, Scene.CHRONICLE) })
        assertEquals(
            emptyList<String?>(),
            book.scenes.flatMap { it.inputs }.mapNotNull { it.pick }.filter { it !in setOf(NameInput.HABITS, NameInput.REWARDS) },
        )
        assertEquals(0, book.progress.first().at)
        assertEquals(book.progress.map { it.at }.distinct().sorted(), book.progress.map { it.at })
        val memories = book.memories.map { it.id }.toSet()
        assertTrue(book.finder!!.memory in memories)
        assertTrue(book.scenes.flatMap { it.also }.all { it.requires.memory == null || it.requires.memory in memories })
        for (title in book.titles) assertTrue(title.title, book.scene(title.scene)!!.choices.any { it.id == title.choice })
        val last = book.scene(book.titles.first().scene)!!
        assertEquals("every end has a title", last.choices.map { it.id }.toSet(), book.titles.filter { it.scene == last.id }.map { it.choice }.toSet())
        val kept = book.kept.flatMap { it.words }
        assertTrue(kept.isNotEmpty() && kept.all { it in keys } && kept.size == kept.toSet().size)
    }

    /** The texts of the new fields have their keys and are laid over in Slovak. */
    @Test
    fun theNewTextsAreTranslated() {
        val slovak = PackLang.checked(StrictJson.parse(File("src/main/assets/saga/sk/text.json").readBytes()), book, null)!!
        val shown = PackLang.lay(book, slovak)
        fun texts(b: SagaBook): Map<String, String?> =
            b.stages.associate { "stages/${it.number}/openingAlt" to it.openingAlt } +
                b.scenes.flatMap { s -> s.also.mapIndexed { i, a -> "scenes/${s.id}/also/$i/text" to a.text } } +
                b.shades.associate { "shades/${it.stage}/fallPictureAlt" to it.fallPictureAlt } +
                b.progress.mapIndexed { i, p -> "progress/$i/pictureAlt" to p.pictureAlt } +
                mapOf("finder/pictureAlt" to b.finder!!.pictureAlt, "finder/line" to b.finder!!.line) +
                b.titles.mapIndexed { i, t -> "titles/$i/title" to t.title } +
                b.kept.mapIndexed { i, k -> "kept/$i/label" to k.label }
        val english = texts(book).filterValues { it != null }
        val keys = PackLang.english(book)
        for ((key, text) in english) {
            assertEquals(key, text, keys[key]?.first)
            assertEquals(key, slovak[key], texts(shown)[key])
        }
        assertEquals("only texts differ", book.scenes.map { s -> s.also.map { it.requires } }, shown.scenes.map { s -> s.also.map { it.requires } })
        val max = keys.mapValues { it.value.second }
        assertEquals(
            listOf(300, 600, 300, 300, 300, 300, 80, 80),
            listOf("stages/6/openingAlt", "scenes/s12_return/also/0/text", "shades/6/fallPictureAlt", "progress/0/pictureAlt", "finder/pictureAlt", "finder/line", "titles/0/title", "kept/0/label").map { max[it] },
        )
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
