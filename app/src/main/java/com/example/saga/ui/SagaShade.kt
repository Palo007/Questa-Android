package com.example.saga.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.saga.Collected
import com.example.saga.NextStep
import com.example.saga.SagaView
import com.example.saga.ShadeView
import com.example.saga.TaskRef
import com.example.saga.TodayView
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.OptiDims
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

private val Round = RoundedCornerShape(OptiDims.CARD_RADIUS.dp)

/** How far the Shade is worn down. Read out by the text next to it. */
@Composable
private fun ShadeBar(shade: ShadeView, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(OptiRootTokens.Line).clearAndSetSemantics {},
    ) {
        val part = (shade.damage / shade.health.toFloat()).coerceIn(0f, 1f)
        if (part > 0f) Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(OptiRootTokens.Gold))
    }
}

/** The line above the task lists: the Shade on the road and how the tasks are doing against it. */
@Composable
fun SagaStrip(view: SagaView, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!view.ready) return
    val shade = view.shade
    val words = sagaWords(view.pack)
    val embers = words.embers(view.embers)
    val road = if (words.lantern) "Lantern Road" else words.road
    val why = (view.next as? NextStep.None)?.why
    val line = when {
        why != null -> AnnotatedString(noStoryTexts(why, view.storyTitle(), view.pack).first)
        shade == null -> AnnotatedString(if (view.walked >= view.roadLength) "The $road goes on" else "The $road is open")
        else -> story(shade.name, after = if (shade.fallen) " has fallen. The way is open." else "", lang = view.lang)
    }
    val state = if (shade != null && !shade.fallen) "${shade.damage} of ${counted(shade.health, "strike")}" else ""
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(Round)
            .background(OptiRootTokens.Panel)
            .border(OptiDims.CARD_BORDER.dp, OptiRootTokens.Line, Round)
            .clickable(role = Role.Button, onClickLabel = if (words.lantern) "Open The Lantern Road" else "Open ${view.book?.title ?: "Stories"}", onClick = onClick)
            .testTag("saga_strip")
            .semantics(mergeDescendants = true) {
                // As text, for a content description can't say its language.
                text = line + AnnotatedString(listOf(state, embers).filter { it.isNotEmpty() }.joinToString("") { ", $it" })
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (shade != null) SagaPicture(shade.picture, null, Modifier.width(30.dp), view.pack)
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    line, color = OptiRootTokens.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (shade != null && !shade.fallen) {
                    Text("${shade.damage}/${shade.health}", color = OptiRootTokens.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (shade != null && !shade.fallen) ShadeBar(shade)
        }
        // A story may have a long word here; the name beside it needs the room.
        Text(
            if (words.lantern) "\uD83C\uDFEE${view.embers}" else embers,
            color = OptiRootTokens.Gold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 96.dp).clearAndSetSemantics {},
        )
    }
}

/** The Shade on the road page. */
@Composable
internal fun ShadePart(shade: ShadeView, pack: String) {
    SagaCard(Modifier.testTag("saga_shade"), border = if (shade.fallen) OptiRootTokens.Gold else OptiRootTokens.Line) {
        SagaHeading(story(shade.name, after = if (shade.fallen) " has fallen" else ""))
        if (!shade.fallen) {
            ShadeBar(shade)
            SagaNote("${shade.damage} of ${counted(shade.health, "strike")}. It guards the last scene of this stage.")
        }
        SagaPicture(shade.picture, shade.pictureAlt, Modifier.widthIn(max = 180.dp).align(Alignment.CenterHorizontally), pack)
        SagaBody(story(shade.text))
        shade.vow?.let { SagaNote("Your chosen task: $it. It strikes double.") }
    }
}

