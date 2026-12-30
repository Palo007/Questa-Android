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
    val say = screenText(words)
    if (book == null || next is NextStep.None) {
        val why = (next as? NextStep.None)?.why ?: CanPlay.OFF
        // The list of stories has the title as it is shown, also without the book.
        val title = LocalStories.current.firstOrNull { it.id == view.pack }?.shownTitle(say)?.first ?: view.storyTitle(say)
        NoStory(noStoryTexts(say, why, title, view.pack), actions.openStories)
        view.gear.waiting?.let { PickCard(it, actions.pickGear) }
        TodayPart(view.today, null, words, canStrike = why != CanPlay.OFF)
        return
    }
    fun title(id: String) = book.scene(id)?.let { SagaContent.fill(it.title, view.words) }.orEmpty()

    // Before the first Begin: what this is for. Another story has only the rules.
    val fresh = view.isFresh(book)
    val welcome = fresh && words.lantern
    if (welcome) Welcome(words)
    else SagaCard {
        when {
            open != null -> {
                val stage = book.stageOf(open.scene.id)
                if (stage != null) Where(stage, book, numberIn(stage, book, open.scene.id))
                SagaHeading(story(open.scene.title))
            }
            next is NextStep.Road -> {
                if (next.numberInStage == 1) SagaPicture(next.stage.opening, next.stage.openingAlt, pack = view.pack)
                Where(next.stage, book, next.numberInStage)
                SagaHeading(story(title(next.sceneId)))
            }
            next is NextStep.Prologue -> SagaHeading(story(title(next.sceneId)))
            next is NextStep.Extra -> SagaHeading(story(title(next.sceneId)))
            next is NextStep.ChooseClass -> SagaHeading(say("Who sets out?"))
            else -> {
                val end = title(book.roadGoesOn)
                if (end.isNotEmpty()) SagaHeading(story(end)) else SagaHeading(say("The {road} goes on"))
            }
        }
    }

    if (view.roadLength > 0 && !welcome) RoadDrawing(view.walked, view.roadLength, say)
    if (welcome) SagaBody(say("It begins with three short scenes. They cost nothing and no answer is wrong. What you do in them suggests who you are on this road."))
    else if (fresh) StrikeRules(words)

    when {
        open != null -> SagaButton(say("Return to the scene"), showStory, Modifier.fillMaxWidth().testTag("saga_next"))
        next is NextStep.Prologue -> SagaButton(
            say("Begin"),
            { actions.openNext(); showStory() },
            Modifier.fillMaxWidth().testTag("saga_next"),
        )
        next is NextStep.Extra -> SagaButton(
            say("Read"),
            { actions.openNext(); showStory() },
            Modifier.fillMaxWidth().testTag("saga_next"),
        )
        next is NextStep.ChooseClass -> SagaButton(say("Choose your class"), showStory, Modifier.fillMaxWidth().testTag("saga_next"))
        next is NextStep.Road -> {
            SagaButton(
                say("Open the next scene (1 spark)"),
                { actions.openNext(); showStory() },
                Modifier.fillMaxWidth().testTag("saga_next"),
                enabled = view.embers > 0 && !next.guarded,
            )
            if (next.guarded) {
                val name = view.shade?.name
                SagaNote(
                    if (name != null) say.styled("{name} stands in the way. Your tasks wear it down.", "name" to story(name))
                    else AnnotatedString(say("{An opponent} stands in the way. Your tasks wear it down.")),
                    Modifier.testTag("saga_guarded"),
                )
            } else if (view.embers <= 0) {
                SagaNote(
                    when (val n = view.today.toNextEmber) {
                        null -> say("You have all of today's sparks. Your first task tomorrow brings the next.")
                        1 ->
                            if (words.lantern) say("Finish a task you have not done today to light the lantern.")
                            else say("Finish a task you have not done today for the next spark.")
                        else ->
                            if (words.lantern) {
                                say.n(
                                    "Finish {n} more different tasks today to light the lantern.",
                                    "Finish {n} more different tasks today to light the lantern.",
                                    n,
                                )
                            } else {
                                say.n(
                                    "Finish {n} more different tasks today for the next spark.",
                                    "Finish {n} more different tasks today for the next spark.",
                                    n,
                                )
                            }
                    },
                )
            }
        }
        else -> book.scene(book.roadGoesOn)?.let { end ->
            SagaPicture(end.picture, end.pictureAlt, pack = view.pack)
            SagaBody(story(SagaContent.fill(end.text, view.words)))
        }
    }

    // The welcome has no bar with it.
    if (welcome) {
        SagaButton(say("All stories"), actions.openStories, Modifier.fillMaxWidth().testTag("saga_stories"), primary = false)
    }

    // The welcome stays free of numbers.
    if (!welcome) view.shade?.let { shade ->
        ShadePart(shade, view.pack)
        if (view.classId != null && !shade.fallen && shade.vow == null) VowPart(view.tasks.filter { it.canStrike }, actions.vow)
    }
    view.gear.waiting?.let { PickCard(it, actions.pickGear) }
    if (!welcome) TodayPart(view.today, view.shade, words)
    if (welcome || !fresh) HowItWorks(words, welcome = words.lantern && !fresh)
}

/** Nothing of the story has been read yet. */
internal fun SagaView.isFresh(book: SagaBook?): Boolean =
    classId == null && scene == null && (next as? NextStep.Prologue)?.let { it.sceneId == book?.prologue?.firstOrNull() } == true

/** Heading, text and button of the card for a story that can't be played. */
internal fun noStoryTexts(say: ScreenText, why: CanPlay, title: String, pack: String): Triple<String, String, String> = when (why) {
    CanPlay.NO_FILES -> Triple(
        say("{title} is not on this device", "title" to title),
        say("Your tasks still count. Install the story here to read on."),
        say("Go to your stories"),
    )
    CanPlay.UPDATE -> Triple(
        say("{title} needs its newer version", "title" to title),
        // The Lantern Road comes with the app.
        if (pack == LANTERN_ROAD) say("Update Questa to continue the game here")
        else say("You have already read on with a newer version of this story. Install that one here to go on."),
        say("Go to your stories"),
    )
    else -> Triple(
        say("No story chosen"),
        say("Your tasks still bring sparks, but nothing strikes until you choose a story."),
        say("Choose a story"),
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
    val say = screenText()
    val title = story(stage.title)
    SagaNote(say.styled("Stage {stage} of {stages}: {title}", "stage" to stage.number, "stages" to book.stages.size, "title" to title))
    SagaNote(say("Scene {scene} of {scenes}", "scene" to number, "scenes" to stage.scenes.size))
}

@Composable
private fun RoadDrawing(walked: Int, length: Int, say: ScreenText) {
    val spoken = say("{Road}: {walked} of {length} scenes walked", "walked" to walked, "length" to length)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("saga_road")
            .semantics { contentDescription = spoken },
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
