package com.example.ui

import com.example.text.AppText
import com.example.text.trKey
import com.example.text.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.EditSheetColors as C

/*
 * Option C task edit sheet: small styled building blocks shared by TaskEditSheet and the
 * reminder section. Colours are the exact mockup values in [C]; no Material default colours.
 */

internal val DAY_LETTERS = listOf("S", "M", "T", "W", "T", "F", "S")
internal val DAY_NAMES = listOf(
    trKey("Sunday"), trKey("Monday"), trKey("Tuesday"), trKey("Wednesday"), trKey("Thursday"), trKey("Friday"), trKey("Saturday")
)
// Other languages have their own letter; English shows [DAY_LETTERS].
private val DAY_LETTER_KEYS = listOf(
    trKey("day1|Sun"), trKey("day1|Mon"), trKey("day1|Tue"), trKey("day1|Wed"), trKey("day1|Thu"), trKey("day1|Fri"), trKey("day1|Sat")
)

/** Dark box: #1D1233, 1dp line border, radius 16, padding 12/14. */
@Composable
internal fun DarkBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(C.Box)
            .border(1.dp, C.Line, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content
    )
}

/** Uppercase section caption, 11sp Bold, muted, ~0.08em letter spacing. */
@Composable
internal fun SectionCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.88.sp,
        color = C.Muted,
        modifier = modifier
    )
}

/** A Switch with the mockup colours. [onColor] is the "on" track. */
@Composable
internal fun EditSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onColor: Color = C.Accent,
    compact: Boolean = false,
) {
    val colors = SwitchDefaults.colors(
        checkedThumbColor = C.OnAccent,
        checkedTrackColor = onColor,
        checkedBorderColor = onColor,
        checkedIconColor = onColor,
        uncheckedThumbColor = C.Muted,
        uncheckedTrackColor = C.Line,
        uncheckedBorderColor = C.Line,
        uncheckedIconColor = C.Line,
    )
    if (!compact) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, colors = colors, modifier = modifier)
        return
    }
    // Tiles are narrow: draw the switch at 80% inside a 44x28 slot.
    Box(Modifier.size(44.dp, 28.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = colors,
                modifier = modifier.requiredSize(52.dp, 32.dp).scale(0.8f)
            )
        }
    }
}

/** Segmented control: track #1D1233 r12 pad 4; selected segment accent fill, #1D1233 text. */
@Composable
internal fun Segmented(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String? = null,
    compact: Boolean = false,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(C.Box)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { (key, label) ->
            val on = key == selected
            val seg = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(if (on) C.Accent else Color.Transparent)
                .selectable(selected = on, role = Role.Tab) { onSelect(key) }
                .heightIn(min = if (compact) 32.dp else 36.dp)
                .let { m -> if (tagPrefix != null) m.testTag("$tagPrefix$key") else m }
            Box(
                modifier = if (compact) seg.padding(horizontal = 10.dp) else Modifier.weight(1f).then(seg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (on) C.OnAccent else C.Muted,
                    maxLines = 1
                )
            }
        }
    }
}

/** Seven round 40dp day chips spread across the width, 44dp touch targets. */
@Composable
internal fun DayChips(days: List<Boolean>, onToggle: (Int) -> Unit, tagPrefix: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        DAY_LETTERS.forEachIndexed { i, english ->
            val on = days.getOrElse(i) { false }
            val letter = if (AppText.lang == "en") english else tr(DAY_LETTER_KEYS[i])
            val dayName = tr(DAY_NAMES[i])
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .toggleable(
                        value = on,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = false, radius = 22.dp),
                        role = Role.Checkbox
                    ) { onToggle(i) }
                    .semantics { contentDescription = dayName }
                    .testTag("$tagPrefix$i"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (on) C.Accent else Color.Transparent)
                        .border(1.dp, if (on) C.Accent else C.Line, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(letter, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (on) C.OnAccent else C.Muted)
                }
            }
        }
    }
}

/** Value pill (time / date): height 34, radius 10, #1D1233 fill, line border, 13sp SemiBold ink. */
@Composable
internal fun ValuePill(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = C.Ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(C.Box)
                .border(1.dp, C.Line, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}
