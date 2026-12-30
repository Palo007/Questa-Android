package com.example.saga.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.entities.TagEntity
import com.example.saga.NextStep
import com.example.saga.SagaBook
import com.example.saga.SagaView
import com.example.saga.Speak
import com.example.saga.shared.LANTERN_ROAD
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.QuestaToastHost
import com.example.ui.visuals.rememberToastState

/** What the screens can ask for. */
data class SagaActions(
    val openNext: () -> Unit = {},
    val choose: (choiceId: String, useSkill: Boolean, inputs: Map<String, String>) -> Unit = { _, _, _ -> },
    /** Like [choose], with a task standing by the hero. */
    val chooseWithAlly: (choiceId: String, useSkill: Boolean, inputs: Map<String, String>) -> Unit = { _, _, _ -> },
    val linkTask: (taskId: String, virtueId: String?) -> Unit = { _, _ -> },
    val vow: (taskId: String) -> Unit = {},
    val finishScene: () -> Unit = {},
    val chooseClass: (classId: String) -> Unit = {},
    val linkTag: (tagId: String, virtueId: String?) -> Unit = { _, _ -> },
    val pickGear: (pack: String, stage: Long, itemId: String) -> Unit = { _, _, _ -> },
    /** [ref] names an owned item; null = take off. */
    val wearGear: (slot: String, ref: String?) -> Unit = { _, _ -> },
    val look: (key: String, value: Int) -> Unit = { _, _ -> },
    val buyGear: (pack: String, itemId: String) -> Unit = { _, _ -> },
    val attuneGear: (ref: String, virtueId: String) -> Unit = { _, _ -> },
    val temperGear: (ref: String) -> Unit = {},
    /** To the page with all stories. */
    val openStories: () -> Unit = {},
    /** Shows a short message. */
    val say: (String) -> Unit = {},
    /** What was typed but not yet chosen, by the ref of "scene/input". */
    val drafts: MutableMap<String, String> = mutableMapOf(),
)

/** The full-screen page of the stories. Draws nothing while closed or switched off. */
@Composable
fun SagaHost(viewModel: SagaViewModel) {
    // Before the page is open: the chosen file may come back after Android restarted the app.
    val pickFile = rememberPackagePicker(viewModel)
    val exportStory = rememberStoryExport(viewModel)
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val open by viewModel.isOpen.collectAsStateWithLifecycle()
    if (!enabled || !open) return

    val view by viewModel.view.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val paying by viewModel.paying.collectAsStateWithLifecycle()
    val stories by viewModel.stories.collectAsStateWithLifecycle()
    val speak by viewModel.language.collectAsStateWithLifecycle()
    val packWork by viewModel.packWork.collectAsStateWithLifecycle()
    // Its own: the messages of the task screen are under this window.
    val toasts = rememberToastState()
    val toast: (String) -> Unit = { toasts.show(it) }
    val assets = LocalContext.current.applicationContext.assets
    // Early, so the pages do not jump when the hero appears.
    LaunchedEffect(Unit) { HeroArtFile.load(assets) }
    // Read in the ACTIVITY composition, as SettingsHost does: inside a Dialog window the insets can be 0.
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The larger of the two, not both: where the Dialog has its own inset the page would end too early.
    val insets = WindowInsets.safeDrawing.union(WindowInsets(bottom = navBottom))
    val actions = SagaActions(
        openNext = viewModel::openNext,
        choose = viewModel::choose,
        chooseWithAlly = viewModel::chooseWithAlly,
        linkTask = viewModel::linkTask,
        vow = viewModel::vow,
        finishScene = viewModel::finishScene,
        chooseClass = viewModel::chooseClass,
        linkTag = viewModel::linkTag,
        pickGear = viewModel::pickGear,
        wearGear = viewModel::wearGear,
        look = viewModel::look,
        buyGear = { pack, item -> viewModel.buyGear(pack, item, toast) },
        attuneGear = { ref, virtue -> viewModel.attuneGear(ref, virtue, toast) },
        temperGear = { viewModel.temperGear(it, toast) },
        say = toast,
        drafts = viewModel.drafts,
    )
    val storyActions = StoryActions(
        play = { id, then -> viewModel.playStory(id, toast, then) },
        restart = { viewModel.restartStory(it, toast) },
        uninstall = { viewModel.uninstallStory(it, toast) },
        forget = { viewModel.forgetStory(it, toast) },
        installRoad = { viewModel.installRoad(it, toast) },
        pickFile = pickFile,
        installFile = { viewModel.installPackage(toast) },
        drop = viewModel::dropPackage,
        export = exportStory,
        language = viewModel::setStoryLanguage,
    )
    Dialog(
        onDismissRequest = viewModel::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(OptiRootTokens.Bg)) {
            SagaScreen(
                view, view.book ?: SagaBook(), actions, viewModel::close, tags,
                paying = paying, stories = stories, packWork = packWork, storyActions = storyActions,
                startPage = viewModel.startPage, opening = viewModel.opening, speak = speak, insets = insets,
            )
            val clear = insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
            QuestaToastHost(toasts, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(clear))
        }
    }
}

