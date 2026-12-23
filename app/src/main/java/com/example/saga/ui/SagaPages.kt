package com.example.saga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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
            SagaBody(SagaContent.fill(info.line, view.words))
            SagaNote("Virtue: ${virtueLabel(info.virtue)}")
            SagaNote(SagaContent.fill(info.fit, view.words))
            SagaNote(
                "${info.skill}: adds ${SagaEngine.SKILL_BONUS} to one roll per chapter",
            )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeroPage(view: SagaView, book: SagaBook, tags: List<TagEntity>, actions: SagaActions) {
    val info = book.classInfo(view.classId)
    SagaHeading(if (view.classId == null) "Your hero" else className(view.classId))
    if (info == null) {
        SagaNote("Your class is chosen at the end of the prologue.")
    } else {
        SagaBody(SagaContent.fill(info.line, view.words))
    }

    SagaHeading("Virtues")
    Virtue.entries.forEach { v ->
        SagaCard {
            Text(
                "${v.label} ${view.virtues[v] ?: 0} of ${SagaEngine.VIRTUE_MAX}",
                color = OptiRootTokens.Ink,
                fontWeight = FontWeight.Bold,
            )
            val rule = "Grows by 1 with every ${SagaEngine.CREDITS_PER_VIRTUE_POINT} tasks with a linked tag."
            SagaNote(if (info?.virtue == v.id) "$rule Tasks with no linked tag feed it too." else rule)
        }
    }

    SagaHeading("Your tags")
    if (tags.isEmpty()) {
        SagaNote("You have no tags yet. Linking tags to virtues is optional.")
    } else {
        SagaNote("Optional: pick which virtue each tag feeds.")
    }
    tags.forEach { tag ->
        key(tag.id) {
            SagaCard {
                Text(tag.name, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    (listOf<Virtue?>(null) + Virtue.entries).forEach { v ->
                        val selected = view.tagLinks[tag.id] == v?.id
                        val label = v?.label ?: "None"
                        Text(
                            if (selected) "[$label]" else label,
                            color = if (selected) OptiRootTokens.Gold else OptiRootTokens.Muted,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .testTag("saga_link_${tag.id}_${v?.id ?: "none"}")
                                .selectable(selected = selected, role = Role.RadioButton) { actions.linkTag(tag.id, v?.id) }
                                .heightIn(min = 48.dp)
                                .widthIn(min = 72.dp)
                                .wrapContentHeight()
                                .semantics { contentDescription = "${tag.name}: $label" },
                        )
                    }
                }
            }
        }
    }

    SagaHeading("Memories")
    if (view.memories.isEmpty()) SagaNote("None yet. The road gives them.")
    view.memories.mapNotNull(book::memoryLine).forEach { SagaCard { SagaBody(SagaContent.fill(it, view.words)) } }

    SagaHeading("Items")
    if (view.items.isEmpty()) SagaNote("Your pockets are light for now.")
    view.items.mapNotNull(book::item).forEach { item ->
        SagaCard {
            SagaPicture(item.picture, SagaContent.fill(item.name, view.words))
            Text(SagaContent.fill(item.name, view.words), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaNote(SagaContent.fill(item.text, view.words))
        }
    }
}

@Composable
internal fun ChroniclePage(view: SagaView) {
    SagaHeading("Chronicle")
    if (view.chronicle.isEmpty()) SagaNote("Your story starts with the first choice.")
    view.chronicle.forEach { entry ->
        SagaCard {
            Text(entry.title, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
            SagaNote("You chose: ${entry.choiceText}")
            entry.tier?.let { SagaNote(it.label) }
            SagaBody(entry.resultText)
        }
    }
}
