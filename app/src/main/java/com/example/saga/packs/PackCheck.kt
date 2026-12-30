package com.example.saga.packs

import com.example.saga.SagaContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest
import java.util.IdentityHashMap

data class PackManifest(
    val format: Int,
    val engine: Int,
    val id: String,
    val version: Int,
    val content: Int,
    val title: String,
    val summary: String,
    val author: String,
    val licence: String,
    val languages: List<String>,
    val age: Int,
    val cover: String,
    val accent: String?,
    val words: Map<String, String>,
)

/** What is installed already; [sha256] is that of its manifest, [book] the tree the check made. */
class PackInstalled(val id: String, val version: Int, val content: Int, val sha256: String, val book: JsonObject)

enum class PackKind { NEW, UPDATE, REPAIR }

class PackChecked(
    val manifest: PackManifest,
    /** All story files joined; every list field is there, if only empty. */
    val book: JsonObject,
    val hero: JsonObject?,
    /** Every entry, manifest.json included. */
    val files: Map<String, ByteArray>,
    val sha256: String,
    val kind: PackKind,
    /** Language code -> key -> text, without `en`. */
    val langs: Map<String, Map<String, String>>,
)

/** The check of a whole package, in the order of CONTRACT-PACKAGES.md 1.5: the first error stops. */
object PackCheck {
    private const val KB = 1024L
    private const val MB = 1024L * 1024
    private const val MANIFEST = "manifest.json"
    private const val HERO = "hero.json"
    private const val CREDITS = "CREDITS.md"

    /** For the size alone, before the file is read. */
    fun checkSize(size: Long) {
        if (size > PackZip.MAX_BYTES) throw PackError(PackCode.E_TOO_BIG)
    }

    /** [decodes] says whether the platform can decode a picture. Throws [PackError]. */
    fun check(data: ByteArray, engine: Int, installed: PackInstalled?, decodes: (ByteArray) -> Boolean): PackChecked {
        val files = PackZip.read(data)
        checkLimits(files)

        val manifestBytes = files[MANIFEST] ?: throw PackError(PackCode.E_NO_MANIFEST)
        val tree = StrictJson.parse(manifestBytes) ?: throw PackError(PackCode.E_JSON, MANIFEST)
        val (manifest, listed) = checkManifest(tree, engine, files)
        checkFiles(listed, files)

        val parsed = LinkedHashMap<String, JsonElement>()
        for ((path, bytes) in files) {
            if (path.startsWith("en/") || path == HERO || PackLang.isFile(path)) {
                parsed[path] = StrictJson.parse(bytes) ?: throw PackError(PackCode.E_JSON, path)
            }
        }
        val source = IdentityHashMap<JsonElement, String>()
        val book = joinBook(parsed.filterKeys { it.startsWith("en/") }, source, manifest.engine)
        checkRefs(book, files, source)
        if (manifest.cover !in files) throw PackError(PackCode.E_REF, manifest.cover)
        checkPlay(book, source)
        val langs = checkLanguages(manifest, book, parsed)
        val heroTree = parsed[HERO]
        if (heroTree != null) checkHero(heroTree, book.rows("gear").mapTo(HashSet()) { it.str("id") })
        for ((path, bytes) in files) {
            if (path.startsWith("art/") && !(PackPictures.headerOk(bytes) && decodes(bytes))) {
                throw PackError(PackCode.E_PICTURE, path)
            }
        }

        val sha = sha256(manifestBytes)
        var kind = PackKind.NEW
        if (installed != null && installed.id == manifest.id) {
            if (manifest.version < installed.version) throw PackError(PackCode.E_OLDER)
            if (manifest.version == installed.version && sha != installed.sha256) throw PackError(PackCode.E_SAME)
            checkRemoved(installed, manifest.content, book)
            kind = if (manifest.version == installed.version) PackKind.REPAIR else PackKind.UPDATE
        }
        // checkHero has made sure that a hero is an object.
        return PackChecked(manifest, book, heroTree as JsonObject?, files, sha, kind, langs)
    }

