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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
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
    val words = sagaWords(view.pack)
    // A newcomer is invited first; the Shade stands there from the first count on.
    val invite = words.lantern && view.isFresh(view.book)
    val shade = view.shade.takeUnless { invite }
    val say = screenText(words)
    val embers = say.n("{n} spark", "{n} sparks", view.embers)
    val why = (view.next as? NextStep.None)?.why
    val line = when {
        why != null -> AnnotatedString(noStoryTexts(say, why, view.storyTitle(say), view.pack).first)
        shade == null -> {
            val goesOn = view.walked >= view.roadLength
            AnnotatedString(
                when {
                    invite -> say("Your tasks can light a road. See how.")
                    words.lantern -> say(if (goesOn) "The Lantern Road goes on" else "The Lantern Road is open")
                    else -> say(if (goesOn) "The {road} goes on" else "The {road} is open")
                },
            )
        }
        shade.fallen -> say.styled("{name} has fallen. The way is open.", "name" to story(shade.name, lang = view.lang))
        else -> story(shade.name, lang = view.lang)
    }
    val state =
        if (shade != null && !shade.fallen) say.n("{damage} of {n} strike", "{damage} of {n} strikes", shade.health, "damage" to shade.damage)
        else ""
    val openLabel =
        if (words.lantern) say("Open The Lantern Road")
        else say("Open {title}", "title" to (view.book?.title ?: say("Stories")))
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(Round)
            .background(OptiRootTokens.Panel)
            .border(OptiDims.CARD_BORDER.dp, OptiRootTokens.Line, Round)
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onClick)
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
        Text(
            "\u2728${view.embers}",
            color = OptiRootTokens.Gold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 96.dp).clearAndSetSemantics {},
        )
    }
}

/** The Shade on the road page. */
@Composable
internal fun ShadePart(shade: ShadeView, pack: String) {
    val say = screenText(sagaWords(pack))
    SagaCard(Modifier.testTag("saga_shade"), border = if (shade.fallen) OptiRootTokens.Gold else OptiRootTokens.Line) {
        SagaHeading(if (shade.fallen) say.styled("{name} has fallen", "name" to story(shade.name)) else story(shade.name))
        if (!shade.fallen) {
            ShadeBar(shade)
            SagaNote(
                say.n(
                    "{damage} of {n} strike. It guards the last scene of this stage.",
                    "{damage} of {n} strikes. It guards the last scene of this stage.",
                    shade.health,
                    "damage" to shade.damage,
                ),
            )
        }
        SagaPicture(shade.picture, shade.pictureAlt, Modifier.widthIn(max = 180.dp).align(Alignment.CenterHorizontally), pack)
        SagaBody(story(shade.text))
        shade.vow?.let { SagaNote(say("Your chosen task: {task}. It strikes double.", "task" to it)) }
    }
}

