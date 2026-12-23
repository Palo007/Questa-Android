package com.example.saga.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.saga.Virtue
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.OptiDims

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

/** A story picture by drawable name; nothing when there is no such drawable. */
@Composable
internal fun SagaPicture(name: String?, alt: String?, modifier: Modifier = Modifier.fillMaxWidth()) {
    if (name.isNullOrEmpty()) return
    val context = LocalContext.current
    val id = remember(name) { context.resources.getIdentifier(name, "drawable", context.packageName) }
    if (id == 0) return
    Image(
        painterResource(id),
        contentDescription = alt,
        contentScale = ContentScale.FillWidth,
        modifier = modifier.clip(CardShape),
    )
}

internal fun className(id: String?): String = id?.replaceFirstChar { it.uppercase() }.orEmpty()

internal fun virtueLabel(id: String?): String = Virtue.of(id)?.label.orEmpty()