    /** A file for each language of the manifest and a language for each file, in rising order. */
    private fun checkLanguages(
        manifest: PackManifest,
        book: JsonObject,
        parsed: Map<String, JsonElement>,
    ): Map<String, Map<String, String>> {
        val all = (manifest.languages - PackLang.EN + parsed.keys.filter(PackLang::isFile).map { it.take(2) })
            .toSortedSet()
        if (all.isEmpty()) return emptyMap()
        val english = try {
            SagaContent.fromTree(book)
        } catch (e: IllegalArgumentException) {
            throw PackError(PackCode.E_SHAPE)
        }
        return all.associateWith { lang ->
            val path = "$lang/text.json"
            val texts = if (lang in manifest.languages) PackLang.checked(parsed[path], english, manifest) else null
            texts ?: throw PackError(PackCode.E_LANG, path)
        }
    }

    // ---------------------------------------------------------------- sizes, manifest, files

    private fun checkLimits(files: Map<String, ByteArray>) {
        var json = 0L
        for ((path, bytes) in files) {
            val limit = if (path.endsWith(".webp")) 500 * KB else MB
            if (bytes.size > limit) throw PackError(PackCode.E_LIMIT, path)
            if (path.endsWith(".json")) json += bytes.size
        }
        if (json > 4 * MB) throw PackError(PackCode.E_LIMIT)
    }

    private class Listed(val size: Long, val sha256: String)

    private val LANG = Regex("[a-z]{2}")
    private val ID = Regex("[a-z0-9][a-z0-9-]{1,38}[a-z0-9]")
    private val COVER = Regex("art/[a-z0-9][a-z0-9_]{0,63}\\.webp")
    private val ACCENT = Regex("#[0-9a-f]{6}")
    private val SHA = Regex("[0-9a-f]{64}")
    private val LICENCES = setOf("CC0", "CC BY 4.0", "CC BY-SA 4.0")
    private val WORDS = setOf("ember", "opponent", "road")

    private fun checkManifest(
        tree: JsonElement,
        engine: Int,
        files: Map<String, ByteArray>,
    ): Pair<PackManifest, Map<String, Listed>> {
        fun bad(ok: Boolean, where: String = MANIFEST) {
            if (!ok) throw PackError(PackCode.E_MANIFEST, where)
        }
        val m = tree as? JsonObject ?: throw PackError(PackCode.E_MANIFEST, MANIFEST)
        val format = whole(m["format"])
        val needs = whole(m["engine"])
        if ((format != null && format > 1) || (needs != null && needs > engine)) throw PackError(PackCode.E_NEWER, MANIFEST)
        val id = string(m["id"])
        if (id == null || !ID.matches(id) || id == "lantern-road") throw PackError(PackCode.E_ID, MANIFEST)

        bad(cleanTree(m))
        bad(format == 1L)
        bad(needs != null && needs >= 1)
        fun count(key: String): Int {
            val value = whole(m[key])
            bad(value != null && value >= 1 && value <= 1_000_000)
            return value!!.toInt()
        }
        val version = count("version")
        val content = count("content")
        fun text(key: String, max: Int): String {
            val value = string(m[key])
            bad(value != null && value.length >= 1 && value.length <= max)
            return value!!
        }
        val title = text("title", 60)
        val summary = text("summary", 400)
        val author = text("author", 80)
        val licence = string(m["licence"])
        bad(licence != null && licence in LICENCES)
        val languages = (m["languages"] as? JsonArray)?.map { string(it).orEmpty() }
        bad(
            languages != null && languages.size in 1..20 && languages.all { LANG.matches(it) } &&
                languages[0] == PackLang.EN && PackLang.EN !in languages.drop(1) &&
                languages.drop(1) == languages.drop(1).distinct().sorted(),
        )
        val age = whole(m["age"])
        bad(age != null && (age == 0L || age == 6L || age == 12L || age == 16L))
        val cover = string(m["cover"])
        bad(cover != null && COVER.matches(cover))
        var accent: String? = null
        if ("accent" in m) {
            accent = string(m["accent"])
            bad(accent != null && ACCENT.matches(accent))
        }
        val words = LinkedHashMap<String, String>()
        if ("words" in m) {
            val w = m["words"] as? JsonObject
            bad(w != null)
            for ((key, value) in w!!) {
                val word = string(value)
                bad(key in WORDS && word != null && word.length >= 1 && word.length <= 20)
                words[key] = word!!
            }
        }
        val rows = m["files"] as? JsonArray
        bad(rows != null && rows.size in 1..2000)
        val listed = LinkedHashMap<String, Listed>()
        for (row in rows!!) {
            val f = row as? JsonObject
            bad(f != null)
            val path = string(f!!["path"])
            val size = whole(f["size"])
            val sha = string(f["sha256"])
            bad(path != null && size != null && size >= 1 && sha != null && SHA.matches(sha) && path !in listed)
            listed[path!!] = Listed(size!!, sha!!)
        }
        val credits = files[CREDITS]
        if (credits != null) {
            val text2 = StrictJson.utf8(credits)
            bad(text2 != null && clean(text2), CREDITS)
        }
        val manifest = PackManifest(
            format = 1,
            // At most the app's engine number, checked above.
            engine = needs!!.toInt(),
            id = id,
            version = version,
            content = content,
            title = title,
            summary = summary,
            author = author,
            licence = licence!!,
            languages = languages!!,
            age = age!!.toInt(),
            cover = cover!!,
            accent = accent,
            words = words,
        )
        return manifest to listed
    }

