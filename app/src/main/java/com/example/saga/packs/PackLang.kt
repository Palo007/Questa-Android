package com.example.saga.packs

import com.example.saga.Choice
import com.example.saga.Outcome
import com.example.saga.SagaBook
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * Stories in other languages (CONTRACT-PACKAGES.md 1.6). The English book has all the rules; the texts of
 * `LL/text.json` are laid over a copy of it, and only for showing.
 */
object PackLang {
    const val EN = "en"

    /** The languages the story screens themselves have (`assets/lantern-ui/`). */
    val SCREENS = listOf(EN, "sk")

    private val FILE = Regex("[a-z]{2}/text\\.json")

    /** The text file of another language; `en/text.json` is an ordinary story file. */
    fun isFile(path: String): Boolean = FILE.matches(path) && !path.startsWith("$EN/")

    /** [choice] "" = as the device; [device] = its languages, best first; [has] = those of the story. */
    fun pick(choice: String, device: List<String>, has: Collection<String>): String {
        if (choice in has) return choice
        return device.map { it.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT) }
            .firstOrNull { it in has } ?: EN
    }

    /** A saved word that is the English default of its input is shown as the default of the other language. */
    fun words(saved: Map<String, String>, english: Map<String, String>, shown: Map<String, String>): Map<String, String> =
        saved.mapValues { (key, word) -> if (english[key] == word) shown[key] ?: word else word }

    /** The two titles the app itself writes into the saved game; any other was typed by the user. */
    fun taskTitle(title: String, lang: String): String = when {
        lang != "sk" -> title
        title == "Every daily of the day" -> "Všetky denné úlohy dňa"
        title == "A task" -> "Úloha"
        else -> title
    }

    /** The quotation marks round a task's title in a story text. */
    fun quoted(title: String, lang: String): String = if (lang == "sk" || lang == "cs") "„$title“" else "“$title”"

    /** A copy of [book] that shows [texts]; what they do not have stays English. */
    fun lay(book: SagaBook, texts: Map<String, String>): SagaBook = walk(book) { key, english, _ -> texts[key] ?: english }

    /** Goes over every text of a book with its key and limit, and gives the book with what [text] returns. */
    private fun walk(book: SagaBook, text: (key: String, english: String, max: Int) -> String): SagaBook {
        fun optional(key: String, english: String?, max: Int) = english?.let { text(key, it, max) }
        fun outcome(key: String, o: Outcome?) = o?.copy(text = text(key, o.text, 1200))
        fun choice(at: String, c: Choice) = c.copy(
            text = text("$at/text", c.text, 300),
            lockedHint = optional("$at/lockedHint", c.lockedHint, 300),
            result = outcome("$at/result/text", c.result),
            triumph = outcome("$at/triumph/text", c.triumph),
            cost = outcome("$at/cost/text", c.cost),
            setback = outcome("$at/setback/text", c.setback),
        )
        return book.copy(
            title = if (book.title.isEmpty()) "" else text("book/title", book.title, 80),
            stages = book.stages.map {
                val at = "stages/${it.number}"
                it.copy(title = text("$at/title", it.title, 80), openingAlt = optional("$at/openingAlt", it.openingAlt, 300))
            },
            scenes = book.scenes.map { s ->
                val at = "scenes/${s.id}"
                s.copy(
                    title = text("$at/title", s.title, 80),
                    text = text("$at/text", s.text, 1200),
                    pictureAlt = optional("$at/pictureAlt", s.pictureAlt, 300),
                    inputs = s.inputs.map {
                        it.copy(
                            prompt = text("$at/inputs/${it.key}/prompt", it.prompt, 300),
                            default = text("$at/inputs/${it.key}/default", it.default, it.maxLength),
                        )
                    },
                    also = s.also.mapIndexed { i, a -> a.copy(text = text("$at/also/$i/text", a.text, 600)) },
                    choices = s.choices.map { choice("$at/choices/${it.id}", it) },
                )
            },
            classes = book.classes.map {
                it.copy(
                    line = text("classes/${it.id}/line", it.line, 300),
                    fit = text("classes/${it.id}/fit", it.fit, 300),
                    skill = text("classes/${it.id}/skill", it.skill, 300),
                )
            },
            items = book.items.map {
                it.copy(name = text("items/${it.id}/name", it.name, 80), text = text("items/${it.id}/text", it.text, 300))
            },
            memories = book.memories.map { it.copy(line = text("memories/${it.id}/line", it.line, 300)) },
            shades = book.shades.map {
                val at = "shades/${it.stage}"
                it.copy(
                    name = text("$at/name", it.name, 80),
                    pictureAlt = optional("$at/pictureAlt", it.pictureAlt, 300),
                    fallPictureAlt = optional("$at/fallPictureAlt", it.fallPictureAlt, 300),
                    arrives = text("$at/arrives", it.arrives, 1200),
                    falls = text("$at/falls", it.falls, 1200),
                )
            },
            finds = book.finds.map { it.copy(text = text("finds/${it.id}/text", it.text, 300)) },
            gear = book.gear.map {
                it.copy(name = text("gear/${it.id}/name", it.name, 80), text = text("gear/${it.id}/text", it.text, 300))
            },
            progress = book.progress.mapIndexed { i, p -> p.copy(pictureAlt = text("progress/$i/pictureAlt", p.pictureAlt, 300)) },
            finder = book.finder?.let {
                it.copy(
                    pictureAlt = optional("finder/pictureAlt", it.pictureAlt, 300),
                    line = text("finder/line", it.line, 300),
                )
            },
            titles = book.titles.mapIndexed { i, t -> t.copy(title = text("titles/$i/title", t.title, 80)) },
            kept = book.kept.mapIndexed { i, k -> k.copy(label = text("kept/$i/label", k.label, 80)) },
        )
    }

    /** Key -> English text and its limit, of every text of the book. */
    internal fun english(book: SagaBook): Map<String, Pair<String, Int>> {
        val all = LinkedHashMap<String, Pair<String, Int>>()
        walk(book) { key, text, max -> all[key] = text to max; text }
        return all
    }

    private val PLACE = Regex("\\{([A-Za-z0-9][A-Za-z0-9_]{0,39})\\}")

    private fun places(text: String): Set<String> = PLACE.findAll(text).mapTo(HashSet()) { it.groupValues[1] }

    private fun string(e: JsonElement?): String? = if (e is JsonPrimitive && e !is JsonNull && e.isString) e.content else null

    /**
     * The texts of one `LL/text.json`, or null when it is not complete or does not fit [english]. [manifest] is
     * null for The Lantern Road, which has no `manifest/` keys.
     */
    fun checked(tree: JsonElement?, english: SagaBook, manifest: PackManifest?): Map<String, String>? {
        val top = tree as? JsonObject ?: return null
        if (top.keys != setOf("v", "texts")) return null
        val version = top["v"] as? JsonPrimitive ?: return null
        if (version.isString || version.content != "1") return null
        val texts = top["texts"] as? JsonObject ?: return null

        val wanted = HashMap(this.english(english))
        if (manifest != null) {
            wanted["manifest/title"] = manifest.title to 60
            wanted["manifest/summary"] = manifest.summary to 400
        }
        // The forms of the manifest's own words: two are needed, two more the language may want.
        val words = manifest?.words?.keys.orEmpty()
        fun forms(vararg of: String) = words.flatMapTo(HashSet()) { w -> of.map { "manifest/words/$w/$it" } }
        val needed = forms("one", "other")
        val free = forms("few", "many")
        if (!texts.keys.containsAll(wanted.keys) || !texts.keys.containsAll(needed)) return null

        val out = LinkedHashMap<String, String>()
        for ((key, value) in texts) {
            val text = string(value) ?: return null
            val of = wanted[key]
            val max = of?.second ?: if (key in needed || key in free) 20 else return null
            if (text.length !in 1..max || !PackCheck.clean(text)) return null
            if (of != null && !key.startsWith("manifest/")) {
                if (places(text) != places(of.first) || '{' in PLACE.replace(text, "")) return null
            }
            out[key] = text
        }
        return out
    }

    /** The texts of an installed file, which [checked] has seen before. */
    fun read(bytes: ByteArray): Map<String, String> {
        val texts = (StrictJson.parse(bytes) as? JsonObject)?.get("texts") as? JsonObject ?: return emptyMap()
        return texts.entries.mapNotNull { (key, value) -> string(value)?.let { key to it } }.toMap()
    }
}