/** Why the game is not played, and what helps, in English; null when it is. */
private fun trouble(view: SagaView): String? = when {
    view.newer -> "This game was saved by a newer Questa. Update the app to go on. " +
        "Until then nothing here is counted or played. Your tasks are not affected."
    view.broken -> "The saved game on this phone is damaged. Bring in a backup in Settings: a saved game file with " +
        "\"Load game from a file\" under The Lantern Road, or a Questa backup with \"Import\" under Backup & transfer. " +
        "The damaged game is kept as a safety copy first. Your tasks are not affected."
    else -> null
}

enum class SagaPage { ROAD, STORY, HERO, GEAR, CHRONICLE, STORIES }

/**
 * Stateless apart from which page is shown. The bars stay where they are and the page scrolls between them.
 * Back leads to [onClose] from the road and the list of stories, and to the road from the other pages.
 */
@Composable
fun SagaScreen(
    view: SagaView,
    book: SagaBook,
    actions: SagaActions,
    onClose: () -> Unit,
    tags: List<TagEntity> = emptyList(),
    modifier: Modifier = Modifier,
    paying: Boolean = false,
    stories: List<StoryRow> = emptyList(),
    packWork: PackWork = PackWork(),
    storyActions: StoryActions = StoryActions(),
    startPage: SagaPage = SagaPage.ROAD,
    /** Which opening of the game this is: a new one starts at [startPage], also when Android had put the app away. */
    opening: String = "",
    /** For the stories page; the book and the texts in [view] are already in their language. */
    speak: Speak = Speak(),
    /** The system bars and the keyboard: the bars paint under them. */
    insets: WindowInsets = WindowInsets(0.dp),
) {
    // A file that was chosen before a restart of the app is being checked: its question comes on the stories page.
    val first = if (packWork.checking) SagaPage.STORIES else startPage
    var page by rememberSaveable { mutableStateOf(first) }
    var openedAs by rememberSaveable { mutableStateOf(opening) }
    if (openedAs != opening) {
        openedAs = opening
        page = first
    }
    // The story whose page was opened: that of another one is not shown unasked.
    var openedIn by rememberSaveable { mutableStateOf("") }
    // "Play this story" worked, but the view may still be that of the old story: its id and the page to go to.
    var entering by remember { mutableStateOf<Pair<String, SagaPage>?>(null) }
    fun go(to: SagaPage) {
        entering = null
        if (page == SagaPage.STORIES) storyActions.drop()
        openedIn = view.pack
        page = to
    }
    LaunchedEffect(entering, view.pack) {
        entering?.let { (id, to) -> if (view.pack == id && page == SagaPage.STORIES) go(to) }
    }
    val pageActions = actions.copy(openStories = { go(SagaPage.STORIES) })
    // The story page needs something on the table; otherwise the road is shown.
    val choosing = view.scene == null && view.next is NextStep.ChooseClass
    val noStory = (view.scene == null && !choosing) || view.pack != openedIn
    val words = sagaWords(view.pack)
    val say = screenText(words)
    // Before the first Begin there is only the welcome: no story to leaf through yet. Things from another story stay in reach.
    val neverBegun = words.lantern && view.isFresh(book) && view.gear.owned.isEmpty() && view.finds.isEmpty()
    val shown = if (page == SagaPage.STORY && noStory || page != SagaPage.STORIES && page != SagaPage.STORY && neverBegun) SagaPage.ROAD else page
    // From the list of stories Back leads to the tasks, as from the road; before the first Begin to the welcome.
    val closes = view.broken || shown == SagaPage.ROAD || shown == SagaPage.STORIES && packWork.question == null && !neverBegun
    val back: () -> Unit = {
        when {
            closes -> onClose()
            shown == SagaPage.STORIES && packWork.question != null -> storyActions.drop()
            else -> go(SagaPage.ROAD)
        }
    }
    BackHandler(onBack = back)
    // The list of stories belongs to no story: no sparks and no pages of a story there.
    val inside = view.ready && !view.broken && shown != SagaPage.STORIES && !(shown == SagaPage.ROAD && neverBegun)
    // No system bar is this high, so it is the keyboard: the page needs the room of the tabs then.
    val density = LocalDensity.current
    val typing by remember(insets, density) { derivedStateOf { insets.getBottom(density) > with(density) { 120.dp.roundToPx() } } }
    val tabs = inside && !typing

    CompositionLocalProvider(LocalStoryLang provides view.lang, LocalStories provides stories) {
        Column(modifier.fillMaxSize().background(OptiRootTokens.Bg)) {
            SagaTopBar(
                title = when {
                    shown == SagaPage.STORIES -> AnnotatedString(say("Stories"))
                    book.title.isNotEmpty() -> story(book.title)
                    view.pack == LANTERN_ROAD || !view.ready || view.broken -> AnnotatedString(say(ROAD_TITLE))
                    else -> AnnotatedString(say("Stories"))
                },
                back = if (closes) say("Close") else say("Back"),
                onBack = back,
                sparks = if (inside) say.n("{n} spark", "{n} sparks", view.embers) else null,
                allStories = say("All stories"),
                onAllStories = pageActions.openStories,
                insets = insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
            )
            // Without the tab bar the page itself keeps clear of the system bar.
            val sides = if (tabs) WindowInsetsSides.Horizontal else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
            Box(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(insets.only(sides)), contentAlignment = Alignment.TopCenter) {
                // A new page, story, scene or result starts at the top, and so do the question and the message of a package.
                key(shown, view.pack, view.scene?.scene?.id, view.scene?.result != null, packWork.checking, packWork.question, packWork.problem) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .testTag("saga_scroll"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            Modifier.widthIn(max = OptiRootTokens.AppWidthPx.dp).fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            trouble(view)?.let { SagaCard(Modifier.testTag("saga_trouble")) { SagaBody(say(it)) } }
                            if (!view.ready) {
                                SagaNote(say("The lantern is being lit..."))
                            } else if (!view.broken) {
                                when (shown) {
                                    SagaPage.ROAD -> RoadPage(view, book, pageActions) { go(SagaPage.STORY) }
                                    SagaPage.STORY -> {
                                        val open = view.scene
                                        if (open != null) {
                                            ScenePage(open, view, book, pageActions) { go(SagaPage.ROAD) }
                                        } else {
                                            ClassPage((view.next as? NextStep.ChooseClass)?.suggested, view, book) {
                                                actions.chooseClass(it)
                                                go(SagaPage.ROAD)
                                            }
                                        }
                                    }
                                    SagaPage.HERO -> HeroPage(view, book, tags, actions)
                                    SagaPage.GEAR -> GearPage(view, actions, paying)
                                    SagaPage.CHRONICLE -> ChroniclePage(view)
                                    SagaPage.STORIES -> StoriesPage(stories, packWork, storyActions, speak) { id ->
                                        storyActions.play(id) { onTable -> entering = id to if (onTable) SagaPage.STORY else SagaPage.ROAD }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (tabs) {
                SagaTabBar(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)) {
                    @Composable
                    fun tab(label: String, icon: String, tag: String, to: SagaPage) = SagaTab(
                        label, icon,
                        // A scene or the choice of a class is part of the story.
                        selected = shown == to || to == SagaPage.ROAD && shown == SagaPage.STORY,
                        Modifier.testTag(tag),
                    ) { go(to) }
                    tab(say("Story"), "\uD83D\uDCD6", "saga_story_tab", SagaPage.ROAD)
                    tab(say("Hero"), "\uD83E\uDDD9", "saga_hero", SagaPage.HERO)
                    tab(say("Gear"), "\uD83C\uDF92", "saga_gear", SagaPage.GEAR)
                    tab(say("Chronicle"), "\uD83D\uDCDC", "saga_chronicle", SagaPage.CHRONICLE)
                }
            }
        }
    }
}