    private fun checkFiles(listed: Map<String, Listed>, files: Map<String, ByteArray>) {
        val entries = files.keys - MANIFEST
        val odd = (entries - listed.keys) + (listed.keys - entries)
        if (odd.isNotEmpty()) throw PackError(PackCode.E_FILES, shownPath(odd.sorted().first()))
        for (path in entries) {
            if (listed.getValue(path).size != files.getValue(path).size.toLong()) throw PackError(PackCode.E_FILES, path)
        }
        for (path in entries) {
            if (listed.getValue(path).sha256 != sha256(files.getValue(path))) throw PackError(PackCode.E_HASH, path)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    // ---------------------------------------------------------------- reading values

    /** A whole number; null for anything else, 1.0 included. */
    private fun whole(e: JsonElement?): Long? =
        if (e is JsonPrimitive && e !is JsonNull && !e.isString) e.content.toLongOrNull() else null

    /** Any number. */
    private fun number(e: JsonElement?): Double? =
        if (e is JsonPrimitive && e !is JsonNull && !e.isString) e.content.toDoubleOrNull() else null

    private fun string(e: JsonElement?): String? = if (e is JsonPrimitive && e !is JsonNull && e.isString) e.content else null

    /** The text rules of 1.3. */
    internal fun clean(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i].code
            if ((c < 0x20 && c != 0x0A) || c in 0x7F..0x9F || c in 0x202A..0x202E || c in 0x2066..0x2069) return false
            if (c in 0xD800..0xDBFF) {
                if (i + 1 >= s.length || s[i + 1].code !in 0xDC00..0xDFFF) return false
                i += 2
                continue
            }
            if (c in 0xDC00..0xDFFF) return false
            i++
        }
        return true
    }

    /** Text rules for every key and text; the depth is at most 32. */
    private fun cleanTree(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.all { (key, value) -> clean(key) && cleanTree(value) }
        is JsonArray -> e.all { cleanTree(it) }
        is JsonPrimitive -> !e.isString || clean(e.content)
    }

    // ---------------------------------------------------------------- story shapes

    private sealed interface Kind
    private class Text(val max: Int) : Kind
    private object Id : Kind
    private object PictureName : Kind
    private object Bool : Kind
    private class Num(val min: Int, val max: Int) : Kind
    private class Many(val of: Kind, val min: Int = 0, val max: Int = Int.MAX_VALUE) : Kind
    private class Shape(vararg val fields: Field) : Kind

    private class Field(val name: String, val kind: Kind, val optional: Boolean = false, val engine: Int = 1)

    private fun req(name: String, kind: Kind) = Field(name, kind)
    private fun opt(name: String, kind: Kind) = Field(name, kind, optional = true)

    /** An optional field that needs a package of engine 2 (CONTRACT-SAGA.md 7.1). */
    private fun later(name: String, kind: Kind) = Field(name, kind, optional = true, engine = 2)

