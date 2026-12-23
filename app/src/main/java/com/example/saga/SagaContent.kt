package com.example.saga

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The Lantern Road story, as read from `assets/saga/<language>/` (json files). Text lives only in
 * those files, so another language is another folder. Pure Kotlin: the caller reads the files.
 */

/** Conditions on a choice or a scene. Every set field must hold. */
@Serializable
data class Condition(
    val cls: String? = null,
    val memory: String? = null,
    val notMemory: String? = null,
    val item: String? = null,
    val virtue: String? = null,
    val min: Int = 0,
)

@Serializable
data class Outcome(
    val text: String,
    val memories: List<String> = emptyList(),
    val items: List<String> = emptyList(),
)

@Serializable
data class Roll(val virtue: String, val target: Int)

/** A choice has either [result] (no dice) or [roll] with all three outcomes. */
@Serializable
data class Choice(
    val id: String,
    val text: String,
    val requires: Condition? = null,
    /** Shown on a locked choice: what kind of thing it needs. */
    val lockedHint: String? = null,
    val roll: Roll? = null,
    val result: Outcome? = null,
    val triumph: Outcome? = null,
    val cost: Outcome? = null,
    val setback: Outcome? = null,
    /** Prologue only: the class this answer speaks for. */
    val leans: String? = null,
) {
    fun outcomes(): List<Outcome> = listOfNotNull(result, triumph, cost, setback)
}

/** A line the user writes. [key] is used in the text as `{key}`. */
@Serializable
data class NameInput(val key: String, val prompt: String, val default: String, val maxLength: Int = 40)

@Serializable
data class Scene(
    val id: String,
    val title: String,
    val text: String,
    /** Drawable resource name, without folder or extension. */
    val picture: String? = null,
    val pictureAlt: String? = null,
    val inputs: List<NameInput> = emptyList(),
    /** When not met, the scene [otherwise] is played in this one's place. */
    val requires: Condition? = null,
    val otherwise: String? = null,
    val choices: List<Choice>,
)

@Serializable
data class Stage(val number: Int, val title: String, val scenes: List<String>)

@Serializable
data class ClassInfo(
    val id: String,
    val virtue: String,
    val line: String,
    val fit: String,
    val skill: String,
)

@Serializable
data class Item(val id: String, val name: String, val text: String, val picture: String? = null)

@Serializable
data class MemoryInfo(val id: String, val line: String)

/** The Shade of a stage. [falls] may use `{task}`: the task that landed the last strike. */
@Serializable
data class ShadeInfo(
    val stage: Int,
    val name: String,
    val picture: String? = null,
    val pictureAlt: String? = null,
    val arrives: String,
    val falls: String,
)

@Serializable
data class FindInfo(val id: String, val text: String)

@Serializable
data class SagaBook(
    val title: String = "",
    /** Prologue scene ids, in order. The class choice follows the last one. */
    val prologue: List<String> = emptyList(),
    val stages: List<Stage> = emptyList(),
    val comeback: String = "",
    val welcomeBack: String = "",
    val roadGoesOn: String = "",
    val classes: List<ClassInfo> = emptyList(),
    val items: List<Item> = emptyList(),
    /** One line per memory, for the chronicle. */
    val memories: List<MemoryInfo> = emptyList(),
    val scenes: List<Scene> = emptyList(),
    val shades: List<ShadeInfo> = emptyList(),
    val finds: List<FindInfo> = emptyList(),
) {
    private val byId: Map<String, Scene> by lazy { scenes.associateBy { it.id } }

    /** The story scenes in play order (without prologue and extras). */
    val road: List<String> by lazy { stages.flatMap { it.scenes } }

    fun scene(id: String): Scene? = byId[id]

    fun classInfo(id: String?): ClassInfo? = classes.firstOrNull { it.id == id }

    fun shade(stage: Int): ShadeInfo? = shades.firstOrNull { it.stage == stage }

    fun item(id: String): Item? = items.firstOrNull { it.id == id }

    fun memoryLine(id: String): String? = memories.firstOrNull { it.id == id }?.line

    /** The stage holding scene [id] (also when [id] stands in for a road scene), or null. */
    fun stageOf(id: String): Stage? = stages.firstOrNull { st ->
        id in st.scenes || st.scenes.any { scene(it)?.otherwise == id }
    }
}

object SagaContent {
    /** The folder under `assets/`. */
    const val DIR = "saga/en"

    private val json = Json { ignoreUnknownKeys = false }

    fun parsePart(text: String): SagaBook = json.decodeFromString(SagaBook.serializer(), text)

