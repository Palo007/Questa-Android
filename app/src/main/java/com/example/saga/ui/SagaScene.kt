package com.example.saga.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.saga.ChoiceView
import com.example.saga.Odds
import com.example.saga.OpenScene
import com.example.saga.SagaBook
import com.example.saga.SagaContent
import com.example.saga.SagaEngine
import com.example.saga.SagaView
import com.example.saga.SceneResult
import com.example.saga.shared.ref
import com.example.ui.theme.OptiRootTokens

/** The scene on the table: its text and choices, or the result once a choice is made. */
@Composable
internal fun ScenePage(open: OpenScene, view: SagaView, book: SagaBook, actions: SagaActions, toRoad: () -> Unit) {
    val scene = open.scene
    val result = open.result
    SagaPicture(scene.picture, scene.pictureAlt, pack = view.pack)
    open.stageTitle?.let { SagaNote(story(it)) }
    SagaHeading(story(scene.title))
    if (result != null) {
        ResultPart(scene.id, result, view, book) {
            actions.finishScene()
            toRoad()
        }
        return
    }
    SagaBody(story(scene.text))

    // Typed lines survive a rotation and leaving the page; a blank one stands for the default.
    val typed = scene.inputs.associate { input ->
        // By pack: two stories may use the same ids.
        key(view.pack, scene.id, input.key) {
            val draft = ref(view.pack, "${scene.id}/${input.key}")
            var value by rememberSaveable { mutableStateOf(actions.drafts[draft].orEmpty()) }
            OutlinedTextField(
                value = value,
                onValueChange = {
                    value = it.take(input.maxLength)
                    actions.drafts[draft] = value
                },
                label = { Text(story(input.prompt)) },
                placeholder = { Text(story(input.default)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("saga_input_${input.key}"),
            )
            input.key to value   // empty stays empty: the game saves the English default
        }
    }

    open.choices.forEach { c ->
        key(view.pack, scene.id, c.choice.id) {
            ChoiceCard(c, open.skillReady, book.classInfo(view.classId)?.skill, open.ally) { useSkill, useAlly ->
                (if (useAlly) actions.chooseWithAlly else actions.choose)(c.choice.id, useSkill, typed)
            }
        }
    }
}

/** Null for the targets between: a story may use any. */
internal fun targetWord(target: Int): String? = when (target) {
    7 -> "Easy"
    9 -> "Fair"
    11 -> "Hard"
    13 -> "Perilous"
    else -> null
}

internal fun oddsText(o: Odds): String = "Triumph ${o.triumph}%, at a cost ${o.cost}%, setback ${o.setback}%"

@Composable
private fun ChoiceCard(
    c: ChoiceView,
    skillReady: Boolean,
    skill: String?,
    ally: String?,
    onPick: (useSkill: Boolean, useAlly: Boolean) -> Unit,
) {
    val choice = c.choice
    val tag = Modifier.testTag("saga_choice_${choice.id}")
    if (c.locked) {
        SagaCard(tag.heightIn(min = 48.dp).clickable(enabled = false, role = Role.Button) {}) {
            Text(story(choice.text), color = OptiRootTokens.Muted)
            val hint = choice.lockedHint
            if (hint != null) SagaNote(story(hint, before = "Locked: ")) else SagaNote("Locked: something you do not have yet")
        }
        return
    }
    var wantSkill by rememberSaveable { mutableStateOf(false) }
    var wantAlly by rememberSaveable { mutableStateOf(true) }
    val roll = choice.roll
    val canBoost = roll != null && skillReady && c.oddsWithSkill != null
    val useSkill = canBoost && wantSkill
    val useAlly = roll != null && ally != null && wantAlly
    val bonus = c.bonus + (if (useSkill) SagaEngine.SKILL_BONUS else 0) + if (useAlly) SagaEngine.ALLY_BONUS else 0
    val odds = if (roll != null && useAlly) SagaEngine.odds(roll.target, bonus) else if (useSkill) c.oddsWithSkill else c.odds
    val sum = "${virtueLabel(roll?.virtue)} +$bonus" + if (c.gear > 0) " (gear +${c.gear})" else ""
    val word = roll?.let { targetWord(it.target) }

    SagaCard(
        tag
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { onPick(useSkill, useAlly) },
        border = OptiRootTokens.Accent,
    ) {
        Text(story(choice.text), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        if (roll != null && odds != null) {
            SagaNote(sum)
            SagaNote("Target ${roll.target}" + word?.let { " ($it)" }.orEmpty())
            OddsBar(odds)
            SagaNote(oddsText(odds))
        }
    }
    if (canBoost) {
        val boost = ": +${SagaEngine.SKILL_BONUS} on this roll, once per chapter"
        BoostRow(
            if (skill != null) story(skill, after = boost) else AnnotatedString("Class skill$boost"),
            wantSkill, "saga_skill_${choice.id}",
        ) { wantSkill = it }
    }
    if (roll != null && ally != null) {
        BoostRow(
            AnnotatedString("$ally stands with you: +${SagaEngine.ALLY_BONUS} on this roll, once per stage"),
            wantAlly, "saga_ally_${choice.id}",
        ) { wantAlly = it }
    }
}

/** A switch under a roll: the skill, or the task that stands with the hero. */
@Composable
private fun BoostRow(text: AnnotatedString, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Switch(checked = on, onCheckedChange = null)
        SagaNote(text, Modifier.weight(1f))
    }
}

@Composable
private fun OddsBar(o: Odds) {
    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).clearAndSetSemantics {}) {
        listOf(o.triumph to OptiRootTokens.Green, o.cost to OptiRootTokens.Gold, o.setback to OptiRootTokens.Orange)
            .filter { it.first > 0 }
            .forEach { (share, color) -> Box(Modifier.weight(share.toFloat()).height(8.dp).background(color)) }
    }
}