    private val LOCAL_ID = Regex("[A-Za-z0-9][A-Za-z0-9_]{0,39}")
    private val NAME = Regex("[a-z0-9][a-z0-9_]{0,63}")

    // A function, so that no shape is used before it is set.
    private fun bookShape(): Shape {
        val long = Text(1200)
        val line = Text(300)
        val short = Text(80)
        val ids = Many(Id)
        val condition = Shape(
            opt("cls", Id), opt("memory", Id), opt("notMemory", Id), opt("item", Id), opt("virtue", Id),
            opt("min", Num(0, 20)),
        )
        val outcome = Shape(req("text", long), opt("memories", ids), opt("items", ids))
        val roll = Shape(req("virtue", Id), req("target", Num(6, 12)))
        val choice = Shape(
            req("id", Id), req("text", line), opt("requires", condition), opt("lockedHint", line), opt("roll", roll),
            opt("result", outcome), opt("triumph", outcome), opt("cost", outcome), opt("setback", outcome),
            opt("leans", Id),
        )
        val input = Shape(
            req("key", Id), req("prompt", line), req("default", line), opt("maxLength", Num(1, 60)), later("pick", Id),
        )
        val also = Shape(req("requires", condition), req("text", Text(600)))
        val scene = Shape(
            req("id", Id), req("title", short), req("text", long), opt("picture", PictureName), opt("pictureAlt", line),
            opt("inputs", Many(input, 0, 4)), opt("requires", condition), opt("otherwise", Id),
            req("choices", Many(choice, 1, 6)), later("also", Many(also, 0, 10)), later("show", Id),
        )
        val stage = Shape(
            req("number", Num(1, 20)), req("title", short), req("scenes", Many(Id, 1, 40)),
            later("opening", PictureName), later("openingAlt", line), later("ward", Id),
        )
        val classInfo = Shape(req("id", Id), req("virtue", Id), req("line", line), req("fit", line), req("skill", line))
        val item = Shape(req("id", Id), req("name", short), req("text", line), opt("picture", PictureName))
        val memory = Shape(req("id", Id), req("line", line), later("picture", PictureName))
        val shade = Shape(
            req("stage", Num(1, 20)), req("name", short), opt("picture", PictureName), opt("pictureAlt", line),
            req("arrives", long), req("falls", long), later("fallPicture", PictureName), later("fallPictureAlt", line),
        )
        val find = Shape(req("id", Id), req("text", line), later("picture", PictureName))
        val gear = Shape(
            req("id", Id), req("slot", Id), req("virtue", Id), opt("rare", Bool), req("name", short), req("text", line),
        )
        val village = Shape(req("at", Num(0, 1_000_000)), req("picture", PictureName), req("pictureAlt", line))
        val finder = Shape(
            req("memory", Id), req("stage", Num(1, 20)), req("line", line), opt("picture", PictureName),
            opt("pictureAlt", line),
        )
        val title = Shape(req("scene", Id), req("choice", Id), req("title", short))
        val kept = Shape(req("label", short), req("words", Many(Id, 1, 10)))
        return Shape(
            req("title", short), req("prologue", ids), req("stages", Many(stage)), req("scenes", Many(scene)),
            req("shades", Many(shade)), opt("comeback", Id), opt("welcomeBack", Id), opt("roadGoesOn", Id),
            opt("classes", Many(classInfo)), opt("items", Many(item)), opt("memories", Many(memory)),
            opt("finds", Many(find)), opt("gear", Many(gear)), later("progress", Many(village)), later("finder", finder),
            later("titles", Many(title)), later("kept", Many(kept)),
        )
    }

    /** [engine] is that of the package; a field that needs a later one is unknown. */
    private fun fits(value: JsonElement, kind: Kind, engine: Int): Boolean = when (kind) {
        is Text -> string(value).let { it != null && it.length >= 1 && it.length <= kind.max && clean(it) }
        Id -> string(value).let { it != null && LOCAL_ID.matches(it) }
        PictureName -> string(value).let { it != null && NAME.matches(it) }
        Bool -> value is JsonPrimitive && value !is JsonNull && !value.isString &&
            (value.content == "true" || value.content == "false")
        is Num -> whole(value).let { it != null && it >= kind.min && it <= kind.max }
        is Many -> value is JsonArray && value.size >= kind.min && value.size <= kind.max &&
            value.all { fits(it, kind.of, engine) }
        is Shape -> value is JsonObject &&
            value.keys.all { key -> kind.fields.any { it.name == key } } &&
            kind.fields.all { field ->
                val inner = value[field.name]
                if (inner == null) field.optional else field.engine <= engine && fits(inner, field.kind, engine)
            }
    }

