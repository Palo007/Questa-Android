package com.example.saga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.saga.PackBook
import com.example.saga.PackChoice
import com.example.saga.PackInfo
import com.example.saga.PackProblem
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackKind
import com.example.saga.shared.CanPlay
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternPack
import com.example.saga.shared.activePack
import com.example.saga.shared.canPlay
import com.example.saga.shared.pack
import com.example.ui.theme.OptiRootTokens

/** The stories page. Its words are the same as on the web, see SCREENS-PACKAGES.md. */

internal const val ROAD_TITLE = "The Lantern Road"
internal const val STEP_FAILED = "That did not work. Nothing was changed."

/** What a card offers. */
enum class StoryStep(val label: String) {
    PLAY("Play this story"), RESTART("Start again"), UNINSTALL("Uninstall"), FORGET("Forget this story"),
    HERE("Install here"), NEWER("Install the newer version"), AGAIN("Install again"), INSTALL("Install");

    val installs: Boolean get() = this >= HERE
}

/** What a story is on this device: its status line and the steps it offers. */
enum class StoryState(val line: String, vararg steps: StoryStep) {
    PLAYING("You are playing this story.", StoryStep.RESTART, StoryStep.UNINSTALL, StoryStep.FORGET),
    READY("Installed.", StoryStep.PLAY, StoryStep.RESTART, StoryStep.UNINSTALL, StoryStep.FORGET),
    NO_FILES("Its files are not on this device.", StoryStep.HERE, StoryStep.UNINSTALL, StoryStep.FORGET),
    UPDATE("You have already read on with a newer version of this story.", StoryStep.NEWER, StoryStep.UNINSTALL, StoryStep.FORGET),
    REMEMBERED("Uninstalled. Your place and gear are remembered.", StoryStep.AGAIN, StoryStep.FORGET),
    /** Only The Lantern Road is still listed then. */
    GONE("Not installed.", StoryStep.INSTALL),
    /** Only The Lantern Road: its newer version comes with the app. */
    OLD_APP("Update Questa to continue the game here", StoryStep.UNINSTALL, StoryStep.FORGET);

    val steps: List<StoryStep> = steps.toList()
}

/** One card of the page. */
data class StoryRow(
    val id: String,
    val title: String,
    /** "" = not shown. */
    val author: String,
    val state: StoryState,
    /** Something of it was read, so it can start again. */
    val begun: Boolean = false,
    /** Of a package whose files are here. */
    val info: PackInfo? = null,
) {
    val steps: List<StoryStep> get() = state.steps.filter { it != StoryStep.RESTART || begun }
}

/** A checked package that waits for the player's yes. [otherAuthor] = the one the game knows, if it is another. */
class PackQuestion(val choice: PackChoice, val otherAuthor: String? = choice.otherAuthor)

/** What runs on the page or waits there. While [busy] nothing else can be started. */
class PackWork(
    val busy: Boolean = false,
    val checking: Boolean = false,
    val question: PackQuestion? = null,
    val problem: PackProblem? = null,
)

/** What the stories page can ask for. */
class StoryActions(
    val play: (id: String) -> Unit = {},
    val restart: (id: String) -> Unit = {},
    val uninstall: (id: String) -> Unit = {},
    val forget: (id: String) -> Unit = {},
    /** [step] is one of the installs; The Lantern Road needs no file. */
    val installRoad: (step: StoryStep) -> Unit = {},
    val pickFile: () -> Unit = {},
    /** Yes to the package in question. */
    val installFile: () -> Unit = {},
    /** Drops the question or the message. */
    val drop: () -> Unit = {},
)

/** The active story first, then the installed ones, then those that are only remembered, each by title. */
internal fun storyRows(game: LanternGame?, books: Map<String, PackBook>, info: (String) -> PackInfo?): List<StoryRow> {
    if (game == null) return emptyList()
    val active = game.activePack()?.id
    fun group(row: StoryRow) = when {
        row.id == active -> 0
        game.pack(row.id)?.on == true -> 1
        else -> 2
    }
    return (game.packs.map { it.id } + LANTERN_ROAD).distinct()
        .map { id -> storyRow(game, id, books[id], id == active, info) }
        .filter { it.state != StoryState.GONE || it.id == LANTERN_ROAD }
        .sortedWith(compareBy<StoryRow>(::group, { it.title.lowercase() }, { it.id }))
}

