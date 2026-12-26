package com.example.saga.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.entities.TagEntity
import com.example.saga.NextStep
import com.example.saga.SagaBook
import com.example.saga.SagaView
import com.example.ui.theme.OptiRootTokens
import com.example.ui.visuals.QuestaToastHost
import com.example.ui.visuals.rememberToastState

/** What the screens can ask for. */
class SagaActions(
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
    /** Shows a short message. */
    val say: (String) -> Unit = {},
    /** What was typed but not yet chosen, by "scene/input". */
    val drafts: MutableMap<String, String> = mutableMapOf(),
)

/** The full-screen page of The Lantern Road. Draws nothing while closed or switched off. */
@Composable
fun SagaHost(viewModel: SagaViewModel) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val open by viewModel.isOpen.collectAsStateWithLifecycle()
    if (!enabled || !open) return

    val view by viewModel.view.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val paying by viewModel.paying.collectAsStateWithLifecycle()
    // Its own: the messages of the task screen are under this window.
    val toasts = rememberToastState()
    val say: (String) -> Unit = { toasts.show(it) }
    val assets = LocalContext.current.applicationContext.assets
    // Early, so the pages do not jump when the hero appears.
    LaunchedEffect(Unit) { HeroArtFile.load(assets) }
    // Read in the ACTIVITY composition, as SettingsHost does: inside a Dialog window the insets can be 0.
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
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
        buyGear = { pack, item -> viewModel.buyGear(pack, item, say) },
        attuneGear = { ref, virtue -> viewModel.attuneGear(ref, virtue, say) },
        temperGear = { viewModel.temperGear(it, say) },
        say = say,
        drafts = viewModel.drafts,
    )
    Dialog(
        onDismissRequest = viewModel::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(OptiRootTokens.Bg).safeDrawingPadding().padding(bottom = navBottom)) {
            SagaScreen(view, view.book ?: SagaBook(), actions, viewModel::close, tags, paying = paying)
            QuestaToastHost(toasts, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** Why the game is not played, and what helps; null when it is. */
private fun trouble(view: SagaView): String? = when {
    view.newer -> "This game was saved by a newer Questa. Update the app to go on. " +
        "Until then nothing here is counted or played. Your tasks are not affected."
    view.broken -> "The saved game on this phone is damaged. Bring in a backup in Settings: a saved game file with " +
        "\"Load game from a file\" under The Lantern Road, or a Questa backup with \"Import\" under Backup & transfer. " +
        "The damaged game is kept as a safety copy first. Your tasks are not affected."
    else -> null
}

internal enum class SagaPage { ROAD, STORY, HERO, GEAR, CHRONICLE }

/** Stateless apart from which page is shown. Back goes to the road first, then calls [onClose]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SagaScreen(
    view: SagaView,
    book: SagaBook,
    actions: SagaActions,
    onClose: () -> Unit,
    tags: List<TagEntity> = emptyList(),
    modifier: Modifier = Modifier,
    paying: Boolean = false,
) {
    var page by rememberSaveable { mutableStateOf(SagaPage.ROAD) }
    val back: () -> Unit = { if (page == SagaPage.ROAD) onClose() else page = SagaPage.ROAD }
    BackHandler(onBack = back)

    // The story page needs something on the table; otherwise the road is shown.
    val choosing = view.scene == null && view.next is NextStep.ChooseClass
    val shown = if (page == SagaPage.STORY && view.scene == null && !choosing) SagaPage.ROAD else page

    Box(modifier.fillMaxSize().background(OptiRootTokens.Bg), contentAlignment = Alignment.TopCenter) {
        // A new page, scene or result starts at the top.
        key(shown, view.scene?.scene?.id, view.scene?.result != null) {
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = back, modifier = Modifier.size(48.dp).testTag("saga_back")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = OptiRootTokens.Ink)
                        }
                        Text(
                            book.title.ifEmpty { "The Lantern Road" },
                            color = OptiRootTokens.Ink,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val embers = if (view.embers == 1) "1 ember" else "${view.embers} embers"
                        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                            Text(
                                embers,
                                color = OptiRootTokens.Gold,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("saga_embers").semantics { contentDescription = "$embers in your lantern" },
                            )
                        }
                        SagaButton("Hero", { page = SagaPage.HERO }, Modifier.testTag("saga_hero"), primary = false)
                        SagaButton("Gear", { page = SagaPage.GEAR }, Modifier.testTag("saga_gear"), primary = false)
                        SagaButton("Chronicle", { page = SagaPage.CHRONICLE }, Modifier.testTag("saga_chronicle"), primary = false)
                    }

                    trouble(view)?.let { SagaCard(Modifier.testTag("saga_trouble")) { SagaBody(it) } }
                    if (!view.ready) {
                        SagaNote("The lantern is being lit...")
                    } else if (!view.broken) {
                        when (shown) {
                            SagaPage.ROAD -> RoadPage(view, book, actions) { page = SagaPage.STORY }
                            SagaPage.STORY -> {
                                val open = view.scene
                                if (open != null) {
                                    ScenePage(open, view, book, actions) { page = SagaPage.ROAD }
                                } else {
                                    ClassPage((view.next as? NextStep.ChooseClass)?.suggested, view, book) {
                                        actions.chooseClass(it)
                                        page = SagaPage.ROAD
                                    }
                                }
                            }
                            SagaPage.HERO -> HeroPage(view, book, tags, actions)
                            SagaPage.GEAR -> GearPage(view, actions, paying)
                            SagaPage.CHRONICLE -> ChroniclePage(view)
                        }
                    }
                }
            }
        }
    }
}
