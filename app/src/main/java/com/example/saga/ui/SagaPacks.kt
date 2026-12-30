package com.example.saga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.saga.PackBook
import com.example.saga.PackChoice
import com.example.saga.PackInfo
import com.example.saga.PackLabel
import com.example.saga.PackProblem
import com.example.saga.Speak
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackKind
import com.example.saga.packs.PackLang
import com.example.saga.shared.CanPlay
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternPack
import com.example.saga.shared.activePack
import com.example.saga.shared.canPlay
import com.example.saga.shared.pack
import com.example.ui.settings.AppearanceTexts
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.OptiDims
import java.util.Locale

/** The stories page. Its words are the same as on the web, see SCREENS-PACKAGES.md. */

internal const val ROAD_TITLE = "The Lantern Road"
private const val NO_TITLE = "This story"
private const val ROAD_SUMMARY =
    "A lantern, a river and a long road. Finished tasks give sparks, and sparks open new scenes."
internal const val STEP_FAILED = "That did not work. Nothing was changed."
internal const val EXPORT_DAMAGED = "A file of this story is damaged. Install the story again, then export it."

/** What a card offers. */
enum class StoryStep(val label: String, val means: String = "") {
    PLAY("Play this story"),
    RESTART("Start again", "Read the story from the beginning. Your gear and finds stay."),
    UNINSTALL(
        "Uninstall",
        "Put the story away on all your devices, with its gear. Your place, gear and finds are remembered: " +
            "install it again and you go on where you stopped.",
    ),
    FORGET(
        "Forget this story",
        "Delete the story with your place, gear and finds on all your devices. If you install it again, it starts as new.",
    ),
    HERE("Install here"), NEWER("Install the newer version"), AGAIN("Install again"), INSTALL("Install");

    val installs: Boolean get() = this >= HERE

    /** Takes something away: it waits under "Manage", with what it means. */
    val managed: Boolean get() = means.isNotEmpty()
}

/** What a story is on this device: its status line and the steps it offers. */
enum class StoryState(val line: String, vararg steps: StoryStep) {
    PLAYING("You are playing this story.", StoryStep.PLAY, StoryStep.RESTART, StoryStep.UNINSTALL, StoryStep.FORGET),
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

// A story that comes with the app always stays. In everything else it is a story like any other.
private fun builtIn(id: String) = id == LANTERN_ROAD

private val LEAVES = setOf(StoryStep.UNINSTALL, StoryStep.FORGET)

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
    /** The language [title] is in, and the story's other texts. */
    val lang: String = PackLang.EN,
    /** The languages of a story that is on and has its files here; else none. */
    val languages: Set<String> = emptySet(),
) {
    val steps: List<StoryStep>
        get() = state.steps.filter { if (it == StoryStep.RESTART) begun else !builtIn(id) || it !in LEAVES }

    fun label(step: StoryStep) = if (step == StoryStep.PLAY && begun) "Continue this story" else step.label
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
    /** [then] is called when it worked, with true when a scene or the choice of a class is on the table. */
    val play: (id: String, then: (onTable: Boolean) -> Unit) -> Unit = { _, _ -> },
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
    /** Saves an installed story as a file. */
    val export: (story: PackLabel) -> Unit = {},
    /** The language of the stories, "" = as this device. */
    val language: (code: String) -> Unit = {},
)

/** The active story first, then the installed ones, then those that are only remembered, each by title. */
internal fun storyRows(
    game: LanternGame?,
    books: Map<String, PackBook>,
    speak: Speak = Speak(),
    info: (String) -> PackInfo?,
): List<StoryRow> {
    if (game == null) return emptyList()
    val active = game.activePack()?.id
    fun group(row: StoryRow) = when {
        row.id == active -> 0
        game.pack(row.id)?.on == true -> 1
        else -> 2
    }
    return (game.packs.map { it.id } + LANTERN_ROAD).distinct()
        .map { id -> storyRow(game, id, books[id], id == active, speak, info) }
        .filter { it.state != StoryState.GONE || it.id == LANTERN_ROAD }
        .sortedWith(compareBy<StoryRow>(::group, { it.title.lowercase() }, { it.id }))
}