    /** Joins the story files, in path order. [source] remembers the file of every row and field. */
    private fun joinBook(
        parts: Map<String, JsonElement>,
        source: IdentityHashMap<JsonElement, String>,
        engine: Int,
    ): JsonObject {
        fun bad(ok: Boolean, where: String = "") {
            if (!ok) throw PackError(PackCode.E_SHAPE, where)
        }
        bad(parts.isNotEmpty())
        val shape = bookShape()
        val lists = LinkedHashMap<String, ArrayList<JsonElement>>()
        val singles = LinkedHashMap<String, JsonElement>()
        for ((path, part) in parts) {
            bad(part is JsonObject, path)
            for ((key, value) in part as JsonObject) {
                val field = shape.fields.firstOrNull { it.name == key }
                bad(field != null && field.engine <= engine && fits(value, field.kind, engine), path)
                source[value] = path
                if (field!!.kind is Many) {
                    val list = lists.getOrPut(key) { ArrayList() }
                    for (row in value as JsonArray) {
                        source[row] = path
                        list.add(row)
                    }
                } else {
                    bad(key !in singles, path)
                    singles[key] = value
                }
            }
        }
        bad(shape.fields.all { it.optional || it.name in singles || it.name in lists })
        val joined = LinkedHashMap<String, JsonElement>(singles)
        for (field in shape.fields) {
            if (field.kind is Many) joined[field.name] = JsonArray(lists[field.name] ?: emptyList())
        }
        val book = JsonObject(joined)

        val stages = book.rows("stages")
        bad(stages.size in 1..20)
        stages.forEachIndexed { i, stage -> bad(whole(stage["number"]) == i + 1L, source[stage] ?: "") }
        bad(book.rows("scenes").size <= 500)
        bad(book.list("prologue").size in 1..10)
        val shadeStages = book.rows("shades").map { whole(it["stage"])!! }.sorted()
        bad(shadeStages == (1..stages.size).map { it.toLong() })
        val gear = book.rows("gear").size
        bad(gear == 0 || gear in 4..100)
        bad(book.rows("progress").size <= 20 && book.rows("titles").size <= 50 && book.rows("kept").size <= 10)
        bad(book.rows("finds").size <= 200)
        bad(book.rows("items").size <= 100)
        bad(book.rows("memories").size <= 200)
        return book
    }

    // Reading the joined book. The installed one may come from disk, so nothing here assumes a shape.
    private fun JsonObject.list(key: String): List<JsonElement> = (this[key] as? JsonArray) ?: emptyList()
    private fun JsonObject.rows(key: String): List<JsonObject> = list(key).filterIsInstance<JsonObject>()
    private fun JsonObject.strings(key: String): List<String> = list(key).mapNotNull { string(it) }
    private fun JsonObject.str(key: String): String = string(this[key]) ?: ""

    // ---------------------------------------------------------------- references and play

    private val CLASSES = setOf("Warrior", "Mage", "Ranger", "Bard")
    private val VIRTUES = setOf("might", "wit", "grit", "heart")
    private val SLOTS = setOf("hand", "off", "head", "cloak")
    private val PICKS = setOf("habits", "rewards")
    private val SHOWS = setOf("items", "helpers", "chronicle")
    private val OUTCOMES = listOf("result", "triumph", "cost", "setback")