    /** Joins the parts of a book: lists are appended, single values come from the part that sets them. */
    fun merge(parts: List<SagaBook>): SagaBook = SagaBook(
        title = parts.firstNotNullOfOrNull { it.title.ifEmpty { null } }.orEmpty(),
        prologue = parts.flatMap { it.prologue },
        stages = parts.flatMap { it.stages }.sortedBy { it.number },
        comeback = parts.firstNotNullOfOrNull { it.comeback.ifEmpty { null } }.orEmpty(),
        welcomeBack = parts.firstNotNullOfOrNull { it.welcomeBack.ifEmpty { null } }.orEmpty(),
        roadGoesOn = parts.firstNotNullOfOrNull { it.roadGoesOn.ifEmpty { null } }.orEmpty(),
        classes = parts.flatMap { it.classes },
        items = parts.flatMap { it.items },
        memories = parts.flatMap { it.memories },
        scenes = parts.flatMap { it.scenes },
        shades = parts.flatMap { it.shades },
        finds = parts.flatMap { it.finds },
    )

    /** [files] = file contents, any order. */
    fun load(files: List<String>): SagaBook = merge(files.map(::parsePart))

    /** `{nemesis}` and friends replaced by the user's words. */
    fun fill(text: String, words: Map<String, String>): String =
        words.entries.fold(text) { acc, (k, v) -> acc.replace("{$k}", v) }

    /** Problems that would break play. Empty = the book can be played. */
    fun validate(book: SagaBook): List<String> {
        val errors = mutableListOf<String>()
        fun check(ok: Boolean, message: () -> String) { if (!ok) errors += message() }

        val ids = book.scenes.map { it.id }
        check(ids.size == ids.toSet().size) { "duplicate scene ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}" }
        val referenced = book.prologue + book.road + listOf(book.comeback, book.welcomeBack, book.roadGoesOn) +
            book.scenes.mapNotNull { it.otherwise }
        referenced.forEach { check(book.scene(it) != null) { "missing scene '$it'" } }
        (ids.toSet() - referenced.toSet()).forEach { errors += "scene '$it' is never played" }

        val classIds = book.classes.map { it.id }.toSet()
        val itemIds = book.items.map { it.id }.toSet()
        fun checkCondition(where: String, c: Condition?) {
            if (c == null) return
            c.cls?.let { check(it in classIds) { "$where: unknown class $it" } }
            c.item?.let { check(it in itemIds) { "$where: unknown item $it" } }
            c.virtue?.let { check(Virtue.of(it) != null) { "$where: unknown virtue $it" } }
        }
        book.scenes.forEach { s ->
            check(s.title.isNotBlank() && s.text.isNotBlank()) { "${s.id}: empty title or text" }
            check(s.picture == null || !s.pictureAlt.isNullOrBlank()) { "${s.id}: picture without description" }
            checkCondition(s.id, s.requires)
            check((s.requires == null) == (s.otherwise == null)) { "${s.id}: 'requires' and 'otherwise' go together" }
            s.otherwise?.let { alt -> check(book.scene(alt)?.requires == null) { "${s.id}: the stand-in scene must be open to all" } }
            check(s.choices.isNotEmpty()) { "${s.id}: no choices" }
            check(s.choices.map { it.id }.toSet().size == s.choices.size) { "${s.id}: duplicate choice ids" }
            check(s.choices.any { it.requires == null }) { "${s.id}: every choice can be locked" }
            s.choices.forEach { c ->
                val where = "${s.id}/${c.id}"
                checkCondition(where, c.requires)
                check(c.requires == null || !c.lockedHint.isNullOrBlank()) { "$where: locked choice without a hint" }
                if (c.roll == null) {
                    check(c.result != null && c.triumph == null && c.cost == null && c.setback == null) {
                        "$where: a choice without a roll needs exactly 'result'"
                    }
                } else {
                    check(Virtue.of(c.roll.virtue) != null) { "$where: unknown virtue ${c.roll.virtue}" }
                    check(c.roll.target in SagaEngine.TARGETS) { "$where: target ${c.roll.target}" }
                    check(c.result == null && c.triumph != null && c.cost != null && c.setback != null) {
                        "$where: a roll needs triumph, cost and setback"
                    }
                }
                c.outcomes().forEach { o ->
                    check(o.text.isNotBlank()) { "$where: empty result text" }
                    o.items.forEach { check(it in itemIds) { "$where: unknown item $it" } }
                }
            }
        }
        check(book.shades.map { it.stage }.toSet().size == book.shades.size) { "two shades in one stage" }
        book.shades.forEach { s ->
            check(book.stages.any { it.number == s.stage }) { "shade of unknown stage ${s.stage}" }
            check(s.name.isNotBlank() && s.arrives.isNotBlank() && s.falls.isNotBlank()) { "shade ${s.stage}: empty text" }
            check(s.picture == null || !s.pictureAlt.isNullOrBlank()) { "shade ${s.stage}: picture without description" }
        }
        check(book.finds.map { it.id }.toSet().size == book.finds.size) { "duplicate find ids" }
        book.finds.forEach { check(it.text.isNotBlank()) { "find ${it.id}: empty text" } }
        check(book.prologue.isNotEmpty()) { "no prologue" }
        check(book.road.isNotEmpty()) { "no stages" }
        Virtue.entries.forEach { v -> check(book.classes.count { it.virtue == v.id } == 1) { "need one class for ${v.id}" } }
        return errors
    }
}