@Composable
private fun ResultPart(sceneId: String, result: SceneResult, view: SagaView, book: SagaBook, onContinue: () -> Unit) {
    if (result.choiceText.isNotEmpty()) SagaNote(story(result.choiceText, before = "You chose: "))
    result.tier?.let { tier ->
        Dice(sceneId, result)
        val total = result.die1 + result.die2 + result.bonus
        val line = "${result.die1} + ${result.die2} + ${result.bonus} = $total, target ${result.target}"
        Text(
            line,
            color = OptiRootTokens.Ink,
            modifier = Modifier.testTag("saga_sum").semantics {
                contentDescription = "Dice ${result.die1} and ${result.die2}, plus ${result.bonus}, " +
                    "makes $total. Target ${result.target}."
            },
        )
        result.ally?.let { SagaNote("$it stood with you: +${SagaEngine.ALLY_BONUS}") }
        SagaHeading(tier.label)
    }
    SagaBody(story(result.outcome.text))
    result.outcome.memories.mapNotNull(book::memoryLine).forEach {
        SagaCard(border = OptiRootTokens.Gold) {
            SagaNote("New memory")
            SagaBody(story(SagaContent.fill(it, view.words)))
        }
    }
    result.outcome.items.mapNotNull(book::item).forEach {
        SagaCard(border = OptiRootTokens.Gold) {
            SagaNote("New item")
            SagaPicture(it.picture, SagaContent.fill(it.name, view.words), pack = view.pack)
            SagaBody(story(SagaContent.fill(it.name, view.words)))
            SagaNote(story(SagaContent.fill(it.text, view.words)))
        }
    }
    SagaButton("Continue", onContinue, Modifier.fillMaxWidth().testTag("saga_continue"))
}

/** Two dice with a short tumble, skipped when the system has animations switched off. */
@Composable
private fun Dice(sceneId: String, result: SceneResult) {
    val context = LocalContext.current
    val still = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val turn = remember(sceneId, result.choiceId) { Animatable(if (still) 0f else 360f) }
    LaunchedEffect(turn) { if (!still) turn.animateTo(0f, tween(500)) }
    // The sum line below says the same in words.
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.clearAndSetSemantics {}) {
        Die(result.die1, Modifier.graphicsLayer { rotationZ = turn.value })
        Die(result.die2, Modifier.graphicsLayer { rotationZ = -turn.value })
    }
}

@Composable
private fun Die(face: Int, modifier: Modifier) {
    Canvas(modifier.size(56.dp)) {
        drawRoundRect(OptiRootTokens.Ink, cornerRadius = CornerRadius(10.dp.toPx()))
        val lo = 0.25f
        val mid = 0.5f
        val hi = 0.75f
        val pips = buildList {
            if (face % 2 == 1) add(mid to mid)
            if (face >= 2) { add(lo to lo); add(hi to hi) }
            if (face >= 4) { add(hi to lo); add(lo to hi) }
            if (face == 6) { add(lo to mid); add(hi to mid) }
        }
        pips.forEach { (x, y) -> drawCircle(OptiRootTokens.Bg, 5.dp.toPx(), Offset(size.width * x, size.height * y)) }
    }
}