private fun storyRow(game: LanternGame, id: String, here: PackBook?, active: Boolean, info: (String) -> PackInfo?): StoryRow {
    val pack = game.pack(id)
    val road = id == LANTERN_ROAD
    val state = when {
        pack == null || !pack.on -> if (pack != null && pack.remembered()) StoryState.REMEMBERED else StoryState.GONE
        else -> when (canPlay(game, id, here?.book, here?.content ?: 0)) {
            CanPlay.OK -> if (active) StoryState.PLAYING else StoryState.READY
            CanPlay.UPDATE -> if (road) StoryState.OLD_APP else StoryState.UPDATE
            CanPlay.OFF, CanPlay.NO_FILES -> StoryState.NO_FILES
        }
    }
    val files = if (pack?.on == true && !road) info(id) else null
    return StoryRow(
        id = id,
        title = if (road) ROAD_TITLE else files?.manifest?.title ?: pack?.name?.title.orEmpty().ifEmpty { "This story" },
        author = if (road) "" else files?.manifest?.author ?: pack?.name?.author.orEmpty(),
        state = state,
        begun = pack?.story?.let { it.open != null || it.choices.isNotEmpty() || it.prologueWalked > 0 || it.walked > 0 } == true,
        info = files,
    )
}

private fun LanternPack.remembered() = story != null || gear.isNotEmpty() || finds.isNotEmpty()

/** In MB with one digit, at least 0.1. */
internal fun sizeText(bytes: Long): String {
    val mb = 1024L * 1024
    val tenths = ((bytes * 10 + mb / 2) / mb).coerceAtLeast(1)
    return "${tenths / 10}.${tenths % 10} MB"
}

/** The words for the player, and the small line for the author of the package. */
internal fun problemText(problem: PackProblem): Pair<String, String> = when (problem) {
    PackProblem.NoStorage -> "Questa can't keep story files on this device now." to "E_STORE"
    PackProblem.NoGame -> STEP_FAILED to "E_GAME"
    is PackProblem.Refused -> when (problem.code) {
        PackCode.E_TOO_BIG -> "This file is too big. A story can have up to 60 MB."
        PackCode.E_ZIP, PackCode.E_ZIP_PACKED, PackCode.E_NO_MANIFEST ->
            "This file is not a story package, or it is damaged. Try to download it again."
        PackCode.E_NEWER -> "This story needs a newer Questa. Update the app first."
        PackCode.E_OLDER -> "You already have a newer version of this story."
        PackCode.E_SAME -> "This is a different file with the same version number. Ask the author for a new version."
        PackCode.E_REMOVED -> "This version does not fit the one you have: parts of the story are missing. Your story was not changed."
        PackCode.E_SPACE -> "There is not enough space on this device."
        PackCode.E_HASH, PackCode.E_FILES -> "This story package is damaged. Try to download it again."
        PackCode.E_PICTURE -> "A picture in this story can't be shown. Tell the author."
        else -> "There is a mistake in this story package. Tell the author."
    } to "${problem.code} ${problem.path}".trim()
}