    private fun checkRefs(book: JsonObject, files: Map<String, ByteArray>, source: IdentityHashMap<JsonElement, String>) {
        fun bad(ok: Boolean, at: JsonElement? = null) {
            if (!ok) throw PackError(PackCode.E_REF, at?.let { source[it] } ?: "")
        }
        // [at] is the row whose file is named; rows inside a scene have none of their own.
        fun unique(rows: List<JsonObject>, key: String = "id", at: JsonObject? = null): Set<String> {
            val ids = HashSet<String>()
            for (row in rows) bad(ids.add(row.str(key)), at ?: row)
            return ids
        }
        val scenes = book.rows("scenes")
        val sceneIds = unique(scenes)
        val items = unique(book.rows("items"))
        val memories = unique(book.rows("memories"))
        unique(book.rows("finds"))
        unique(book.rows("gear"))
        unique(book.rows("classes"))

        val places = ArrayList<String>(book.strings("prologue"))
        for (stage in book.rows("stages")) places.addAll(stage.strings("scenes"))
        for (key in listOf("comeback", "welcomeBack", "roadGoesOn")) string(book[key])?.let { places.add(it) }
        val byId = scenes.associateBy { it.str("id") }
        for (scene in scenes) {
            bad(("requires" in scene) == ("otherwise" in scene), scene)
            val other = string(scene["otherwise"]) ?: continue
            bad(other in sceneIds && "otherwise" !in byId.getValue(other), scene)
            places.add(other)
        }
        bad(places.sorted() == sceneIds.sorted())

        fun condition(c: JsonObject, at: JsonObject) {
            string(c["cls"])?.let { bad(it in CLASSES, at) }
            string(c["memory"])?.let { bad(it in memories, at) }
            string(c["notMemory"])?.let { bad(it in memories, at) }
            string(c["item"])?.let { bad(it in items, at) }
            string(c["virtue"])?.let { bad(it in VIRTUES, at) }
            bad(((whole(c["min"]) ?: 0L) > 0L) == ("virtue" in c), at)
        }
        fun picture(o: JsonObject, alt: Boolean = true, field: String = "picture") {
            val name = string(o[field]) ?: return
            val path = "art/$name.webp"
            if (path !in files) throw PackError(PackCode.E_REF, path)
            bad(!alt || "${field}Alt" in o, o)
        }
        for (scene in scenes) {
            picture(scene)
            unique(scene.rows("choices"), at = scene)
            unique(scene.rows("inputs"), "key", scene)
            (scene["requires"] as? JsonObject)?.let { condition(it, scene) }
            for (choice in scene.rows("choices")) {
                (choice["requires"] as? JsonObject)?.let { condition(it, scene) }
                (choice["roll"] as? JsonObject)?.let { bad(it.str("virtue") in VIRTUES, scene) }
                string(choice["leans"])?.let { bad(it in VIRTUES, scene) }
                for (name in OUTCOMES) {
                    val outcome = choice[name] as? JsonObject ?: continue
                    bad(outcome.strings("memories").all { it in memories }, scene)
                    bad(outcome.strings("items").all { it in items }, scene)
                }
            }
        }
        for (shade in book.rows("shades")) picture(shade)
        for (item in book.rows("items")) picture(item, alt = false)
        for (info in book.rows("classes")) bad(info.str("id") in CLASSES && info.str("virtue") in VIRTUES, info)
        for (gear in book.rows("gear")) bad(gear.str("slot") in SLOTS && gear.str("virtue") in VIRTUES, gear)

        // The fields of engine 2 (CONTRACT-SAGA.md 7.1).
        val words = scenes.flatMapTo(HashSet()) { scene -> scene.rows("inputs").map { it.str("key") } }
        for (stage in book.rows("stages")) {
            picture(stage, field = "opening")
            string(stage["ward"])?.let { bad(it in words, stage) }
        }
        for (scene in scenes) {
            for (input in scene.rows("inputs")) string(input["pick"])?.let { bad(it in PICKS, scene) }
            string(scene["show"])?.let { bad(it in SHOWS, scene) }
            for (also in scene.rows("also")) (also["requires"] as? JsonObject)?.let { condition(it, scene) }
        }
        for (shade in book.rows("shades")) picture(shade, field = "fallPicture")
        for (row in book.rows("memories") + book.rows("finds")) picture(row, alt = false)
        var before = 0L
        book.rows("progress").forEachIndexed { i, row ->
            val at = whole(row["at"])!!
            bad(if (i == 0) at == 0L else at > before, row)
            before = at
            picture(row)
        }
        (book["finder"] as? JsonObject)?.let { finder ->
            bad(finder.str("memory") in memories && whole(finder["stage"])!! <= book.rows("stages").size, finder)
            picture(finder)
        }
        val ends = HashSet<Pair<String, String>>()
        for (title in book.rows("titles")) {
            val scene = title.str("scene")
            val choice = title.str("choice")
            val known = byId[scene]?.rows("choices")?.any { it.str("id") == choice } == true
            bad(known && ends.add(scene to choice), title)
        }
        val kept = HashSet<String>()
        for (row in book.rows("kept")) {
            for (key in row.strings("words")) bad(key in words && kept.add(key), row)
        }
    }

