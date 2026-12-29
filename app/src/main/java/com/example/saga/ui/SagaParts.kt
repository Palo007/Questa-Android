package com.example.saga.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import com.example.QuestaApplication
import com.example.saga.PackInfo
import com.example.saga.SagaView
import com.example.saga.Virtue
import com.example.saga.shared.LANTERN_ROAD
import com.example.ui.attachments.ZoomMath
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.OptiDims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val CardShape = RoundedCornerShape(OptiDims.CARD_RADIUS.dp)

@Composable
internal fun SagaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    /** For a button that shares its row: less space at the sides, so its word fits. */
    narrow: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = CardShape,
        border = BorderStroke(OptiDims.CARD_BORDER.dp, if (primary && enabled) OptiRootTokens.Accent else OptiRootTokens.Line),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) OptiRootTokens.Accent else OptiRootTokens.Panel,
            contentColor = if (primary) OptiRootTokens.Bg else OptiRootTokens.Ink,
            disabledContainerColor = OptiRootTokens.Panel,
            disabledContentColor = OptiRootTokens.Muted,
        ),
        contentPadding = if (narrow) PaddingValues(horizontal = 4.dp, vertical = 8.dp) else ButtonDefaults.ContentPadding,
    ) { Text(text, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
}

/** A panel with the card look of the app. */
/** A small picture above the text that says it all, so it is silent for a screen reader. */
@Composable
internal fun SmallPicture(name: String?, pack: String) = SagaPicture(name, null, Modifier.width(96.dp), pack)

/** A name to tap, in a FlowRow with others. */
@Composable
internal fun SagaChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(CardShape)
            .border(OptiDims.CARD_BORDER.dp, OptiRootTokens.Line, CardShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = OptiRootTokens.Ink) }
}

@Composable
internal fun SagaCard(
    modifier: Modifier = Modifier,
    border: Color = OptiRootTokens.Line,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(OptiRootTokens.Panel)
            .border(OptiDims.CARD_BORDER.dp, border, CardShape)
            .then(modifier)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/** The language of the story texts below; the interface stays English. */
internal val LocalStoryLang = compositionLocalOf { "en" }

/** The stories of the page: a pack that is not the active one may be read in another language. */
internal val LocalStories = compositionLocalOf<List<StoryRow>> { emptyList() }

/** What [content] shows is of the story [pack]. */
@Composable
internal fun InStory(pack: String, content: @Composable () -> Unit) {
    val lang = LocalStories.current.firstOrNull { it.id == pack }?.lang ?: LocalStoryLang.current
    CompositionLocalProvider(LocalStoryLang provides lang, content = content)
}

/**
 * [text] of a story, marked with its language for a screen reader, also English on a device with another one.
 */
@Composable
internal fun story(text: String, lang: String = LocalStoryLang.current): AnnotatedString =
    buildAnnotatedString {
        withStyle(SpanStyle(localeList = LocaleList(lang))) { append(text) }
    }

@Composable
internal fun SagaHeading(text: String) = SagaHeading(AnnotatedString(text))

@Composable
internal fun SagaHeading(text: AnnotatedString) {
    Text(
        text,
        color = OptiRootTokens.Ink,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun SagaBody(text: String) = SagaBody(AnnotatedString(text))

@Composable
internal fun SagaBody(text: AnnotatedString) {
    Text(text, color = OptiRootTokens.Ink, fontSize = 16.sp)
}

@Composable
internal fun SagaNote(text: String, modifier: Modifier = Modifier) = SagaNote(AnnotatedString(text), modifier)

@Composable
internal fun SagaNote(text: AnnotatedString, modifier: Modifier = Modifier) {
    Text(text, color = OptiRootTokens.Muted, fontSize = 13.sp, modifier = modifier)
}

/**
 * A story picture by name; nothing when there is no such picture. The Lantern Road's are drawables, those of
 * another [pack] the files of its package. "" = no story, as the Lantern Road.
 */
@Composable
internal fun SagaPicture(name: String?, alt: String?, modifier: Modifier = Modifier.fillMaxWidth(), pack: String = LANTERN_ROAD) {
    if (name.isNullOrEmpty()) return
    if (pack != LANTERN_ROAD && pack.isNotEmpty()) {
        val files = packFiles() ?: return
        // key: another picture, or a new version of the story, starts empty.
        key(pack, name, files.info(pack)?.manifest?.version) {
            val bytes by produceState<ByteArray?>(null) { value = files.picture(pack, "art/$name.webp") }
            SagaBytesPicture(bytes, alt, modifier)
        }
        return
    }
    val context = LocalContext.current
    val resources = context.resources
    val id = remember(name) { resources.getIdentifier(name, "drawable", context.packageName) }
    val size = remember(id) { if (id == 0) null else pictureSize(resources, id) }
    if (size == null) return
    key(id) { FramedPicture(size, alt, modifier) { decodePicture(resources, id, it) } }
}

/** A picture whose file is in memory; nothing without bytes or when they are no picture. */
@Composable
internal fun SagaBytesPicture(bytes: ByteArray?, alt: String?, modifier: Modifier = Modifier.fillMaxWidth()) {
    if (bytes == null) return
    val size = remember(bytes) { pictureSize(bytes) } ?: return
    key(bytes) { FramedPicture(size, alt, modifier) { decodePicture(bytes, size, it) } }
}

/** Keeps the place of a picture of [size] free and decodes it off the main thread, for the width it gets. */
@Composable
private fun FramedPicture(size: IntSize, alt: String?, modifier: Modifier, decode: (width: Int) -> ImageBitmap?) {
    var width by remember { mutableIntStateOf(0) }
    val bitmap by produceState<ImageBitmap?>(null, width) {
        if (width > 0) withContext(Dispatchers.IO) { decode(width) }?.let { value = it }
    }
    Box(
        modifier
            .aspectRatio(size.width / size.height.toFloat())
            .clip(CardShape)
            .onSizeChanged { width = it.width }
            .then(
                if (alt == null) Modifier
                else Modifier.semantics {
                    contentDescription = alt
                    role = Role.Image
                },
            ),
    ) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillWidth) }
    }
}

