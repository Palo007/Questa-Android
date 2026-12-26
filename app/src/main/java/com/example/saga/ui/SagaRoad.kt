package com.example.saga.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.saga.NextStep
import com.example.saga.SagaBook
import com.example.saga.SagaContent
import com.example.saga.SagaView
import com.example.saga.Stage
import com.example.ui.theme.OptiRootTokens

/** Home: where the hero is, the road walked, and the one next thing to do. */
@Composable
internal fun RoadPage(view: SagaView, book: SagaBook, actions: SagaActions, showStory: () -> Unit) {
    val open = view.scene
    val next = view.next
    fun title(id: String) = book.scene(id)?.let { SagaContent.fill(it.title, view.words) }.orEmpty()

    SagaCard {
        when {
            open != null -> {
                val stage = book.stageOf(open.scene.id)
                if (stage != null) Where(stage, book, numberIn(stage, book, open.scene.id))
                SagaHeading(open.scene.title)
            }
            next is NextStep.Road -> {
                Where(next.stage, book, next.numberInStage)
                SagaHeading(title(next.sceneId))
            }
            next is NextStep.Prologue -> SagaHeading(title(next.sceneId))
            next is NextStep.Extra -> SagaHeading(title(next.sceneId))
            next is NextStep.ChooseClass -> SagaHeading("Who sets out?")
            else -> SagaHeading(title(book.roadGoesOn).ifEmpty { "The road goes on" })
        }
    }

    if (view.roadLength > 0) RoadDrawing(view.walked, view.roadLength)
    if (view.classId == null) StrikeRules()

    when {
        open != null -> SagaButton("Return to the scene", showStory, Modifier.fillMaxWidth().testTag("saga_next"))
        next is NextStep.Prologue -> SagaButton(
            "Begin",
            { actions.openNext(); showStory() },
            Modifier.fillMaxWidth().testTag("saga_next"),
        )
        next is NextStep.Extra -> SagaButton(
            "Read",
            { actions.openNext(); showStory() },
            Modifier.fillMaxWidth().testTag("saga_next"),
        )
        next is NextStep.ChooseClass -> SagaButton("Choose your class", showStory, Modifier.fillMaxWidth().testTag("saga_next"))
        next is NextStep.Road -> {
            SagaButton(
                "Open the next scene (1 ember)",
                { actions.openNext(); showStory() },
                Modifier.fillMaxWidth().testTag("saga_next"),
                enabled = view.embers > 0 && !next.guarded,
            )
            if (next.guarded) {
                SagaNote("${view.shade?.name ?: "A Shade"} stands in the way. Your tasks wear it down.", Modifier.testTag("saga_guarded"))
            } else if (view.embers <= 0) {
                SagaNote(
                    when (val n = view.today.toNextEmber) {
                        null -> "All of today's embers are lit. Your first task tomorrow brings the next."
                        1 -> "Finish a task you have not done today to light the lantern."
                        else -> "Finish $n more different tasks today to light the lantern."
                    },
                )
            }
        }
        else -> book.scene(book.roadGoesOn)?.let { end ->
            SagaPicture(end.picture, end.pictureAlt)
            SagaBody(SagaContent.fill(end.text, view.words))
        }
    }

    view.shade?.let { shade ->
        ShadePart(shade)
        if (view.classId != null && !shade.fallen && shade.vow == null) VowPart(view.tasks.filter { it.canStrike }, actions.vow)
    }
    view.gear.waiting?.let { PickCard(it, actions.pickGear) }
    TodayPart(view.today, view.shade)
}

private fun numberIn(stage: Stage, book: SagaBook, sceneId: String): Int =
    stage.scenes.indexOfFirst { it == sceneId || book.scene(it)?.otherwise == sceneId } + 1

@Composable
private fun Where(stage: Stage, book: SagaBook, number: Int) {
    SagaNote("Stage ${stage.number} of ${book.stages.size}: ${stage.title}")
    SagaNote("Scene $number of ${stage.scenes.size}")
}

@Composable
private fun RoadDrawing(walked: Int, length: Int) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("saga_road")
            .semantics { contentDescription = "Road: $walked of $length scenes walked" },
    ) {
        val pad = 8.dp.toPx()
        val y = size.height / 2
        val step = if (length > 1) (size.width - 2 * pad) / (length - 1) else 0f
        fun x(i: Int) = pad + step * i
        val here = walked.coerceIn(0, length - 1)
        drawLine(OptiRootTokens.Line, Offset(pad, y), Offset(size.width - pad, y), 4.dp.toPx(), StrokeCap.Round)
        drawLine(OptiRootTokens.Gold, Offset(pad, y), Offset(x(here), y), 4.dp.toPx(), StrokeCap.Round)
        for (i in 0 until length) {
            drawCircle(if (i < walked) OptiRootTokens.Gold else OptiRootTokens.Line, 3.dp.toPx(), Offset(x(i), y))
        }
        drawCircle(OptiRootTokens.Gold.copy(alpha = 0.35f), 8.dp.toPx(), Offset(x(here), y))
    }
}
