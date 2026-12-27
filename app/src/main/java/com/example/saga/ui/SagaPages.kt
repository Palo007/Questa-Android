package com.example.saga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.entities.TagEntity
import com.example.saga.SagaBook
import com.example.saga.SagaContent
import com.example.saga.SagaEngine
import com.example.saga.SagaView
import com.example.saga.Virtue
import com.example.ui.theme.OptiRootTokens

@Composable
internal fun ClassPage(suggested: String?, view: SagaView, book: SagaBook, onConfirm: (String) -> Unit) {
    var picked by rememberSaveable(suggested) { mutableStateOf(suggested) }
    SagaHeading("Who sets out?")
    book.classes.forEach { info ->
        val selected = picked == info.id
        SagaCard(
            Modifier
                .testTag("saga_class_${info.id}")
                .selectable(selected = selected, role = Role.RadioButton) { picked = info.id },
            border = if (selected) OptiRootTokens.Gold else OptiRootTokens.Line,
        ) {
            Text(className(info.id), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            if (info.id == suggested) Text("Suggested for you", color = OptiRootTokens.Gold)
            if (selected) SagaNote("Selected")
            SagaBody(story(SagaContent.fill(info.line, view.words)))
            SagaNote("Virtue: ${virtueLabel(info.virtue)}")
            SagaNote(story(SagaContent.fill(info.fit, view.words)))
            SagaNote(story(info.skill, after = ": adds ${SagaEngine.SKILL_BONUS} to one roll per chapter"))
        }
    }
    val choice = picked
    SagaButton(
        if (choice == null) "Pick a class" else "Walk as ${className(choice)}",
        { if (choice != null) onConfirm(choice) },
        Modifier.fillMaxWidth().testTag("saga_class_confirm"),
        enabled = choice != null,
    )
}

@Composable
internal fun HeroPage(view: SagaView, book: SagaBook, tags: List<TagEntity>, actions: SagaActions) {
    // The class may come from another story, or no story is played now.
    val info = SagaContent.classOf(book, view.classId)
    val words = sagaWords(view.pack)
    SagaHeading(if (view.classId == null) "Your hero" else className(view.classId))
    HeroFigure(view.gear)
    if (info == null) {
        SagaNote("Your class is chosen at the end of the prologue.")
    } else {
        SagaBody(story(SagaContent.fill(info.line, view.words)))
        SagaNote("To change it, use the Orb of Rebirth on the Rewards tab.")
    }

    SagaHeading("Virtues")
    Virtue.entries.forEach { v ->
        SagaCard {
            Text(
                "${v.label} ${view.virtues[v] ?: 0} of ${SagaEngine.VIRTUE_MAX}",
                color = OptiRootTokens.Ink,
                fontWeight = FontWeight.Bold,
            )
            val full = (view.virtues[v] ?: 0) >= SagaEngine.VIRTUE_MAX
            val done = view.virtueProgress[v] ?: 0
            val need = SagaEngine.CREDITS_PER_VIRTUE_POINT
            if (!full) {
                SagaNote("$done of $need tasks to the next point")
                Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(OptiRootTokens.Line).clearAndSetSemantics {}) {
                    if (done > 0) Box(Modifier.fillMaxWidth(done / need.toFloat()).height(6.dp).background(OptiRootTokens.Gold))
                }
            }
            view.fedBy[v].orEmpty().takeIf { it.isNotEmpty() }?.let { SagaNote("Fed most by: ${it.joinToString(", ")}") }
            if (info?.virtue == v.id) SagaNote("Your class virtue: tasks without a link feed it too.")
        }
    }

    SagaHeading("Your habits and dailies")
    if (view.tasks.isEmpty()) {
        SagaNote("You have no habits or dailies yet.")
    } else {
        SagaNote("Optional: tap a task to pick the virtue it feeds from now on. This wins over its tags.")
    }
    var openTask by rememberSaveable { mutableStateOf<String?>(null) }
    view.tasks.forEach { task ->
        key(task.id) {
            val open = openTask == task.id
            LinkCard(task.title, "saga_task_${task.id}", view.taskLinks[task.id], "By its tags or your class", open, { openTask = if (open) null else task.id }) {
                VirtuePicker(task.title, "saga_tasklink_${task.id}", view.taskLinks[task.id]) { actions.linkTask(task.id, it) }
            }
        }
    }

    SagaHeading("Your tags")
    if (tags.isEmpty()) {
        SagaNote("You have no tags yet. Linking tags to virtues is optional.")
    } else {
        SagaNote("Optional: tap a tag to pick the virtue it feeds.")
    }
    var openTag by rememberSaveable { mutableStateOf<String?>(null) }
    tags.forEach { tag ->
        key(tag.id) {
            val open = openTag == tag.id
            LinkCard(tag.name, "saga_tag_${tag.id}", view.tagLinks[tag.id], "Not linked", open, { openTag = if (open) null else tag.id }) {
                VirtuePicker(tag.name, "saga_link_${tag.id}", view.tagLinks[tag.id]) { actions.linkTag(tag.id, it) }
            }
        }
    }

    SagaHeading("Memories")
    if (view.memories.isEmpty()) SagaNote("None yet. The ${words.road} gives them.")
    view.memories.mapNotNull(book::memoryLine).forEach { SagaCard { SagaBody(story(SagaContent.fill(it, view.words))) } }

    SagaHeading("Items")
    if (view.items.isEmpty()) SagaNote("Your pockets are light for now.")
    view.items.mapNotNull(book::item).forEach { item ->
        SagaCard {
            SagaPicture(item.picture, SagaContent.fill(item.name, view.words), pack = view.pack)
            Text(story(SagaContent.fill(item.name, view.words)), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaNote(story(SagaContent.fill(item.text, view.words)))
        }
    }
}

/** One task or tag and what it feeds. Its picker is only there after a tap, so a long list opens fast. */
@Composable
private fun LinkCard(name: String, tag: String, linked: String?, unlinked: String, open: Boolean, onTap: () -> Unit, picker: @Composable () -> Unit) {
    SagaCard {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = if (open) "Close" else "Pick a virtue", onClick = onTap)
                .testTag(tag),
        ) {
            Text(name, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaNote(Virtue.of(linked)?.let { "Feeds ${it.label}" } ?: unlinked)
        }
        if (open) picker()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VirtuePicker(name: String, tag: String, linked: String?, onPick: (virtueId: String?) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        (listOf<Virtue?>(null) + Virtue.entries).forEach { v ->
            val selected = linked == v?.id
            val label = v?.label ?: "None"
            Text(
                if (selected) "[$label]" else label,
                color = if (selected) OptiRootTokens.Gold else OptiRootTokens.Muted,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .testTag("${tag}_${v?.id ?: "none"}")
                    .selectable(selected = selected, role = Role.RadioButton) { onPick(v?.id) }
                    .heightIn(min = 48.dp)
                    .widthIn(min = 72.dp)
                    .wrapContentHeight()
                    .semantics { contentDescription = "$name: $label" },
            )
        }
    }
}

@Composable
internal fun ChroniclePage(view: SagaView) {
    val words = sagaWords(view.pack)
    SagaHeading("Chronicle")
    if (view.chronicle.isEmpty()) SagaNote("Your story starts with the first choice.")
    view.chronicle.forEach { entry ->
        SagaCard {
            Text(story(entry.title), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaNote(story(entry.choiceText, before = "You chose: "))
            entry.tier?.let { SagaNote(it.label) }
            SagaBody(story(entry.resultText))
        }
    }
    if (view.fallen.isNotEmpty()) SagaHeading("${capital(words.opponent)}s that fell")
    view.fallen.forEach { shade ->
        SagaCard {
            Text(story(shade.name), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaBody(story(shade.text))
        }
    }
    if (view.finds.isNotEmpty()) SagaHeading("Found on the ${words.road}")
    view.finds.forEach { SagaCard { SagaBody(story(it)) } }
}
