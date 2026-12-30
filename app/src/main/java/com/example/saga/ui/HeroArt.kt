package com.example.saga.ui

import android.content.res.AssetManager
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import com.example.saga.HeroLook
import com.example.saga.PackInfo
import com.example.saga.Virtue
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.WeakHashMap

/** The drawings of the hero and the gear, ready to draw. The web app draws the same file. */
internal class HeroArt(
    /** The whole hero. */
    val bounds: Rect,
    /** Look number -> base, shade, light. */
    val skin: Map<String, List<Color>>,
    val hair: Map<String, List<Color>>,
    /** Virtue id -> base, shade, light. */
    val virtue: Map<String, List<Color>>,
    val layers: Map<String, HeroLayer>,
)

internal class HeroLayer(val box: Rect?, val back: List<HeroShape>, val front: List<HeroShape>, val trim: List<HeroShape>)

/** [fill] and [stroke]: `#rrggbb` or a colour word such as `skin0`. */
internal class HeroShape(val path: Path, val fill: String?, val stroke: String?, val opacity: Float, val pen: Stroke)

/** A shape with its real colours. */
internal class PaintedShape(val shape: HeroShape, val fill: Color?, val stroke: Color?)

// ---------------------------------------------------------------- reading

@Serializable
private class ArtFile(val v: Int, val size: List<Float>, val colors: ArtColors, val layers: Map<String, ArtLayer>)

@Serializable
private class ArtColors(val skin: Map<String, List<String>>, val haircolor: Map<String, List<String>>, val virtue: Map<String, List<String>>)

@Serializable
private class ArtLayer(
    val box: List<Float>? = null,
    val back: List<ArtShape> = emptyList(),
    val front: List<ArtShape> = emptyList(),
    val trim: List<ArtShape> = emptyList(),
)

@Serializable
private class ArtShape(val d: String, val f: String? = null, val s: String? = null, val o: Float = 1f, val w: Float = 1f)

private val artJson = Json { ignoreUnknownKeys = true }
private val HEX = Regex("#[0-9a-fA-F]{6}")
private val WORD = Regex("(skin|hair|v)[0-2]")

/** Throws when any part of [text] is not as expected. */
internal fun parseHeroArt(text: String): HeroArt {
    val file = artJson.decodeFromString(ArtFile.serializer(), text)
    require(file.v == 1) { "version ${file.v}" }
    require(file.size.size == 2 && file.size.all { it > 0 }) { "size" }
    fun rows(table: Map<String, List<String>>, keys: List<String>): Map<String, List<Color>> {
        require(keys.all { it in table } && table.values.all { it.size == 3 }) { "colors" }
        return table.mapValues { (_, row) -> row.map(::hexColor) }
    }
    fun looks(key: String) = LanternGear.LOOKS.getValue(key).values.map { it.toString() }
    return HeroArt(
        bounds = Rect(0f, 0f, file.size[0], file.size[1]),
        skin = rows(file.colors.skin, looks("skin")),
        hair = rows(file.colors.haircolor, looks("haircolor")),
        virtue = rows(file.colors.virtue, Virtue.entries.map { it.id }),
        layers = file.layers.mapValues { (_, layer) ->
            HeroLayer(layer.box?.let(::boxOf), layer.back.map(::shapeOf), layer.front.map(::shapeOf), layer.trim.map(::shapeOf))
        },
    )
}

private fun hexColor(text: String): Color {
    require(HEX.matches(text)) { "color $text" }
    return Color(0xFF000000L or text.drop(1).toLong(16))
}

private fun boxOf(box: List<Float>): Rect {
    require(box.size == 4 && box[2] > 0 && box[3] > 0) { "box" }
    return Rect(box[0], box[1], box[0] + box[2], box[1] + box[3])
}