/** What today's real tasks did, and what the next one can do. */
@Composable
internal fun TodayPart(today: TodayView, shade: ShadeView?, words: SagaWords, canStrike: Boolean = true) {
    SagaHeading("Today")
    SagaCard(Modifier.testTag("saga_today")) {
        if (today.strikes.isEmpty() && canStrike) {
            SagaBody("No strikes yet. Tick a daily, tap + on a habit or finish a to-do.")
        }
        today.strikes.forEach { s ->
            Column {
                Text("${s.title}: ${counted(s.strikes, "strike")}", color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
                if (s.notes.isNotEmpty()) SagaNote(s.notes.joinToString(", ") { it.label }.replaceFirstChar { it.uppercase() })
            }
        }
        today.toNextEmber.let {
            SagaNote(if (it == null) "All of today's ${words.ember}s are lit." else "Next ${words.ember}: ${counted(it, "more task")}.")
        }
        val useful = shade != null && (!shade.fallen || shade.moreToCome)
        if (useful && !today.fullLantern && (today.dailiesLeft ?: 0) > 0) {
            SagaNote("All of today's dailies done gives 3 more strikes. Still open: ${today.dailiesLeft}.")
        }
        today.toFind?.let { SagaNote("Something to find on the ${words.road}: ${counted(it, "more task")}.") }
        if (shade?.fallen == true && shade.moreToCome) SagaNote("Strikes you land now help against the next ${words.opponent}.")
    }
    today.find?.let {
        SagaCard(Modifier.testTag("saga_find"), border = OptiRootTokens.Gold) {
            SagaNote("Found on the ${words.road} today")
            InStory(today.findPack) { SagaBody(story(it)) }
        }
    }
}

@Composable
internal fun StrikeRules(words: SagaWords) {
    SagaCard(Modifier.testTag("saga_rules")) {
        Text("Your tasks light this ${words.road}", color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaBody(
            "Every stage has ${withArticle(words.opponent)} in the way. Finishing your real tasks wears it down. " +
                "They also give ${words.ember}s, and ${withArticle(words.ember)} opens the next scene.",
        )
        SagaNote("+ on a habit: 1 strike, up to 3 a day")
        SagaNote("A daily: 2 strikes, or 3 with a 7-day streak")
        SagaNote("A to-do: 3 strikes")
        SagaNote("Something long avoided: 1 more")
        SagaNote("All of today's dailies: 3 more")
        SagaNote("Missing a day costs nothing here. Habits with the difficulty Log do not strike.")
    }
}

/** Optional: one habit or daily that strikes double until the stage ends. */
@Composable
internal fun VowPart(tasks: List<TaskRef>, onVow: (taskId: String) -> Unit) {
    if (tasks.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    SagaButton(
        if (open) "Not now" else "Choose a task that strikes double",
        { open = !open },
        Modifier.fillMaxWidth().testTag("saga_vow"),
        primary = false,
    )
    if (!open) return
    SagaCard {
        SagaNote("Pick the habit or daily that matters most in this stage. It stays until the stage ends. Not doing it costs nothing.")
        tasks.forEach { t ->
            key(t.id) {
                val on = picked == t.id
                Text(
                    if (on) "[${t.title}]" else t.title,
                    color = if (on) OptiRootTokens.Gold else OptiRootTokens.Ink,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .testTag("saga_vow_${t.id}")
                        .fillMaxWidth()
                        .selectable(selected = on, role = Role.RadioButton) { picked = t.id }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 12.dp)
                        .semantics { contentDescription = "${t.title}, ${t.type}" },
                )
            }
        }
        SagaButton(
            "This one",
            { picked?.let(onVow); open = false },
            Modifier.fillMaxWidth().testTag("saga_vow_confirm"),
            enabled = tasks.any { it.id == picked },
        )
    }
}

/** The one short message after a task, or null when there is nothing to say. */
internal fun chipText(c: Collected, words: SagaWords = SagaWords.of(c.pack, emptyMap())): String? {
    val parts = mutableListOf<String>()
    if (c.embers > 0) parts += "+${words.embers(c.embers)}"
    val name = c.shadeName
    if (name != null && c.fell) {
        parts += "$name has fallen!"
    } else if (name != null && c.strikes > 0) {
        val full = if (c.fullLantern) "All dailies done! " else ""
        val target = if (c.forNext) " for the next ${words.opponent}" else ", $name ${c.damage}/${c.health}"
        parts += full + counted(c.strikes, "strike") + target
    }
    if (c.find) parts += "A find on the ${words.road}"
    return if (parts.isEmpty()) null else parts.joinToString("\n")
}

/** Shows each message for a moment; a newer one replaces it. */
@Composable
fun SagaChipHost(chips: Flow<Collected>, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(0) }
    var visible by remember { mutableStateOf(false) }
    val files = packFiles()
    LaunchedEffect(chips) {
        chips.collect { c ->
            chipText(c, files.words(c.pack))?.let {
                text = it
                visible = true
                shown++
            }
        }
    }
    LaunchedEffect(shown) {
        if (shown > 0) {
            delay(CHIP_MS)
            visible = false
        }
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
        Text(
            text,
            color = OptiRootTokens.Gold,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(Round)
                .background(OptiRootTokens.Panel)
                .border(OptiDims.CARD_BORDER.dp, OptiRootTokens.Gold, Round)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("saga_chip")
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

private const val CHIP_MS = 2_800L