    private fun checkPlay(book: JsonObject, source: IdentityHashMap<JsonElement, String>) {
        fun bad(ok: Boolean, at: JsonElement? = null) {
            if (!ok) throw PackError(PackCode.E_PLAY, at?.let { source[it] } ?: "")
        }
        val scenes = book.rows("scenes")
        val keys = scenes.flatMapTo(HashSet()) { scene -> scene.rows("inputs").map { it.str("key") } }
        val prologue = book.strings("prologue").toHashSet()
        for (scene in scenes) {
            val choices = scene.rows("choices")
            bad(choices.any { "requires" !in it }, scene)
            for (choice in choices) {
                bad("requires" !in choice || "lockedHint" in choice, scene)
                if ("roll" in choice) {
                    bad("triumph" in choice && "cost" in choice && "setback" in choice && "result" !in choice, scene)
                } else {
                    bad("result" in choice && "triumph" !in choice && "cost" !in choice && "setback" !in choice, scene)
                }
                bad("leans" !in choice || scene.str("id") in prologue, scene)
            }
        }
        // Every "{" starts "{key}" of an input of this story; a Shade's falls may also say {task}.
        // The apps show some texts as they are: no "{" there.
        val withTask = keys + "task"
        fun keysIn(field: String, above: Set<String>) = when (field) {
            in AS_IS -> emptySet()
            "falls" -> withTask
            else -> above
        }
        fun braces(e: JsonElement, allowed: Set<String>, at: JsonElement) {
            when (e) {
                is JsonObject -> e.forEach { (key, value) -> braces(value, keysIn(key, allowed), at) }
                is JsonArray -> e.forEach { braces(it, allowed, at) }
                is JsonPrimitive -> {
                    if (!e.isString) return
                    val text = e.content
                    var from = text.indexOf('{')
                    while (from >= 0) {
                        // An id has at most 40 characters, so there is no need to look further.
                        var to = from + 1
                        while (to < text.length && to - from <= 41 && text[to] != '}') to++
                        bad(to < text.length && text[to] == '}', at)
                        val key = text.substring(from + 1, to)
                        bad(key in allowed, at)
                        from = text.indexOf('{', to)
                    }
                }
            }
        }
        for ((field, value) in book) {
            if (value is JsonArray) {
                value.forEach { braces(it, keysIn(field, keys), it) }
            } else {
                braces(value, if (field == "finder") keys else emptySet(), value)
            }
        }
    }

    // ---------------------------------------------------------------- hero

    /** Lists and fields whose texts the apps do not fill in. */
    private val AS_IS = setOf("stages", "gear", "finds", "inputs", "skill", "pictureAlt", "fallPictureAlt", "titles", "kept")

    private val COLOUR = Regex("#[0-9a-fA-F]{6}|(skin|hair|v)[0-2]")
    private val LAYER_KEYS = setOf("box", "back", "front", "trim")
    private val SHAPE_KEYS = setOf("d", "f", "s", "w", "o")