/** What today's real tasks did, and what the next one can do. */
@Composable
internal fun TodayPart(today: TodayView, shade: ShadeView?, words: SagaWords, canStrike: Boolean = true) {
    val say = screenText(words)
    SagaHeading(say("Today"))
    SagaCard(Modifier.testTag("saga_today")) {
        if (today.strikes.isEmpty() && canStrike) {
            SagaBody(say("No strikes yet. Tick a daily, tap + on a habit or finish a to-do."))
        }
        today.strikes.forEach { s ->
            Column {
                val line = say.n("{task}: {n} strike", "{task}: {n} strikes", s.strikes, "task" to s.title)
                Text(line, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
                if (s.notes.isNotEmpty()) SagaNote(capital(s.notes.joinToString(", ") { say(it.label) }))
            }
        }
        today.toNextEmber.let {
            SagaNote(
                if (it == null) say("You have all of today's sparks.")
                else say.n("Next spark: {n} more task.", "Next spark: {n} more tasks.", it),
            )
        }
        val useful = shade != null && (!shade.fallen || shade.moreToCome)
        if (useful && !today.fullLantern && (today.dailiesLeft ?: 0) > 0) {
            SagaNote(say("All of today's dailies done gives 3 more strikes. Still open: {left}.", "left" to (today.dailiesLeft ?: 0)))
        }
        today.toFind?.let {
            SagaNote(say.n("Something to find on the {road}: {n} more task.", "Something to find on the {road}: {n} more tasks.", it))
        }
        if (shade?.fallen == true && shade.moreToCome) SagaNote(say("Strikes you land now help against the next {opponent}."))
    }
    today.find?.let {
        SagaCard(Modifier.testTag("saga_find"), border = OptiRootTokens.Gold) {
            SagaNote(say("Found on the {road} today"))
            InStory(today.findPack) {
                today.finder?.let { f ->
                    SagaPicture(f.name, f.alt, pack = today.findPack)
                    SagaNote(story(today.finderLine))
                }
                SmallPicture(it.picture, today.findPack)
                SagaBody(story(it.text))
            }
        }
    }
}

/** What the game is for, before its rules: the first thing a new player of The Lantern Road reads. */
@Composable
internal fun Welcome(words: SagaWords) {
    val say = screenText(words)
    SagaHeading(say("Your tasks can light a road"))
    SagaPicture("art_scene_waking_road", null)
    SagaBody(say("Ticking off a task is a small thing, and by supper it is mostly forgotten. On The Lantern Road it leaves a light behind. This is a story inside Questa, and only what you really do moves it on."))
    SagaCard(Modifier.testTag("saga_welcome")) {
        SagaPicture("art_item_first_mile_lantern", null, Modifier.width(120.dp).align(Alignment.CenterHorizontally))
        Text(say("A task lights the lantern"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaBody(say("Water the plants, send that email, take the walk. The first task you finish each day brings a spark, and a spark opens the next scene: a minute of reading and a choice that is yours."))
    }
    SagaCard {
        SagaPicture("art_shade_naysayer", null, Modifier.width(140.dp).align(Alignment.CenterHorizontally))
        Text(say("What stops you gets a face"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaBody(say("The fog in your head, the long list of reasons, the word \"later\". On this road they are Shades, and every strike from a finished task wears one down. At the end of each stage your hero picks a new piece of gear."))
    }
    SagaCard {
        SagaPicture("art_scene_x_welcome", null)
        Text(say("The road waits for you"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaBody(say("Miss a day, or a week, and you lose nothing on this road. The first task after a missed day even brings two sparks."))
    }
}

/** Folded: the rules with their numbers and, once the story has begun, the [welcome] again. */
@Composable
internal fun HowItWorks(words: SagaWords, welcome: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    var tapped by remember { mutableStateOf(false) }   // not when the page only comes back unfolded
    val button = remember { BringIntoViewRequester() }
    LaunchedEffect(open) {
        if (!open || !tapped) return@LaunchedEffect
        withFrameNanos {}   // the new text is laid out first, or there is nowhere to scroll to
        // Taller than any screen, so the button goes to the top and the text fills the rest.
        button.bringIntoView(Rect(0f, 0f, 1f, 10_000f))
    }
    val say = screenText(words)
    SagaButton(
        say(if (open) "Hide how this works" else "How this works"),
        { open = !open; tapped = true },
        Modifier.fillMaxWidth().bringIntoViewRequester(button).testTag("saga_how"),
        primary = false,
    )
    if (!open) return
    if (welcome) Welcome(words)
    StrikeRules(words)
}

@Composable
internal fun StrikeRules(words: SagaWords) {
    val say = screenText(words)
    SagaCard(Modifier.testTag("saga_rules")) {
        Text(say("Your tasks light this {road}"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaBody(
            say(
                "Every stage has {an opponent} in the way. Finishing your real tasks wears it down. They also give sparks, " +
                    "and a spark opens the next scene.",
            ),
        )
        SagaNote(say("+ on a habit: 1 strike, up to 3 a day"))
        SagaNote(say("A daily: 2 strikes, or 3 with a 7-day streak"))
        SagaNote(say("A to-do: 3 strikes"))
        SagaNote(say("Something long avoided: 1 more"))
        SagaNote(say("All of today's dailies: 3 more"))
        SagaNote(say("Missing a day costs nothing here. Habits with the difficulty Log do not strike."))
    }
}

/** Optional: one habit or daily that strikes double until the stage ends. */
@Composable
internal fun VowPart(tasks: List<TaskRef>, onVow: (taskId: String) -> Unit) {
    if (tasks.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val say = screenText()
    SagaButton(
        say(if (open) "Not now" else "Choose a task that strikes double"),
        { open = !open },
        Modifier.fillMaxWidth().testTag("saga_vow"),
        primary = false,
    )
    if (!open) return
    SagaCard {
        SagaNote(say("Pick the habit or daily that matters most in this stage. It stays until the stage ends. Not doing it costs nothing."))
        tasks.forEach { t ->
            key(t.id) {
                val on = picked == t.id
                val spoken = "${t.title}, ${say(t.type)}"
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
                        .semantics { contentDescription = spoken },
                )
            }
        }
        SagaButton(
            say("This one"),
            { picked?.let(onVow); open = false },
            Modifier.fillMaxWidth().testTag("saga_vow_confirm"),
            enabled = tasks.any { it.id == picked },
        )
    }
}

/** The one short message after a task, or null when there is nothing to say. [say] has the words of [c]'s story. */
internal fun chipText(c: Collected, say: ScreenText = ScreenText.ENGLISH.of(SagaWords.of(c.pack, emptyMap()))): String? {
    val parts = mutableListOf<String>()
    if (c.embers > 0) parts += say.n("+{n} spark", "+{n} sparks", c.embers)
    val name = c.shadeName
    if (name != null && c.fell) {
        parts += say("{name} has fallen!", "name" to name)
    } else if (name != null && c.strikes > 0) {
        val full = if (c.fullLantern) say("All dailies done!") + " " else ""
        parts += full + if (c.forNext) {
            say.n("{n} strike for the next {opponent}", "{n} strikes for the next {opponent}", c.strikes)
        } else {
            say.n(
                "{n} strike, {name} {damage}/{health}",
                "{n} strikes, {name} {damage}/{health}",
                c.strikes,
                "name" to name,
                "damage" to c.damage,
                "health" to c.health,
            )
        }
    }
    if (c.find) parts += say("A find on the {road}")
    return if (parts.isEmpty()) null else parts.joinToString("\n")
}

/** Shows each message for a moment; a newer one replaces it. */
@Composable
fun SagaChipHost(chips: Flow<Collected>, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(0) }
    var visible by remember { mutableStateOf(false) }
    val files = packFiles()
    // The language may change while the chips are collected.
    val say by rememberUpdatedState(screenText())
    LaunchedEffect(chips) {
        chips.collect { c ->
            chipText(c, say.of(files.words(c.pack)))?.let {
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