private fun storyRow(
    game: LanternGame, id: String, here: PackBook?, active: Boolean, speak: Speak, info: (String) -> PackInfo?,
): StoryRow {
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
    val languages = when {
        pack?.on != true -> emptySet()
        road -> here?.languages.orEmpty()
        else -> files?.languages.orEmpty()
    }
    // Its title stays translated when The Lantern Road is removed, though it no longer counts for the choice.
    val lang = speak.of(if (road) here?.languages.orEmpty() else languages)
    // The Lantern Road has no manifest: its title in another language is that of its book.
    val roadTitle = if (lang == PackLang.EN) null else here?.shown(lang)?.title?.ifEmpty { null }
    return StoryRow(
        id = id,
        title = if (road) roadTitle ?: ROAD_TITLE
        else files?.title(lang) ?: pack?.name?.title.orEmpty().ifEmpty { NO_TITLE },
        author = if (road) "" else files?.manifest?.author ?: pack?.name?.author.orEmpty(),
        state = state,
        begun = pack?.story?.let { it.open != null || it.choices.isNotEmpty() || it.prologueWalked > 0 || it.walked > 0 } == true,
        info = files,
        lang = lang,
        languages = languages,
    )
}

/** The title for the screens: the two that stand in for a story's own are translated, and then in that language. */
internal fun StoryRow.shownTitle(say: ScreenText): Pair<String, String> {
    if (title != ROAD_TITLE && title != NO_TITLE) return title to lang
    val shown = say(title)
    return shown to if (shown == title) lang else say.lang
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
internal fun StoriesPage(
    stories: List<StoryRow>, work: PackWork, actions: StoryActions, speak: Speak = Speak(), onPlay: (id: String) -> Unit,
) {
    val say = screenText()
    work.question?.let {
        InstallQuestion(it, work.busy, speak, actions)
        return
    }
    if (work.checking) {
        SagaNote(say("Checking the story..."), Modifier.testTag("saga_checking").semantics { liveRegion = LiveRegionMode.Polite })
    }
    work.problem?.let {
        val (text, detail) = problemText(it)
        SagaCard(Modifier.testTag("saga_problem").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
            SagaBody(say(text))
            SagaNote(detail)
        }
    }

    var askedStep by rememberSaveable { mutableStateOf<StoryStep?>(null) }
    var askedId by rememberSaveable { mutableStateOf("") }
    var fold by rememberSaveable { mutableStateOf("") } // only one part of one card is open at a time
    stories.forEach { row ->
        key(row.id) {
            StoryCard(row, work.busy, fold, { fold = if (fold == it) "" else it }, actions.export) { step ->
                when {
                    step.installs -> if (row.id == LANTERN_ROAD) actions.installRoad(step) else actions.pickFile()
                    step == StoryStep.PLAY -> onPlay(row.id)
                    else -> {
                        askedStep = step
                        askedId = row.id
                    }
                }
            }
        }
    }
    LanguageRow(stories, speak, actions.language)
    val packages = stories.mapNotNull { it.info }
    if (packages.isNotEmpty()) SagaNote(say("Stories use {size} on this device.", "size" to sizeText(packages.sumOf { it.size })))
    SagaButton(
        say("Install a story from a file"), actions.pickFile, Modifier.fillMaxWidth().testTag("saga_install_file"),
        enabled = !work.busy, primary = false,
    )

    // A sync may have changed the story since the tap: then the question goes away.
    val asked = stories.firstOrNull { it.id == askedId && askedStep in it.steps }
    val step = askedStep
    if (asked == null && step != null && stories.isNotEmpty()) LaunchedEffect(Unit) { askedStep = null }
    if (asked != null && step != null && !work.busy) StoryQuestion(step, asked, { askedStep = null }, actions)
}

/** As wide as the card. The middle of the picture, whatever its shape. */
private val Banner = Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(CardShape).wrapContentHeight(unbounded = true)

@Composable
private fun StoryCard(
    row: StoryRow, busy: Boolean, fold: String, onFold: (String) -> Unit, onExport: (PackLabel) -> Unit, onStep: (StoryStep) -> Unit,
) {
    val label = row.info?.manifest
    // The check of the package lets only #rrggbb through.
    val border = label?.accent?.let { Color(0xFF000000 or it.drop(1).toLong(16)) } ?: OptiRootTokens.Line
    val (managed, main) = row.steps.partition { it.managed }
    val say = screenText()
    val (title, titleLang) = row.shownTitle(say)
    SagaCard(Modifier.testTag("saga_story_${row.id}"), border) {
        if (label != null) SagaPicture(label.cover.removePrefix("art/").removeSuffix(".webp"), null, Banner, row.id)
        else if (row.id == LANTERN_ROAD) SagaPicture("art_scene_waking_road", null, Banner)
        Text(story(title, lang = titleLang), color = OptiRootTokens.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (row.author.isNotEmpty()) SagaNote(say("by {author}", "author" to row.author))
        if (row.state == StoryState.PLAYING) {
            Text(say(row.state.line), color = OptiRootTokens.Gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        } else {
            SagaNote(say(row.state.line))
        }
        main.forEach { step ->
            val spoken = step.spoken(say, row)
            SagaButton(
                say(row.label(step)),
                { onStep(step) },
                Modifier.fillMaxWidth().testTag(step.tag(row)).semantics { contentDescription = spoken },
                enabled = !busy,
            )
        }
        val about = "about:${row.id}"
        val manage = "manage:${row.id}"
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (row.info != null || row.id == LANTERN_ROAD) {
                val spoken = say("About this story: {title}", "title" to title)
                FoldButton(say("About"), spoken, fold == about, Modifier.weight(1f).testTag("saga_about_${row.id}")) { onFold(about) }
            }
            if (managed.isNotEmpty()) {
                val spoken = say("Manage: {title}", "title" to title)
                FoldButton(say("Manage"), spoken, fold == manage, Modifier.weight(1f).testTag("saga_manage_${row.id}")) { onFold(manage) }
            }
        }
        if (row.info != null && fold == about) {
            StoryAbout(row.info, row.lang)
            val spoken = say("Export this story: {title}", "title" to title)
            SagaButton(
                say("Export this story"),
                { onExport(row.info.manifest) },
                Modifier.fillMaxWidth().testTag("saga_export_${row.id}").semantics { contentDescription = spoken },
                enabled = !busy,
                primary = false,
            )
            SagaNote(say("Makes a file to keep or to pass on. Your game is not in it."))
        }
        if (row.id == LANTERN_ROAD && fold == about) {
            SagaBody(say(ROAD_SUMMARY))
            SagaNote(say("Comes with Questa."))
            SagaNote(say(AppearanceTexts.LANTERN_CREDITS))
        }
        if (managed.isNotEmpty() && fold == manage) {
            managed.forEach { ManagedStep(it, row, busy) { onStep(it) } }
            SagaNote(say("Your tasks, gold, level and other stories always stay as they are."))
        }
    }
}

private fun StoryStep.tag(row: StoryRow) = "saga_${name.lowercase()}_${row.id}"

private fun StoryStep.spoken(say: ScreenText, row: StoryRow): String {
    val title = row.shownTitle(say).first
    return if (this == StoryStep.UNINSTALL) "${say(label)} $title" else "${say(row.label(this))}: $title"
}

@Composable
private fun FoldButton(text: String, spoken: String, open: Boolean, modifier: Modifier, onClick: () -> Unit) = SagaButton(
    if (open) "$text \u25B4" else "$text \u25BE",
    onClick,
    run {
        val say = screenText()
        val state = if (open) say("Expanded") else say("Collapsed")
        modifier.semantics {
            contentDescription = spoken
            stateDescription = state
        }
    },
    primary = false,
    narrow = true,
)

/** A step that takes something away, with what it means. The whole row can be tapped. */
@Composable
private fun ManagedStep(step: StoryStep, row: StoryRow, busy: Boolean, onClick: () -> Unit) {
    val color = when {
        busy -> OptiRootTokens.Muted
        step == StoryStep.FORGET -> OptiRootTokens.Orange
        else -> OptiRootTokens.Ink
    }
    val say = screenText()
    val means = say(step.means)
    val spoken = "${step.spoken(say, row)}. $means"
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(step.tag(row))
            .clip(CardShape)
            .border(OptiDims.CARD_BORDER.dp, OptiRootTokens.Line, CardShape)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .heightIn(min = 48.dp)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(say(step.label), color = color, fontWeight = FontWeight.Bold)
        SagaNote(means)
    }
}

/** What the package says about itself. */
@Composable
private fun StoryAbout(info: PackInfo, lang: String) {
    SagaBody(story(info.summary(lang), lang = lang))
    val say = screenText()
    SagaNote(say("Version {version}", "version" to info.manifest.version))
    StoryFacts(info.manifest.age, info.manifest.licence, info.size)
    if (info.credits.isNotEmpty()) SagaNote(story(info.credits, lang = PackLang.EN))
}

@Composable
private fun StoryFacts(age: Int, licence: String, size: Long) {
    val say = screenText()
    SagaNote(say("For ages {age} and up", "age" to age))
    SagaNote(say("Licence: {licence}", "licence" to licence))
    SagaNote(say("Size: {size}", "size" to sizeText(size)))
}

/** In the place of the list, so a long summary scrolls with the page. */
@Composable
private fun InstallQuestion(question: PackQuestion, busy: Boolean, speak: Speak, actions: StoryActions) {
    val choice = question.choice
    val label = choice.manifest
    val lang = speak.of(choice.languages)
    val say = screenText()
    SagaCard(Modifier.testTag("saga_package")) {
        question.otherAuthor?.let {
            Text(
                say("Careful: the story you had under this name was by {other}. This one is by {author}.", "other" to it, "author" to label.author),
                color = OptiRootTokens.Gold,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("saga_careful"),
            )
        }
        SagaBytesPicture(choice.cover, null, Banner)
        SagaHeading(story(choice.title(lang), lang = lang))
        SagaNote(say("by {author}", "author" to label.author))
        SagaBody(story(choice.summary(lang), lang = lang))
        StoryFacts(label.age, label.licence, choice.size.toLong())
        val yes = when (choice.kind) {
            PackKind.NEW -> say("Install")
            PackKind.UPDATE -> say("Update to version {version}", "version" to label.version)
            PackKind.REPAIR -> say("Install again")
        }
        SagaButton(yes, actions.installFile, Modifier.fillMaxWidth().testTag("saga_package_yes"), enabled = !busy)
        SagaButton(say("Cancel"), actions.drop, Modifier.fillMaxWidth().testTag("saga_package_no"), enabled = !busy, primary = false)
    }
}

/** The platform's name of a language in that language, with a capital; the code when it has none. */
private fun languageName(code: String): String {
    val locale = Locale.forLanguageTag(code)
    val name = locale.getDisplayLanguage(locale)
    return if (name.isEmpty() || name.equals(code, ignoreCase = true)) code else name.replaceFirstChar { it.titlecase(locale) }
}

/**
 * Only when a story here or, on a device that wants it, the screens have more than one language.
 * A chosen one stays listed when no story has it any more.
 */
@Composable
private fun LanguageRow(stories: List<StoryRow>, speak: Speak, onPick: (String) -> Unit) {
    val choice = speak.choice
    val screens = listOf(speak.copy(choice = "").of(PackLang.SCREENS), speak.of(PackLang.SCREENS)).filter { it != PackLang.EN }
    if (screens.isEmpty() && stories.none { it.languages.size > 1 }) return
    val others = (stories.flatMap { it.languages } + screens + choice)
        .filter { it.isNotEmpty() && it != PackLang.EN }
        .distinct()
        .sorted()
    val say = screenText()
    SagaCard(Modifier.testTag("saga_language")) {
        Text(say("Language"), color = OptiRootTokens.Ink, fontWeight = FontWeight.Bold)
        SagaNote(say("For the whole app and the stories, on this device only."))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val codes = listOf(PackLang.EN) + others
            // As many columns of at least 110 dp as fit, never more than there are languages.
            val columns = ((maxWidth + 6.dp) / 116.dp).toInt().coerceIn(1, codes.size)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LanguageChoice("", say("Same as this device"), choice == "", Modifier.fillMaxWidth(), onPick)
                codes.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { LanguageChoice(it, languageName(it), choice == it, Modifier.weight(1f), onPick) }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageChoice(code: String, label: String, selected: Boolean, modifier: Modifier, onPick: (String) -> Unit) {
    val say = screenText()
    val spoken = say("Language: {language}", "language" to label)
    Box(
        modifier
            .testTag("saga_language_${code.ifEmpty { "device" }}")
            .clip(CardShape)
            .background(if (selected) OptiRootTokens.Panel2 else OptiRootTokens.Panel)
            .border(OptiDims.CARD_BORDER.dp, if (selected) OptiRootTokens.Accent else OptiRootTokens.Line, CardShape)
            .selectable(selected = selected, role = Role.RadioButton) { onPick(code) }
            .semantics { contentDescription = spoken }
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (selected) "\u2713 $label" else label,
            color = OptiRootTokens.Ink,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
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
    val say = screenText()
    val title = row.shownTitle(say).first
    // A new window for the second question: the second half of a double tap must not answer it.
    key(sure) {
        when {
            step == StoryStep.UNINSTALL -> SagaQuestion(
                say("Uninstall {title}?", "title" to title),
                say(
                    "The story and its gear go from all your devices.\n\n" +
                        "Your place, gear and finds are remembered. They come back when you install it again.",
                ),
                onClose, say("Uninstall"), say("Cancel"),
            ) { answer(actions.uninstall) }
            step == StoryStep.RESTART -> SagaQuestion(
                say("Start {title} again from the beginning?", "title" to title),
                say("Gear and finds stay. Sparks you spent stay spent. This can't be undone."),
                onClose, say("Start again"), say("Cancel"),
            ) { answer(actions.restart) }
            sure -> SagaQuestion(
                say("Really forget {title}?", "title" to title),
                say("Installing it again will not bring your place, gear or finds back."),
                onClose, say("Yes, forget it"), say("Cancel"),
            ) { answer(actions.forget) }
            else -> SagaQuestion(
                say("Forget {title}?", "title" to title),
                say(
                    "This deletes the story, your place, its gear and your finds on all your devices. " +
                        "If you install it again, it starts as new.\n\n" +
                        "Your tasks, gold, level and other stories stay. Sparks you spent stay spent. " +
                        "A copy of the present game is kept first.",
                ),
                onClose, say("Forget"), say("Cancel"),
            ) { sure = true }
        }
    }
}