@Composable
internal fun StoriesPage(stories: List<StoryRow>, work: PackWork, actions: StoryActions) {
    SagaHeading("Stories")
    work.question?.let {
        InstallQuestion(it, work.busy, actions)
        return
    }
    if (work.checking) SagaNote("Checking the story...", Modifier.testTag("saga_checking").semantics { liveRegion = LiveRegionMode.Polite })
    work.problem?.let {
        val (text, detail) = problemText(it)
        SagaCard(Modifier.testTag("saga_problem").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
            SagaBody(text)
            SagaNote(detail)
        }
    }

    var askedStep by rememberSaveable { mutableStateOf<StoryStep?>(null) }
    var askedId by rememberSaveable { mutableStateOf("") }
    stories.forEach { row ->
        key(row.id) {
            StoryCard(row, work.busy) { step ->
                when {
                    step.installs -> if (row.id == LANTERN_ROAD) actions.installRoad(step) else actions.pickFile()
                    step == StoryStep.PLAY -> actions.play(row.id)
                    else -> {
                        askedStep = step
                        askedId = row.id
                    }
                }
            }
        }
    }
    val packages = stories.mapNotNull { it.info }
    if (packages.isNotEmpty()) SagaNote("Stories use ${sizeText(packages.sumOf { it.size })} on this device.")
    SagaButton("Install a story from a file", actions.pickFile, Modifier.fillMaxWidth().testTag("saga_install_file"), enabled = !work.busy, primary = false)

    // A sync may have changed the story since the tap: then the question goes away.
    val asked = stories.firstOrNull { it.id == askedId && askedStep in it.steps }
    val step = askedStep
    if (asked == null && step != null && stories.isNotEmpty()) LaunchedEffect(Unit) { askedStep = null }
    if (asked != null && step != null && !work.busy) StoryQuestion(step, asked, { askedStep = null }, actions)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryCard(row: StoryRow, busy: Boolean, onStep: (StoryStep) -> Unit) {
    val label = row.info?.manifest
    // The check of the package lets only #rrggbb through.
    val border = label?.accent?.let { Color(0xFF000000 or it.drop(1).toLong(16)) } ?: OptiRootTokens.Line
    SagaCard(Modifier.testTag("saga_story_${row.id}"), border) {
        if (label != null) {
            SagaPicture(label.cover.removePrefix("art/").removeSuffix(".webp"), null, Modifier.widthIn(max = 160.dp).fillMaxWidth(), row.id)
        }
        Text(row.title, color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        if (row.author.isNotEmpty()) SagaNote("by ${row.author}")
        SagaNote(row.state.line)
        row.info?.let { StoryAbout(row, it) }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            row.steps.forEach { step ->
                val spoken = if (step == StoryStep.UNINSTALL) "${step.label} ${row.title}" else "${step.label}: ${row.title}"
                SagaButton(
                    step.label,
                    { onStep(step) },
                    Modifier.testTag("saga_${step.name.lowercase()}_${row.id}").semantics { contentDescription = spoken },
                    enabled = !busy,
                    primary = step == StoryStep.PLAY || step.installs,
                )
            }
        }
    }
}

/** What the package says about itself, after a tap. */
@Composable
private fun StoryAbout(row: StoryRow, info: PackInfo) {
    var open by rememberSaveable { mutableStateOf(false) }
    SagaButton(
        "About this story",
        { open = !open },
        Modifier.testTag("saga_about_${row.id}").semantics {
            contentDescription = "About this story: ${row.title}"
            stateDescription = if (open) "Expanded" else "Collapsed"
        },
        primary = false,
    )
    if (!open) return
    SagaBody(info.manifest.summary)
    SagaNote("Version ${info.manifest.version}")
    StoryFacts(info.manifest.age, info.manifest.licence, info.size)
    if (info.credits.isNotEmpty()) SagaNote(info.credits)
}

@Composable
private fun StoryFacts(age: Int, licence: String, size: Long) {
    SagaNote("For ages $age and up")
    SagaNote("Licence: $licence")
    SagaNote("Size: ${sizeText(size)}")
}

/** In the place of the list, so a long summary scrolls with the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallQuestion(question: PackQuestion, busy: Boolean, actions: StoryActions) {
    val choice = question.choice
    val label = choice.manifest
    SagaCard(Modifier.testTag("saga_package")) {
        question.otherAuthor?.let {
            Text(
                "Careful: the story you had under this name was by $it. This one is by ${label.author}.",
                color = OptiRootTokens.Gold,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("saga_careful"),
            )
        }
        SagaBytesPicture(choice.cover, null, Modifier.widthIn(max = 240.dp).fillMaxWidth())
        SagaHeading(label.title)
        SagaNote("by ${label.author}")
        SagaBody(label.summary)
        StoryFacts(label.age, label.licence, choice.size.toLong())
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val yes = when (choice.kind) {
                PackKind.NEW -> "Install"
                PackKind.UPDATE -> "Update to version ${label.version}"
                PackKind.REPAIR -> "Install again"
            }
            SagaButton(yes, actions.installFile, Modifier.testTag("saga_package_yes"), enabled = !busy)
            SagaButton("Cancel", actions.drop, Modifier.testTag("saga_package_no"), enabled = !busy, primary = false)
        }
    }
}

/** The questions before a step that takes something away. "Forget" asks twice. */
@Composable
private fun StoryQuestion(step: StoryStep, row: StoryRow, onClose: () -> Unit, actions: StoryActions) {
    var sure by rememberSaveable(step, row.id) { mutableStateOf(false) }
    fun answer(act: (String) -> Unit) {
        onClose()
        act(row.id)
    }
    // A new window for the second question: the second half of a double tap must not answer it.
    key(sure) {
        when {
            step == StoryStep.UNINSTALL -> SagaQuestion(
                "Uninstall ${row.title}?",
                "It goes from all your devices, with its gear. Your place and gear are remembered and come back when you install it again.",
                onClose, "Uninstall",
            ) { answer(actions.uninstall) }
            step == StoryStep.RESTART -> SagaQuestion(
                "Start ${row.title} again from the beginning?",
                "Gear and finds stay. Embers you spent stay spent. This can't be undone.",
                onClose, "Start again",
            ) { answer(actions.restart) }
            sure -> SagaQuestion("Really forget ${row.title}?", "", onClose, "Yes, forget it") { answer(actions.forget) }
            else -> SagaQuestion(
                "Forget ${row.title}?",
                "Your place, gear and finds in this story are deleted on all your devices. Embers you spent stay spent. " +
                    "A copy of the present game is kept first.",
                onClose, "Forget",
            ) { sure = true }
        }
    }
}
