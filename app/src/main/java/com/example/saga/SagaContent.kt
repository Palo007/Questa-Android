package com.example.saga

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The book of a story: The Lantern Road from `assets/saga/<language>/` (json files), others from their package.
 * Text lives only in those files, so another language is another folder. Pure Kotlin: the caller reads the files.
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
    /** Prologue only: the virtue whose class this answer speaks for; in The Lantern Road the class itself. */
    val leans: String? = null,
)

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

/** Something to wear. [slot] and [virtue] as in `LanternGear`; a [rare] one is only left by a Shade, never sold. */
@Serializable
data class GearInfo(
    val id: String,
    val slot: String,
    val virtue: String,
    val rare: Boolean = false,
    val name: String,
    val text: String,
)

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
    val gear: List<GearInfo> = emptyList(),
) {
    private val byId: Map<String, Scene> by lazy { scenes.associateBy { it.id } }

    /** The story scenes in play order (without prologue and extras). */
    val road: List<String> by lazy { stages.flatMap { it.scenes } }

    fun scene(id: String): Scene? = byId[id]

    fun classInfo(id: String?): ClassInfo? = classes.firstOrNull { it.id == id }

    fun shade(stage: Int): ShadeInfo? = shades.firstOrNull { it.stage == stage }

    fun item(id: String): Item? = items.firstOrNull { it.id == id }

    fun gearInfo(id: String): GearInfo? = gear.firstOrNull { it.id == id }

    fun memoryLine(id: String): String? = memories.firstOrNull { it.id == id }?.line

    /** The stage holding scene [id] (also when [id] stands in for a road scene), or null. */
    fun stageOf(id: String): Stage? = stages.firstOrNull { st ->
        id in st.scenes || st.scenes.any { scene(it)?.otherwise == id }
    }
}

object SagaContent {
    /** The folder under `assets/`. */
    const val DIR = "saga/en"

    /** Holds [DIR] and, for every other language, `LL/text.json`. */
    const val ROOT = "saga"

    /** For a book without classes: the texts of The Lantern Road. */
    val CLASSES = listOf(
        ClassInfo("Warrior", "might", "Does the hard thing first.", "You like challenge, training and effort you can see.", "Stand Firm"),
        ClassInfo("Mage", "wit", "Looks twice, then acts once.", "You like learning, planning and quiet focus.", "Foresight"),
        ClassInfo("Ranger", "grit", "Keeps walking, in any weather.", "You like routine, open air and steady progress.", "Pathfinding"),
        ClassInfo("Bard", "heart", "Nobody walks alone.", "You like people, making things and looking after others.", "Rally"),
    )

    private val json = Json { ignoreUnknownKeys = false }

    /** The class may come from another story, so [book] does not have to know it. */
    fun classOf(book: SagaBook?, id: String?): ClassInfo? = book?.classInfo(id) ?: CLASSES.firstOrNull { it.id == id }

    fun parsePart(text: String): SagaBook = json.decodeFromString(SagaBook.serializer(), text)

    /** A book already read into one tree. */
    fun fromTree(tree: JsonObject): SagaBook = json.decodeFromJsonElement(SagaBook.serializer(), tree)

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
        gear = parts.flatMap { it.gear },
    )

    /** [files] = file contents, any order. */
    fun load(files: List<String>): SagaBook = merge(files.map(::parsePart))

    /** `{nemesis}` and friends replaced by the user's words. */
    fun fill(text: String, words: Map<String, String>): String =
        words.entries.fold(text) { acc, (k, v) -> acc.replace("{$k}", v) }
}
