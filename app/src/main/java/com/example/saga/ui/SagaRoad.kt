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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.saga.NextStep
import com.example.saga.SagaBook
import com.example.saga.SagaContent
import com.example.saga.SagaView
import com.example.saga.Stage
import com.example.saga.shared.CanPlay
import com.example.saga.shared.LANTERN_ROAD
import com.example.ui.theme.OptiRootTokens

/** Home: where the hero is, the road walked, and the one next thing to do. */
@Composable
internal fun RoadPage(view: SagaView, book: SagaBook?, actions: SagaActions, showStory: () -> Unit) {
    val open = view.scene
    val next = view.next
    val words = sagaWords(view.pack)
    if (book == null || next is NextStep.None) {
        val why = (next as? NextStep.None)?.why ?: CanPlay.OFF
        // The list of stories has the title as it is shown, also without the book.
        val title = LocalStories.current.firstOrNull { it.id == view.pack }?.title ?: view.storyTitle()
        NoStory(noStoryTexts(why, title, view.pack), actions.openStories)
        view.gear.waiting?.let { PickCard(it, actions.pickGear) }
        TodayPart(view.today, null, words, canStrike = why != CanPlay.OFF)
        return
    }
    fun title(id: String) = book.scene(id)?.let { SagaContent.fill(it.title, view.words) }.orEmpty()

    SagaCard {
        when {
            open != null -> {
                val stage = book.stageOf(open.scene.id)
                if (stage != null) Where(stage, book, numberIn(stage, book, open.scene.id))
                SagaHeading(story(open.scene.title))
            }
            next is NextStep.Road -> {
                Where(next.stage, book, next.numberInStage)
                SagaHeading(story(title(next.sceneId)))
            }
            next is NextStep.Prologue -> SagaHeading(story(title(next.sceneId)))
            next is NextStep.Extra -> SagaHeading(story(title(next.sceneId)))
            next is NextStep.ChooseClass -> SagaHeading("Who sets out?")
            else -> {
                val end = title(book.roadGoesOn)
                if (end.isNotEmpty()) SagaHeading(story(end)) else SagaHeading("The ${words.road} goes on")
            }
        }
    }

    if (view.roadLength > 0) RoadDrawing(view.walked, view.roadLength, words.road)
    if (view.classId == null) StrikeRules(words)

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
                "Open the next scene (1 ${words.ember})",
                { actions.openNext(); showStory() },
                Modifier.fillMaxWidth().testTag("saga_next"),
                enabled = view.embers > 0 && !next.guarded,
            )
            if (next.guarded) {
                val rest = " stands in the way. Your tasks wear it down."
                val name = view.shade?.name
                SagaNote(
                    if (name != null) story(name, after = rest) else AnnotatedString(capital(withArticle(words.opponent)) + rest),
                    Modifier.testTag("saga_guarded"),
                )
            } else if (view.embers <= 0) {
                val goal = if (words.lantern) "to light the lantern" else "for the next ${words.ember}"
                SagaNote(
                    when (val n = view.today.toNextEmber) {
                        null -> "All of today's ${words.ember}s are lit. Your first task tomorrow brings the next."
                        1 -> "Finish a task you have not done today $goal."
                        else -> "Finish $n more different tasks today $goal."
                    },
                )
            }
        }
        else -> book.scene(book.roadGoesOn)?.let { end ->
            SagaPicture(end.picture, end.pictureAlt, pack = view.pack)
            SagaBody(story(SagaContent.fill(end.text, view.words)))
        }
    }

    view.shade?.let { shade ->
        ShadePart(shade, view.pack)
        if (view.classId != null && !shade.fallen && shade.vow == null) VowPart(view.tasks.filter { it.canStrike }, actions.vow)
    }
    view.gear.waiting?.let { PickCard(it, actions.pickGear) }
    TodayPart(view.today, view.shade, words)
}

/** Heading, text and button of the card for a story that can't be played. */
internal fun noStoryTexts(why: CanPlay, title: String, pack: String): Triple<String, String, String> = when (why) {
    CanPlay.NO_FILES -> Triple(
        "$title is not on this device",
        "Your tasks still count. Install the story here to read on.",
        "Go to your stories",
    )
    CanPlay.UPDATE -> Triple(
        "$title needs its newer version",
        // The Lantern Road comes with the app.
        if (pack == LANTERN_ROAD) "Update Questa to continue the game here"
        else "You have already read on with a newer version of this story. Install that one here to go on.",
        "Go to your stories",
    )
    else -> Triple(
        "No story chosen",
        "Your tasks still bring embers, but nothing strikes until you choose a story.",
        "Choose a story",
    )
}

@Composable
private fun NoStory(texts: Triple<String, String, String>, openStories: () -> Unit) {
    val (heading, text, button) = texts
    SagaCard(Modifier.testTag("saga_no_story")) {
        SagaHeading(heading)
        SagaBody(text)
        SagaButton(button, openStories, Modifier.fillMaxWidth().testTag("saga_next"))
    }
}

private fun numberIn(stage: Stage, book: SagaBook, sceneId: String): Int =
    stage.scenes.indexOfFirst { it == sceneId || book.scene(it)?.otherwise == sceneId } + 1

@Composable
private fun Where(stage: Stage, book: SagaBook, number: Int) {
    SagaNote(story(stage.title, before = "Stage ${stage.number} of ${book.stages.size}: "))
    SagaNote("Scene $number of ${stage.scenes.size}")
}

@Composable
private fun RoadDrawing(walked: Int, length: Int, road: String) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("saga_road")
            .semantics { contentDescription = "${capital(road)}: $walked of $length scenes walked" },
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