private fun pictureSize(bytes: ByteArray): IntSize? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return if (bounds.outWidth > 0 && bounds.outHeight > 0) IntSize(bounds.outWidth, bounds.outHeight) else null
}

private fun decodePicture(bytes: ByteArray, size: IntSize, width: Int): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inSampleSize = ZoomMath.inSampleSize(size.width, size.height, width, 1) }
    return try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (e: OutOfMemoryError) {
        null
    }
}

/** Reads only the header of the file. Null when [id] is no bitmap. */
private fun pictureSize(resources: Resources, id: Int): IntSize? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
    BitmapFactory.decodeResource(resources, id, bounds)
    return if (bounds.outWidth > 0 && bounds.outHeight > 0) IntSize(bounds.outWidth, bounds.outHeight) else null
}

/** At least [width] wide where the file is, and less than twice that. Null when it cannot be read or memory is short. */
internal fun decodePicture(resources: Resources, id: Int, width: Int): ImageBitmap? {
    val size = pictureSize(resources, id) ?: return null
    val options = BitmapFactory.Options().apply {
        inScaled = false
        inSampleSize = ZoomMath.inSampleSize(size.width, size.height, width, 1)
    }
    return try {
        BitmapFactory.decodeResource(resources, id, options)?.asImageBitmap()
    } catch (e: OutOfMemoryError) {
        null
    }
}

internal fun className(id: String?): String = id?.replaceFirstChar { it.uppercase() }.orEmpty()

internal fun virtueLabel(id: String?): String = Virtue.of(id)?.label.orEmpty()

/** The files of the story packages, as far as the screens read them. */
internal class PackFiles(
    val picture: suspend (pack: String, path: String) -> ByteArray?,
    val info: (pack: String) -> PackInfo?,
    /** Emits when other files are installed. */
    val changes: Flow<Any?> = emptyFlow(),
)

/** Set by tests; the app reads its own store. */
internal val LocalPackFiles = staticCompositionLocalOf<PackFiles?> { null }

@Composable
internal fun packFiles(): PackFiles? {
    LocalPackFiles.current?.let { return it }
    val store = (LocalContext.current.applicationContext as? QuestaApplication)?.packStore ?: return null
    return remember(store) { PackFiles(store::picture, store::info, store.books) }
}

/**
 * The two words a story has for what the game shows. [lantern]: only the Lantern Road has one,
 * so only its texts name it.
 */
internal class SagaWords(
    val opponent: String,
    val road: String,
    val lantern: Boolean = false,
    /** Null without files. */
    private val files: PackInfo? = null,
) {
    /** [word] = opponent or road. */
    operator fun get(word: String): String = when (word) {
        "opponent" -> opponent
        else -> road
    }

    /** The number forms of [word] in another language, or null when the story does not give them. */
    fun forms(word: String, lang: String): Forms? = files?.wordForms(word, lang)

    companion object {
        val ROAD = SagaWords("Shade", "road", lantern = true)

        /** "" = no story chosen: the texts stay as they were before there were packages. */
        fun of(pack: String, words: Map<String, String>, files: PackInfo? = null): SagaWords =
            if (pack == LANTERN_ROAD || pack.isEmpty()) ROAD
            else SagaWords(words["opponent"] ?: "opponent", words["road"] ?: "road", files = files)
    }
}

internal fun capital(word: String): String = word.replaceFirstChar { it.uppercase() }

/** The word with "a" or "an" before it. */
internal fun withArticle(word: String): String =
    (if (word.firstOrNull()?.lowercaseChar() in listOf('a', 'e', 'i', 'o', 'u')) "an " else "a ") + word

/** The words of [pack] as its files here give them. */
internal fun PackFiles?.words(pack: String): SagaWords =
    this?.info?.invoke(pack).let { SagaWords.of(pack, it?.manifest?.words.orEmpty(), it) }

@Composable
internal fun sagaWords(pack: String): SagaWords = packFiles().words(pack)

/** The title of a story as the screens name it, also without its book. */
internal fun SagaView.storyTitle(say: ScreenText): String =
    book?.title?.ifEmpty { null } ?: if (pack == LANTERN_ROAD) say("The Lantern Road") else title.ifEmpty { say("This story") }