    private fun checkHero(tree: JsonElement, gear: Set<String>) {
        fun bad(ok: Boolean) {
            if (!ok) throw PackError(PackCode.E_HERO, HERO)
        }
        fun within(e: JsonElement?, min: Double, max: Double): Boolean {
            val v = number(e) ?: return false
            return v >= min && v <= max
        }
        val hero = tree as? JsonObject
        bad(hero != null && hero.keys == setOf("v", "layers") && whole(hero["v"]) == 1L)
        val layers = hero!!["layers"] as? JsonObject
        bad(layers != null)
        for ((id, value) in layers!!) {
            bad(id in gear)
            val layer = value as? JsonObject
            bad(layer != null && layer.keys.all { it in LAYER_KEYS })
            val box = layer!!["box"] as? JsonArray
            bad(box != null && box.size == 4 && box.all { within(it, -500.0, 500.0) })
            bad(number(box!![2])!! > 0 && number(box[3])!! > 0)
            val lists = listOf("back", "front", "trim").mapNotNull { layer[it] }
            bad(lists.isNotEmpty())
            for (list in lists) {
                bad(list is JsonArray && list.size in 1..200)
                for (entry in list as JsonArray) {
                    val shape = entry as? JsonObject
                    bad(shape != null && shape.keys.all { it in SHAPE_KEYS })
                    val d = string(shape!!["d"])
                    bad(d != null && pathOk(d))
                    for (key in listOf("f", "s")) {
                        if (key in shape) bad(string(shape[key]).let { it != null && COLOUR.matches(it) })
                    }
                    if ("w" in shape) bad(within(shape["w"], 0.0, 50.0))
                    if ("o" in shape) bad(within(shape["o"], 0.0, 1.0))
                }
            }
        }
    }

    /** How many numbers a path letter takes, at a time. */
    private fun arity(letter: Char): Int = when (letter) {
        'M', 'L', 'T' -> 2
        'H', 'V' -> 1
        'C' -> 6
        'S', 'Q' -> 4
        'A' -> 7
        'Z' -> 0
        else -> -1
    }

    private fun digit(d: String, at: Int): Boolean = at < d.length && d[at] in '0'..'9'

    /** The path rule of 1.4, read by hand. */
    private fun pathOk(d: String): Boolean {
        if (d.length < 1 || d.length > 4000) return false
        var letter = ' '
        var count = 0
        fun complete(): Boolean = when {
            letter == ' ' -> true
            arity(letter) == 0 -> count == 0
            else -> count > 0 && count % arity(letter) == 0
        }
        var i = 0
        while (i < d.length) {
            val c = d[i]
            if (c == ' ' || c == ',') {
                i++
            } else if (c in "MLHVCSQTAZmlhvcsqtaz") {
                if (!complete()) return false
                if (letter == ' ' && c != 'M' && c != 'm') return false
                letter = c.uppercaseChar()
                count = 0
                i++
            } else {
                if (letter == ' ') return false
                val from = i
                if (c == '-') i++
                val whole = i
                while (digit(d, i)) i++
                val hasWhole = i > whole
                if (i < d.length && d[i] == '.' && digit(d, i + 1)) {
                    i++
                    while (digit(d, i)) i++
                } else if (!hasWhole) {
                    return false
                }
                val token = d.substring(from, i)
                val value = token.toDouble()
                if (value > 2000 || value < -2000) return false
                if (letter == 'A' && (count % 7 == 3 || count % 7 == 4) && token != "0" && token != "1") return false
                count++
            }
        }
        return letter != ' ' && complete()
    }

    // ---------------------------------------------------------------- against the installed one

    private fun checkRemoved(old: PackInstalled, content: Int, book: JsonObject) {
        fun bad(ok: Boolean) {
            if (!ok) throw PackError(PackCode.E_REMOVED)
        }
        bad(content >= old.content)
        val a = old.book
        fun ids(of: JsonObject, list: String): Set<String> = of.rows(list).mapTo(HashSet()) { it.str("id") }
        for (list in listOf("scenes", "gear", "finds", "items", "memories")) {
            bad(ids(book, list).containsAll(ids(a, list)))
        }
        fun choices(of: JsonObject): Set<Pair<String, String>> = of.rows("scenes").flatMapTo(HashSet()) { scene ->
            scene.rows("choices").map { scene.str("id") to it.str("id") }
        }
        bad(choices(book).containsAll(choices(a)))
        bad(a.strings("prologue") == book.strings("prologue"))
        val stages = book.rows("stages").associate { whole(it["number"]) to it.strings("scenes") }
        for (stage in a.rows("stages")) bad(stages[whole(stage["number"])] == stage.strings("scenes"))
    }
}
