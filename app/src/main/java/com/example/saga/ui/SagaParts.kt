package com.example.saga.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.saga.Virtue
import com.example.ui.attachments.ZoomMath
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.OptiDims
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val CardShape = RoundedCornerShape(OptiDims.CARD_RADIUS.dp)

@Composable
internal fun SagaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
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
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

/** A panel with the card look of the app. */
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

@Composable
internal fun SagaHeading(text: String) {
    Text(
        text,
        color = OptiRootTokens.Ink,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun SagaBody(text: String) {
    Text(text, color = OptiRootTokens.Ink, fontSize = 16.sp)
}

@Composable
internal fun SagaNote(text: String, modifier: Modifier = Modifier) {
    Text(text, color = OptiRootTokens.Muted, fontSize = 13.sp, modifier = modifier)
}

/**
 * A story picture by drawable name; nothing when there is no such picture. Only its size is read
 * here. It is decoded off the main thread, for the width it gets, into a place that is kept free.
 */
@Composable
internal fun SagaPicture(name: String?, alt: String?, modifier: Modifier = Modifier.fillMaxWidth()) {
    if (name.isNullOrEmpty()) return
    val context = LocalContext.current
    val resources = context.resources
    val id = remember(name) { resources.getIdentifier(name, "drawable", context.packageName) }
    val size = remember(id) { if (id == 0) null else pictureSize(resources, id) }
    if (size == null) return
    // key: another picture starts empty, never with the last one.
    key(id) {
        var width by remember { mutableIntStateOf(0) }
        val bitmap by produceState<ImageBitmap?>(null, width) {
            if (width > 0) withContext(Dispatchers.IO) { decodePicture(resources, id, width) }?.let { value = it }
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