private fun shapeOf(shape: ArtShape): HeroShape {
    require(shape.f != null || shape.s != null) { "a shape without a colour" }
    listOfNotNull(shape.f, shape.s).forEach { require(HEX.matches(it) || WORD.matches(it)) { "color $it" } }
    return HeroShape(
        path = PathParser().parsePathString(shape.d).toPath(),
        fill = shape.f,
        stroke = shape.s,
        opacity = shape.o.coerceIn(0f, 1f),
        pen = Stroke(shape.w, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

/**
 * The layers of a package's `hero.json`, already checked by the store. A shape without a colour draws nothing;
 * a layer that can't be read is not drawn.
 */
internal fun parsePackLayers(hero: JsonObject): Map<String, HeroLayer> {
    val layers = hero["layers"] as? JsonObject ?: return emptyMap()
    return layers.mapNotNull { (id, json) ->
        try {
            val layer = artJson.decodeFromJsonElement(ArtLayer.serializer(), json)
            fun shapes(list: List<ArtShape>) = list.filter { it.f != null || it.s != null }.map(::shapeOf)
            id to HeroLayer(layer.box?.let(::boxOf), shapes(layer.back), shapes(layer.front), shapes(layer.trim))
        } catch (e: Exception) {
            Log.w("LanternRoad", "no drawing of $id", e)
            null
        }
    }.toMap()
}

/** Each installed version is read once: a new one comes with a new [PackInfo]. */
private object PackArtFiles {
    private val read = WeakHashMap<PackInfo, Map<String, HeroLayer>>()

    @Synchronized
    fun layers(info: PackInfo): Map<String, HeroLayer> = read.getOrPut(info) { info.hero?.let(::parsePackLayers).orEmpty() }
}

/** Pack -> item -> layer, for the packages among [packs]. Empty until they are read. */
@Composable
private fun rememberPackLayers(packs: Set<String>): Map<String, Map<String, HeroLayer>> {
    val files = packFiles()
    // Read here, so that new files are asked for again.
    val installed = files?.let { it.changes.collectAsState(null).value }
    val infos = remember(files, packs, installed) {
        packs.filter { it != LANTERN_ROAD }.mapNotNull { pack -> files?.info?.invoke(pack)?.let { pack to it } }.toMap()
    }
    val layers = produceState(emptyMap<String, Map<String, HeroLayer>>(), infos) {
        value = withContext(Dispatchers.Default) { infos.mapValues { PackArtFiles.layers(it.value) } }
    }
    return layers.value
}

/** Read once for the whole app. A missing or damaged file is no picture and is not tried again. */
internal object HeroArtFile {
    const val PATH = "saga/hero-art.json"

    private val lock = Mutex()
    private var tried = false

    @Volatile
    var loaded: HeroArt? = null
        private set

    suspend fun load(assets: AssetManager): HeroArt? = lock.withLock {
        if (!tried) {
            loaded = withContext(Dispatchers.IO) {
                try {
                    parseHeroArt(assets.open(PATH).use { it.bufferedReader().readText() })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LanternRoad", "no drawing of the hero", e)
                    null
                }
            }
            tried = true
        }
        loaded
    }
}

/** Null until it is read, and when it cannot be read. */
@Composable
internal fun rememberHeroArt(): HeroArt? {
    val assets = LocalContext.current.applicationContext.assets
    val art = produceState(HeroArtFile.loaded) { if (value == null) value = HeroArtFile.load(assets) }
    return art.value
}

// ---------------------------------------------------------------- what is drawn

/** Everything that is drawn for [look], from the back to the front. [packs]: pack -> item -> layer of the packages. */
internal fun layers(art: HeroArt, look: HeroLook, packs: Map<String, Map<String, HeroLayer>> = emptyMap()): List<PaintedShape> {
    val out = mutableListOf<PaintedShape>()
    fun chosen(key: String): Int = look.looks[key] ?: LanternGear.LOOKS.getValue(key).default
    val skin = art.skin[chosen("skin").toString()]
    val hair = art.hair[chosen("haircolor").toString()]
    fun part(name: String, list: (HeroLayer) -> List<HeroShape>) {
        art.layers[name]?.let { out += paint(list(it), skin, hair, null) }
    }
    // By pack and item: a package may name an item like a part of the hero.
    fun layer(pack: String, item: String) = if (pack == LANTERN_ROAD) art.layers[item] else packs[pack]?.get(item)
    fun back(slot: String) {
        val (pack, info, row) = look.worn[slot] ?: return
        layer(pack, info.id)?.let { out += paint(it.back, skin, hair, art.virtue[row.virtue]) }
    }
    fun front(slot: String) {
        val (pack, info, row) = look.worn[slot] ?: return
        layer(pack, info.id)?.let { out += paint(it.frontOf(row.level), skin, hair, art.virtue[row.virtue]) }
    }
    val hairLayer = "hair${chosen("hair")}"
    val outfit = "outfit_${look.classId}".takeIf { it in art.layers } ?: "outfit_none"

    back("cloak")
    part(hairLayer) { it.back }
    back("off")
    back("hand")
    back("head")
    part("body") { it.front }
    // A hand closes round what is drawn in it: with the grip made for that item, else as a fist.
    fun hand(side: String, slot: String) {
        val held = look.worn[slot]?.takeIf { layer(it.pack, it.info.id) != null }
        val own = held?.takeIf { it.pack == LANTERN_ROAD }?.let { "hand_${side}_${it.info.id}" }?.takeIf { it in art.layers }
        part(own ?: if (held != null) "hand_${side}_fist" else "hand_${side}_open") { it.front }
    }
    hand("l", "off")
    hand("r", "hand")
    part(outfit) { it.front }
    front("cloak")
    part("face${chosen("face")}") { it.front }
    part(hairLayer) { it.front }
    front("head")
    front("off")
    front("hand")
    return out
}

/** One item alone. */
internal fun itemLayers(art: HeroArt, layer: HeroLayer, virtue: String, level: Long): List<PaintedShape> =
    paint(layer.back + layer.frontOf(level), null, null, art.virtue[virtue])

private fun HeroLayer.frontOf(level: Long): List<HeroShape> = if (level >= 2) front + trim else front

private fun paint(shapes: List<HeroShape>, skin: List<Color>?, hair: List<Color>?, virtue: List<Color>?): List<PaintedShape> {
    fun color(word: String?): Color? {
        if (word == null) return null
        if (word.startsWith("#")) return hexColor(word)
        val row = when (word.dropLast(1)) {
            "skin" -> skin
            "hair" -> hair
            else -> virtue
        }
        return row?.get(word.last().digitToInt())
    }
    return shapes.map { PaintedShape(it, color(it.fill), color(it.stroke)) }
}

// ---------------------------------------------------------------- drawing

/** Head and shoulders in the drawing, for the header. The web app cuts out the same part. */
internal val HERO_FACE = Rect(44f, 6f, 156f, 118f)

/** The face alone, near enough to tell the faces apart. */
internal val HERO_CLOSE = Rect(66f, 41f, 134f, 109f)

/** One choice of the looks: the part [box] of the hero. [look] wears nothing, so no packages are read. */
@Composable
internal fun LookPicture(art: HeroArt, look: HeroLook, box: Rect, modifier: Modifier = Modifier) {
    ShapesPicture(remember(art, look) { layers(art, look) }, box, modifier)
}

/** The hero as he looks now, or only the part [box]. Nothing without the drawings. */
@Composable
internal fun HeroPicture(look: HeroLook, modifier: Modifier = Modifier, box: Rect? = null) {
    val art = rememberHeroArt() ?: return
    val packs = rememberPackLayers(look.worn.values.mapTo(mutableSetOf()) { it.pack })
    ShapesPicture(remember(art, look, packs) { layers(art, look, packs) }, box ?: art.bounds, modifier)
}

/** One item alone, cut to its box. Nothing without its drawing. */
@Composable
internal fun ItemPicture(pack: String, itemId: String, virtue: String, level: Long, modifier: Modifier = Modifier) {
    val art = rememberHeroArt() ?: return
    val packs = rememberPackLayers(setOf(pack))
    val layer = (if (pack == LANTERN_ROAD) art.layers[itemId] else packs[pack]?.get(itemId)) ?: return
    val box = layer.box ?: return
    ShapesPicture(remember(art, layer, virtue, level) { itemLayers(art, layer, virtue, level) }, box, modifier)
}

/** Draws the part [box] of the drawing as large as it fits, in the middle. */
@Composable
private fun ShapesPicture(shapes: List<PaintedShape>, box: Rect, modifier: Modifier) {
    Canvas(modifier) {
        val fit = minOf(size.width / box.width, size.height / box.height)
        val left = (size.width - box.width * fit) / 2
        val top = (size.height - box.height * fit) / 2
        withTransform({
            translate(left, top)
            scale(fit, fit, Offset.Zero)
            translate(-box.left, -box.top)
            clipRect(box.left, box.top, box.right, box.bottom)
        }) {
            for (i in shapes.indices) {
                val painted = shapes[i]
                val shape = painted.shape
                painted.fill?.let { drawPath(shape.path, it, shape.opacity) }
                painted.stroke?.let { drawPath(shape.path, it, shape.opacity, shape.pen) }
            }
        }
    }
}
