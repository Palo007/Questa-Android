package com.example.saga

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.saga.packs.PackCode
import com.example.saga.packs.PackKind
import com.example.saga.shared.CanPlay
import com.example.saga.shared.GearRow
import com.example.saga.shared.LANTERN_ROAD
import com.example.saga.ui.LocalScreenText
import com.example.saga.ui.ScreenText
import com.example.ui.settings.AppearanceTexts
import com.example.saga.shared.LanternActive
import com.example.saga.shared.LanternGame
import com.example.saga.shared.LanternName
import com.example.saga.shared.LanternPack
import com.example.saga.shared.LanternStory
import com.example.saga.shared.newGame
import com.example.saga.shared.pack
import com.example.saga.shared.withPack
import com.example.saga.ui.PackQuestion
import com.example.saga.ui.PackWork
import com.example.saga.ui.SagaActions
import com.example.saga.ui.SagaScreen
import com.example.saga.ui.StoriesPage
import com.example.saga.ui.StoryActions
import com.example.saga.ui.StoryRow
import com.example.saga.ui.StoryState
import com.example.saga.ui.StoryStep
import com.example.saga.ui.problemText
import com.example.saga.ui.sizeText
import com.example.saga.ui.storyRows
import com.example.ui.freshMainDispatcher
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The stories page: the words are those of SCREENS-PACKAGES.md, the same as on the web. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SagaPacksTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    // ------------------------------------------------------------ the list

    private fun label(
        title: String = "The Moss Stair",
        author: String = "Ann",
        summary: String = "A short climb.",
        version: Int = 1,
        accent: String? = "#5a7f3c",
    ) = PackLabel("moss", version, version, title, summary, author, "CC0", 7, "art/cover.webp", accent, files = emptyList())

    private fun info(title: String = "The Moss Stair", summary: String = "A short climb.") =
        PackInfo(label(title, summary = summary), null, "Drawn by Ann.", 1_572_864)

    private val road = newGame(0, "UTC", "a", "g")
    private val story = LanternStory(epoch = 0, run = 0, content = 1)
    private val books = mapOf(LANTERN_ROAD to PackBook(SagaBook(), 1), "moss" to PackBook(SagaBook(), 1))

    private fun moss(on: Boolean = true, story: LanternStory? = this.story) =
        LanternPack("moss", on = on, name = LanternName(1, "Old title", "Ann"), story = story)

    private fun rows(game: LanternGame, books: Map<String, PackBook> = this.books) =
        storyRows(game, books) { if (it == "moss") info() else null }

    private fun mossIn(game: LanternGame, books: Map<String, PackBook> = this.books) = rows(game, books).single { it.id == "moss" }

    @Test fun `each story gets the state of the table`() {
        assertEquals(listOf(StoryState.PLAYING), rows(road).map { it.state })
        assertEquals(StoryState.READY, mossIn(road.withPack(moss())).state)
        assertEquals(StoryState.PLAYING, mossIn(road.withPack(moss()).copy(active = LanternActive("moss", 1))).state)
        assertEquals(StoryState.NO_FILES, mossIn(road.withPack(moss()), books - "moss").state)
        assertEquals(StoryState.NO_FILES, mossIn(road.withPack(moss(story = null))).state)
        assertEquals(StoryState.UPDATE, mossIn(road.withPack(moss(story = story.copy(content = 2)))).state)
        assertEquals(StoryState.REMEMBERED, mossIn(road.withPack(moss(on = false))).state)
        val gear = moss(on = false, story = null).copy(gear = listOf(GearRow("hat", "", 1, 1, 0)))
        assertEquals("gear alone is worth a card", StoryState.REMEMBERED, mossIn(road.withPack(gear)).state)
    }

    @Test fun `a forgotten package is not listed, the Lantern Road always is`() {
        val none = road.withPack(LanternPack("moss", gen = 1, on = false)).withPack(LanternPack(LANTERN_ROAD, gen = 1, on = false))
        assertEquals(listOf(LANTERN_ROAD to StoryState.GONE), rows(none).map { it.id to it.state })
        assertEquals("The Lantern Road", rows(none).single().title)
        val newer = road.withPack(road.pack(LANTERN_ROAD)!!.let { it.copy(story = it.story!!.copy(content = 9)) })
        assertEquals("its files come with the app", StoryState.OLD_APP, rows(newer).single().state)
        assertEquals(emptyList<StoryRow>(), storyRows(null, books) { null })
    }

    @Test fun `the active story comes first, then the installed ones, then the remembered ones, each by title`() {
        fun other(id: String, title: String, on: Boolean) = LanternPack(id, on = on, name = LanternName(1, title, "x"), story = story)
        val game = listOf(other("a", "zebra", true), other("b", "Apple", true), other("c", "Aaa", false), other("d", "Zoo", true))
            .fold(road) { g, p -> g.withPack(p) }.copy(active = LanternActive("d", 1))
        assertEquals(listOf("d", "b", LANTERN_ROAD, "a", "c"), storyRows(game, books) { null }.map { it.id })
    }

    @Test fun `title and author are those of the files here, else those the game remembers`() {
        assertEquals("The Moss Stair" to "Ann", mossIn(road.withPack(moss())).let { it.title to it.author })
        assertEquals("Old title", mossIn(road.withPack(moss(on = false))).title)
        assertEquals("This story", mossIn(road.withPack(moss(on = false).copy(name = LanternName()))).title)
    }

    @Test fun `only a story that has begun can start again`() {
        assertFalse(StoryStep.RESTART in mossIn(road.withPack(moss())).steps)
        assertTrue(StoryStep.RESTART in mossIn(road.withPack(moss(story = story.copy(prologueWalked = 1)))).steps)
    }

    @Test fun `sizes have one digit and are never zero`() {
        assertEquals(listOf("0.1 MB", "1.5 MB", "60.0 MB"), listOf(10L, 1_572_864L, 62_914_560L).map(::sizeText))
    }

    @Test fun `every code has its words, and the small line names code and path`() {
        val damaged = "This file is not a story package, or it is damaged. Try to download it again."
        val broken = "This story package is damaged. Try to download it again."
        val words = mapOf(
            PackCode.E_TOO_BIG to "This file is too big. A story can have up to 60 MB.",
            PackCode.E_ZIP to damaged, PackCode.E_ZIP_PACKED to damaged, PackCode.E_NO_MANIFEST to damaged,
            PackCode.E_NEWER to "This story needs a newer Questa. Update the app first.",
            PackCode.E_OLDER to "You already have a newer version of this story.",
            PackCode.E_SAME to "This is a different file with the same version number. Ask the author for a new version.",
            PackCode.E_REMOVED to "This version does not fit the one you have: parts of the story are missing. Your story was not changed.",
            PackCode.E_SPACE to "There is not enough space on this device.",
            PackCode.E_HASH to broken, PackCode.E_FILES to broken,
            PackCode.E_PICTURE to "A picture in this story can't be shown. Tell the author.",
        )
        PackCode.entries.forEach {
            val text = words[it] ?: "There is a mistake in this story package. Tell the author."
            assertEquals(text to "$it en/1.json", problemText(PackProblem.Refused(it, "en/1.json")))
        }
        assertEquals("E_ZIP", problemText(PackProblem.Refused(PackCode.E_ZIP)).second)
        assertEquals("Questa can't keep story files on this device now.", problemText(PackProblem.NoStorage).first)
        assertEquals("That did not work. Nothing was changed.", problemText(PackProblem.NoGame).first)
    }

    // ------------------------------------------------------------ the page

    private val done = mutableListOf<String>()
    private var enter: (Boolean) -> Unit = {}
    private val actions = StoryActions(
        play = { id, then -> done += "play $id"; enter = then }, restart = { done += "restart $it" }, uninstall = { done += "uninstall $it" },
        forget = { done += "forget $it" }, installRoad = { done += "road $it" }, pickFile = { done += "file" },
        installFile = { done += "install" }, drop = { done += "drop" },
        export = { done += "export ${it.fileName}" },
        language = { done += "language $it" },
    )

    private fun row(state: StoryState, title: String = "The Moss Stair", info: PackInfo? = null) =
        StoryRow("moss", title, "Ann", state, begun = true, info = info)

    private fun show(
        work: PackWork = PackWork(),
        speak: Speak = Speak(),
        stories: () -> List<StoryRow> = { emptyList() },
    ) = rule.setContent {
        Column(Modifier.verticalScroll(rememberScrollState())) { StoriesPage(stories(), work, actions, speak) { actions.play(it) {} } }
    }

    private val managed = listOf("restart", "uninstall", "forget")

    @Test fun `the page speaks Slovak`() {
        val say = ScreenText("sk", ScreenText.read(File("src/main/assets/lantern-ui/sk.json").readText()))
        rule.setContent {
            CompositionLocalProvider(LocalScreenText provides say) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StoriesPage(listOf(row(StoryState.READY)), PackWork(), actions, Speak()) {}
                }
            }
        }
        rule.onNodeWithText("Príbehy").assertDoesNotExist() // the bar above the page says it
        rule.onNodeWithText("Nainštalované.").assertExists()
        rule.onNodeWithText("Autor: Ann").assertExists()
        rule.onNodeWithContentDescription("Pokračovať v tomto príbehu: The Moss Stair").assertExists()
        rule.onNodeWithContentDescription("Spravovať: The Moss Stair").assertExists()
    }

    /** Opens "Manage" first when the step waits there. */
    private fun tap(tag: String) {
        val (step, id) = tag.removePrefix("saga_").split("_", limit = 2) + ""
        if (step in managed && rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) tap("saga_manage_$id")
        val node = rule.onNodeWithTag(tag)
        if (tag !in bars) node.performScrollTo()
        node.performClick()
        rule.waitForIdle()
    }

    private val tabs = listOf("saga_story_tab", "saga_hero", "saga_gear", "saga_chronicle")

    /** What stays in place above and under the page: there is nothing to scroll to. */
    private val bars = tabs + "saga_back" + "saga_stories"

    @Test fun `each state shows its line and its buttons, no others`() {
        var state by mutableStateOf(StoryState.PLAYING)
        show { listOf(row(state)) }
        val table = mapOf(
            StoryState.PLAYING to ("You are playing this story." to listOf("Continue this story", "Start again", "Uninstall", "Forget this story")),
            StoryState.READY to ("Installed." to listOf("Continue this story", "Start again", "Uninstall", "Forget this story")),
            StoryState.NO_FILES to ("Its files are not on this device." to listOf("Install here", "Uninstall", "Forget this story")),
            StoryState.UPDATE to ("You have already read on with a newer version of this story." to
                listOf("Install the newer version", "Uninstall", "Forget this story")),
            StoryState.REMEMBERED to ("Uninstalled. Your place and gear are remembered." to listOf("Install again", "Forget this story")),
            StoryState.GONE to ("Not installed." to listOf("Install")),
        )
        tap("saga_manage_moss") // stays open while the state changes
        table.forEach { (now, card) ->
            state = now
            rule.waitForIdle()
            rule.onNodeWithText(card.first).assertExists()
            StoryStep.entries.forEach {
                val label = row(now).label(it)
                rule.onAllNodesWithText(label).assertCountEquals(if (label in card.second) 1 else 0)
            }
        }
        rule.onNodeWithText("by Ann").assertExists()
    }

    @Test fun `play asks nothing, and the buttons name their story`() {
        show { listOf(row(StoryState.READY).copy(begun = false)) }
        tap("saga_manage_moss")
        rule.onNodeWithContentDescription("Uninstall The Moss Stair. ${StoryStep.UNINSTALL.means}").assertExists()
        rule.onNodeWithContentDescription("Play this story: The Moss Stair").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("play moss"), done)
    }

    @Test fun `Manage says what each step means, one card at a time`() {
        show { listOf(row(StoryState.READY), StoryRow("fern", "The Fern Gate", "", StoryState.READY)) }
        rule.onNodeWithText("Uninstall").assertDoesNotExist()
        tap("saga_manage_moss")
        listOf(
            "Put the story away on all your devices, with its gear. Your place, gear and finds are remembered: " +
                "install it again and you go on where you stopped.",
            "Delete the story with your place, gear and finds on all your devices. If you install it again, it starts as new.",
            "Your tasks, gold, level and other stories always stay as they are.",
        ).forEach { rule.onNodeWithText(it).assertExists() }
        tap("saga_manage_fern")
        rule.onNodeWithTag("saga_uninstall_moss").assertDoesNotExist()
        rule.onNodeWithTag("saga_uninstall_fern").assertExists()
        tap("saga_manage_fern")
        rule.onNodeWithText("Uninstall").assertDoesNotExist()
    }

    @Test fun `a story that comes with the app is never offered to leave, another one is`() {
        val leaves = setOf(StoryStep.UNINSTALL, StoryStep.FORGET)
        StoryState.entries.forEach { state ->
            val own = StoryRow(LANTERN_ROAD, "The Lantern Road", "", state, begun = true)
            assertEquals("$state", state.steps.filter { it !in leaves }, own.steps)
            assertEquals("$state", state.steps, row(state).steps)
        }
    }

    @Test fun `the card of the built-in story has no Uninstall and no Forget in any state`() {
        var state by mutableStateOf(StoryState.PLAYING)
        show { listOf(StoryRow(LANTERN_ROAD, "The Lantern Road", "", state, begun = true), row(StoryState.READY)) }
        tap("saga_manage_$LANTERN_ROAD")
        rule.onNodeWithTag("saga_restart_$LANTERN_ROAD").assertExists()
        StoryState.entries.forEach {
            state = it
            rule.waitForIdle()
            rule.onNodeWithTag("saga_uninstall_$LANTERN_ROAD").assertDoesNotExist()
            rule.onNodeWithTag("saga_forget_$LANTERN_ROAD").assertDoesNotExist()
        }
        tap("saga_manage_moss")
        rule.onNodeWithTag("saga_uninstall_moss").assertExists()
        rule.onNodeWithTag("saga_forget_moss").assertExists()
    }

    @Test fun `a package needs a file, the Lantern Road does not`() {
        show { listOf(row(StoryState.NO_FILES), StoryRow(LANTERN_ROAD, "The Lantern Road", "", StoryState.GONE)) }
        tap("saga_here_moss")
        tap("saga_install_$LANTERN_ROAD")
        tap("saga_install_file")
        assertEquals(listOf("file", "road INSTALL", "file"), done)
    }

    private fun asks(tag: String, title: String, text: String, yes: String, action: String) {
        show { listOf(row(StoryState.READY)) }
        tap(tag)
        rule.onNodeWithTag("dialog_title").assertTextEquals(title)
        rule.onNodeWithTag("dialog_text").assertTextEquals(text)
        rule.onNodeWithTag("confirm_no").performClick()
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
        assertEquals("Cancel changes nothing", emptyList<String>(), done)
        tap(tag)
        rule.onNodeWithTag("confirm_yes").assertTextEquals(yes).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
        assertEquals(listOf(action), done)
    }

    @Test fun `uninstall asks first`() = asks(
        "saga_uninstall_moss", "Uninstall The Moss Stair?",
        "The story and its gear go from all your devices.\n\n" +
            "Your place, gear and finds are remembered. They come back when you install it again.",
        "Uninstall", "uninstall moss",
    )

    @Test fun `start again asks first`() = asks(
        "saga_restart_moss", "Start The Moss Stair again from the beginning?",
        "Gear and finds stay. Sparks you spent stay spent. This can't be undone.", "Start again", "restart moss",
    )

    @Test fun `forget asks twice, and each question can be cancelled`() {
        show { listOf(row(StoryState.REMEMBERED)) }
        tap("saga_forget_moss")
        rule.onNodeWithTag("dialog_title").assertTextEquals("Forget The Moss Stair?")
        rule.onNodeWithTag("dialog_text").assertTextEquals(
            "This deletes the story, your place, its gear and your finds on all your devices. If you install it again, it starts as new.\n\n" +
                "Your tasks, gold, level and other stories stay. Sparks you spent stay spent. A copy of the present game is kept first.",
        )
        rule.onNodeWithTag("confirm_no").performClick()
        tap("saga_forget_moss")
        rule.onNodeWithTag("confirm_yes").performClick()
        rule.onNodeWithTag("dialog_title").assertTextEquals("Really forget The Moss Stair?")
        rule.onNodeWithTag("dialog_text").assertTextEquals("Installing it again will not bring your place, gear or finds back.")
        rule.onNodeWithTag("confirm_no").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), done)
        tap("saga_forget_moss")
        rule.onNodeWithTag("dialog_title").assertTextEquals("Forget The Moss Stair?")
        rule.onNodeWithTag("confirm_yes").performClick()
        rule.onNodeWithTag("confirm_yes").assertTextEquals("Yes, forget it").performClick()
        rule.waitForIdle()
        assertEquals(listOf("forget moss"), done)
    }

    @Test fun `a question goes away when a sync takes its story away`() {
        var state by mutableStateOf(StoryState.READY)
        show { listOf(row(state)) }
        tap("saga_uninstall_moss")
        rule.onNodeWithTag("confirm_yes").assertExists()
        state = StoryState.REMEMBERED
        rule.waitForIdle()
        rule.onNodeWithTag("confirm_yes").assertDoesNotExist()
    }

    @Test fun `what a package says of itself is there after a tap`() {
        show { listOf(row(StoryState.READY, info = info())) }
        rule.onNodeWithText("A short climb.").assertDoesNotExist()
        tap("saga_about_moss")
        listOf("A short climb.", "Version 1", "For ages 7 and up", "Licence: CC0", "Size: 1.5 MB", "Drawn by Ann.")
            .forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithText("Stories use 1.5 MB on this device.").assertExists()
        tap("saga_about_moss")
        rule.onNodeWithText("Version 1").assertDoesNotExist()
    }

    @Test fun `a story with files here can be exported`() {
        show { listOf(row(StoryState.READY, info = info())) }
        rule.onNodeWithTag("saga_export_moss").assertDoesNotExist()
        tap("saga_about_moss")
        rule.onNodeWithTag("saga_export_moss").assertContentDescriptionEquals("Export this story: The Moss Stair")
        rule.onNodeWithText("Makes a file to keep or to pass on. Your game is not in it.").assertExists()
        tap("saga_export_moss")
        assertEquals(listOf("export ${info().manifest.fileName}"), done)
    }

    @Test fun `nothing is exported while something else runs`() {
        show(PackWork(busy = true)) { listOf(row(StoryState.READY, info = info())) }
        tap("saga_about_moss")
        rule.onNodeWithTag("saga_export_moss").assertIsNotEnabled()
    }

    @Test fun `The Lantern Road says what it is, and can't be exported`() {
        show { listOf(StoryRow(LANTERN_ROAD, "The Lantern Road", "", StoryState.PLAYING)) }
        rule.onNodeWithText("Comes with Questa.").assertDoesNotExist()
        tap("saga_about_$LANTERN_ROAD")
        listOf("A lantern, a river and a long road. Finished tasks give sparks, and sparks open new scenes.", "Comes with Questa.", AppearanceTexts.LANTERN_CREDITS)
            .forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithTag("saga_export_$LANTERN_ROAD").assertDoesNotExist()
        rule.onNodeWithText("Version", substring = true).assertDoesNotExist()
    }

    @Test fun `without packages nothing is said about their size`() {
        show { listOf(StoryRow(LANTERN_ROAD, "The Lantern Road", "", StoryState.PLAYING)) }
        rule.onNodeWithText("Stories use", substring = true).assertDoesNotExist()
        rule.onNodeWithText("by ", substring = true).assertDoesNotExist()
    }

    @Test fun `while a file is read every button is off`() {
        show(PackWork(busy = true, checking = true)) { listOf(row(StoryState.READY)) }
        rule.onNodeWithText("Checking the story...").assertExists()
        tap("saga_manage_moss")
        listOf("saga_play_moss", "saga_restart_moss", "saga_uninstall_moss", "saga_forget_moss", "saga_install_file")
            .forEach { rule.onNodeWithTag(it).assertIsNotEnabled() }
    }

    @Test fun `a problem is said with its code`() {
        show(PackWork(problem = PackProblem.Refused(PackCode.E_HASH, "art/cover.webp")))
        rule.onNodeWithText("This story package is damaged. Try to download it again.", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("E_HASH art/cover.webp", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("saga_install_file").assertIsEnabled()
    }

    // ------------------------------------------------------------ the question before an install

    private fun choice(kind: PackKind, label: PackLabel = label(), otherAuthor: String? = null) =
        PackChoice(label, kind, 0, otherAuthor, ByteArray(0), ByteArray(2_097_152))

    private fun ask(choice: PackChoice, busy: Boolean = false) =
        show(PackWork(busy = busy, question = PackQuestion(choice))) { listOf(row(StoryState.READY)) }

    @Test fun `a new package is shown before it is installed`() {
        ask(choice(PackKind.NEW))
        listOf("The Moss Stair", "by Ann", "A short climb.", "For ages 7 and up", "Licence: CC0", "Size: 2.0 MB", "Install")
            .forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithTag("saga_careful").assertDoesNotExist()
        rule.onNodeWithTag("saga_play_moss").assertDoesNotExist()
        tap("saga_package_no")
        assertEquals(listOf("drop"), done)
        tap("saga_package_yes")
        assertEquals(listOf("drop", "install"), done)
    }

    @Test fun `an update names its version`() {
        ask(choice(PackKind.UPDATE, label(version = 3)))
        rule.onNodeWithText("Update to version 3").assertExists()
    }

    @Test fun `the same file once more is a repair`() {
        ask(choice(PackKind.REPAIR))
        rule.onNodeWithText("Install again").assertExists()
    }

    @Test fun `another author is named first`() {
        ask(choice(PackKind.UPDATE, otherAuthor = "Bob"))
        rule.onNodeWithTag("saga_careful").assertTextEquals("Careful: the story you had under this name was by Bob. This one is by Ann.")
    }

    @Test fun `while it is installed the question can't be answered again`() {
        ask(choice(PackKind.NEW), busy = true)
        rule.onNodeWithTag("saga_package_yes").assertIsNotEnabled()
        rule.onNodeWithTag("saga_package_no").assertIsNotEnabled()
    }

    // ------------------------------------------------------------ foreign text, small screens, the whole screen

    private val hostile = "<b onclick=x>\$name {word} %s</b>"

    @Test fun `foreign text is shown as it is`() {
        show { listOf(row(StoryState.READY, hostile, info(hostile, "$hostile!"))) }
        rule.onNodeWithText(hostile).assertExists()
        tap("saga_about_moss")
        rule.onNodeWithText("$hostile!").assertExists()
        tap("saga_uninstall_moss")
        rule.onNodeWithTag("dialog_title").assertTextEquals("Uninstall $hostile?")
    }

    private fun small(work: PackWork, stories: List<StoryRow>) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            Column(Modifier.verticalScroll(rememberScrollState())) { StoriesPage(stories, work, actions) {} }
        }
    }

    private fun roomFor(tags: List<String>) = tags.forEach {
        rule.onNodeWithTag(it).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `a small screen with large text has room for every button`() {
        small(PackWork(), listOf(row(StoryState.READY, "A long title ".repeat(8), info())))
        tap("saga_manage_moss")
        roomFor(
            listOf(
                "saga_play_moss", "saga_about_moss", "saga_manage_moss", "saga_restart_moss", "saga_uninstall_moss", "saga_forget_moss",
                "saga_install_file",
            ),
        )
        tap("saga_about_moss")
        roomFor(listOf("saga_export_moss"))
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `the question of a package fits a small screen too`() {
        small(PackWork(question = PackQuestion(choice(PackKind.UPDATE, label(summary = "Long words. ".repeat(60)), "Bob"))), emptyList())
        roomFor(listOf("saga_package_yes", "saga_package_no"))
    }

    private fun selectedIs(tag: String) = tabs.forEach {
        val node = rule.onNodeWithTag(it).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        if (it == tag) node.assertIsSelected() else node.assertIsNotSelected()
    }

    @Test fun `the bar shows which page is open, and its pages lead back to the story`() {
        var closed = 0
        rule.setContent { SagaScreen(SagaView(ready = true), SagaBook(), SagaActions(), { closed++ }) }
        selectedIs("saga_story_tab")
        listOf("saga_hero", "saga_gear", "saga_chronicle").forEach {
            tap(it)
            selectedIs(it)
            rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Back")
            tap("saga_back")
            selectedIs("saga_story_tab")
        }
        tap("saga_hero")
        tap("saga_story_tab")
        selectedIs("saga_story_tab")
        assertEquals(0, closed)
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Close")
        tap("saga_back")
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `the bars stay in reach on a small screen with large text`() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                SagaScreen(SagaView(ready = true, embers = 3), SagaBook(title = "The Lantern Road"), SagaActions(), onClose = {})
            }
        }
        bars.forEach {
            val node = rule.onNodeWithTag(it).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("$it at $bounds", bounds.left >= 0.dp && bounds.right <= 320.dp)
        }
        val widths = tabs.map { rule.onNodeWithTag(it).getUnclippedBoundsInRoot().let { b -> (b.right - b.left).value } }
        assertEquals(widths.min(), widths.max(), 1f)
        val page = rule.onNodeWithTag("saga_scroll").getUnclippedBoundsInRoot()
        assertTrue("the page ends above the bar", page.bottom <= rule.onNodeWithTag("saga_hero").getUnclippedBoundsInRoot().top)
        assertTrue("and begins under the top bar", page.top >= rule.onNodeWithTag("saga_stories").getUnclippedBoundsInRoot().bottom)
    }

    @Test fun `the stories page has no tabs, and Back on it closes`() {
        val view = SagaView(ready = true, next = NextStep.None(CanPlay.OFF))
        var closed = 0
        rule.setContent {
            SagaScreen(view, SagaBook(), SagaActions(), { closed++ }, stories = listOf(row(StoryState.READY)), storyActions = actions)
        }
        tap("saga_stories")
        rule.onNodeWithTag("saga_story_moss").assertExists()
        (tabs + "saga_stories" + "saga_embers").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        rule.onAllNodesWithText("Stories").assertCountEquals(1) // the title alone
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Close")
        tap("saga_back")
        assertEquals(1, closed)
    }

    private val begin = SagaBook(title = "The Lantern Road", prologue = listOf("s1"))
    private val newcomer = SagaView(ready = true, pack = LANTERN_ROAD, book = begin, next = NextStep.Prologue("s1"))

    /** The button of the welcome is part of the page, not of a bar. */
    private fun allStoriesOfTheWelcome() {
        rule.onNodeWithTag("saga_stories").assertTextEquals("All stories").performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun `before the first start Back on the stories page goes to the welcome`() {
        var closed = 0
        rule.setContent {
            SagaScreen(newcomer, begin, SagaActions(), { closed++ }, stories = listOf(row(StoryState.READY)), storyActions = actions)
        }
        (tabs + "saga_embers").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        allStoriesOfTheWelcome()
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Back")
        tap("saga_back")
        rule.onNodeWithTag("saga_story_moss").assertDoesNotExist()
        rule.onNodeWithTag("saga_welcome").assertExists()
        assertEquals("the message of the page is dropped", listOf("drop"), done)
        assertEquals(0, closed)
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Close")
        tap("saga_back")
        assertEquals(1, closed)
    }

    private fun scene(id: String) = OpenScene(Scene(id = id, title = "Scene $id", text = "Text.", choices = emptyList()), emptyList(), null)

    @Test fun `play leads into the text of the story, once it is on the table`() {
        var view by mutableStateOf(SagaView(ready = true, pack = "fern", scene = scene("f1")))
        var closed = 0
        rule.setContent {
            SagaScreen(view, SagaBook(title = "T"), SagaActions(), { closed++ }, stories = listOf(row(StoryState.READY)), storyActions = actions)
        }
        tap("saga_stories")
        tap("saga_play_moss")
        rule.onNodeWithTag("saga_story_moss").assertExists() // it may still fail
        rule.runOnIdle { enter(true) }
        rule.waitForIdle()
        rule.onNodeWithText("Scene f1").assertDoesNotExist() // not the text of the old story
        view = view.copy(pack = "moss", scene = scene("m1"))
        rule.waitForIdle()
        rule.onNodeWithText("Scene m1").assertExists()
        rule.onNodeWithTag("saga_next").assertDoesNotExist() // that is the road

        tap("saga_stories")
        tap("saga_play_moss")
        rule.runOnIdle { enter(false) }
        rule.waitForIdle()
        rule.onNodeWithTag("saga_next").assertExists()
        tap("saga_back")
        assertEquals(1, closed)
    }

    @Test fun `play that did not work, or whose page was left, leads nowhere`() {
        var view by mutableStateOf(newcomer)
        rule.setContent {
            SagaScreen(view, begin, SagaActions(), {}, stories = listOf(row(StoryState.READY)), storyActions = actions)
        }
        val moss = SagaView(ready = true, pack = "moss", scene = scene("m1"))
        allStoriesOfTheWelcome()
        tap("saga_play_moss")
        view = moss
        rule.waitForIdle()
        rule.onNodeWithTag("saga_story_moss").assertExists()
        // Only before the first start the list can be left for another page.
        view = newcomer
        rule.waitForIdle()
        tap("saga_back")
        view = moss
        rule.runOnIdle { enter(true) }
        rule.waitForIdle()
        rule.onNodeWithTag("saga_next").assertExists()
        rule.onNodeWithText("Text.").assertDoesNotExist()
        tap("saga_stories")
        rule.onNodeWithTag("saga_story_moss").assertExists()
    }

    @Test fun `Back from the question of a package goes to the list`() {
        var work by mutableStateOf(PackWork(busy = true, checking = true))
        rule.setContent {
            SagaScreen(
                SagaView(ready = true), SagaBook(), SagaActions(), onClose = {}, stories = listOf(row(StoryState.READY)), packWork = work,
                storyActions = StoryActions(drop = { work = PackWork() }),
            )
        }
        rule.onNodeWithText("Checking the story...").assertExists() // the file came back after a restart of the app
        work = PackWork(question = PackQuestion(choice(PackKind.NEW)))
        rule.waitForIdle()
        rule.onNodeWithTag("saga_package").assertExists()
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Back")
        tap("saga_back")
        rule.onNodeWithTag("saga_package").assertDoesNotExist()
        rule.onNodeWithTag("saga_story_moss").assertExists()
        rule.onNodeWithTag("saga_back").assertContentDescriptionEquals("Close")
    }

    @Test fun `an open scene does not turn into that of another story`() {
        var view by mutableStateOf(SagaView(ready = true, pack = "moss", scene = scene("m1")))
        rule.setContent { SagaScreen(view, SagaBook(title = "T"), SagaActions(), onClose = {}) }
        tap("saga_next")
        rule.onNodeWithText("Scene m1").assertExists()
        view = view.copy(pack = "fern", scene = scene("f1"))
        rule.waitForIdle()
        rule.onNodeWithTag("saga_next").assertExists()
        rule.onNodeWithText("Text.").assertDoesNotExist()
    }

    // ------------------------------------------------------------ the story language

    private val slovak = mapOf("sk" to mapOf("manifest/title" to "Machové schody", "manifest/summary" to "Krátky výstup."))

    private fun slovakInfo() = PackInfo(label(), null, "Drawn by Ann.", 1_572_864, slovak)

    private fun inLanguages(vararg codes: String) = row(StoryState.READY).copy(languages = codes.toSet())

    private fun SemanticsNodeInteraction.assertLanguage(tag: String) = assertEquals(
        tag,
        fetchSemanticsNode().config[SemanticsProperties.Text].single().spanStyles.single().item.localeList!![0].toLanguageTag(),
    )

    @Test fun `without a second language there is no choice`() {
        show(speak = Speak(device = listOf("en-US", "de"))) { listOf(inLanguages("en"), StoryRow(LANTERN_ROAD, "The Lantern Road", "", StoryState.READY)) }
        rule.onNodeWithTag("saga_language").assertDoesNotExist()
        rule.onNodeWithText("Language").assertDoesNotExist()
    }

    @Test fun `Slovak screens keep the choice without a Slovak story`() {
        show(speak = Speak(choice = "sk")) { listOf(inLanguages("en")) }
        rule.onNodeWithTag("saga_language_sk").assertIsSelected()
        rule.onNodeWithTag("saga_language_en").assertExists()
    }

    @Test fun `English chosen on a Slovak phone can be taken back without a Slovak story`() {
        show(speak = Speak(choice = "en", device = listOf("sk-SK"))) { listOf(inLanguages("en")) }
        rule.onNodeWithTag("saga_language_en").assertIsSelected()
        rule.onNodeWithTag("saga_language_sk").assertExists()
    }

    @Test fun `the choice lists the device, English and the other languages by their own names`() {
        show { listOf(inLanguages("en", "sk")) }
        rule.onNodeWithText("For the whole app and the stories, on this device only.").assertExists()
        rule.onNodeWithTag("saga_language_device").assertIsSelected().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("saga_language_en").assertIsNotSelected().assertTextEquals("English")
        rule.onNodeWithTag("saga_language_device").assertTextEquals("\u2713 Same as this device")
        fun width(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot().let { (it.right - it.left).value }
        assertEquals("the others share equal columns", width("saga_language_en"), width("saga_language_sk"), 1f)
        assertTrue(width("saga_language_device") > width("saga_language_en"))
        rule.onNodeWithTag("saga_language_sk").assertContentDescriptionEquals("Language: Slovenčina")
        tap("saga_language_sk")
        tap("saga_language_en")
        tap("saga_language_device")
        assertEquals(listOf("language sk", "language en", "language "), done)
    }

    @Test fun `a chosen language that no story has any more stays listed`() {
        show(speak = Speak(choice = "cs")) { listOf(inLanguages("en", "sk")) }
        rule.onNodeWithTag("saga_language_cs").assertIsSelected().assertContentDescriptionEquals("Language: Čeština")
    }

    @Test fun `About is in the language of the story, the facts stay English`() {
        show { listOf(row(StoryState.READY, "Machové schody", slovakInfo()).copy(lang = "sk")) }
        rule.onNodeWithText("Machové schody").assertLanguage("sk")
        tap("saga_about_moss")
        rule.onNodeWithText("Krátky výstup.").assertLanguage("sk")
        listOf("Version 1", "Licence: CC0", "Drawn by Ann.").forEach { rule.onNodeWithText(it).assertExists() }
    }

    @Test fun `the question of a package is in the language it would be read in`() {
        val choice = PackChoice(label(), PackKind.NEW, 0, null, ByteArray(0), ByteArray(1), slovak)
        show(PackWork(question = PackQuestion(choice)), Speak(device = listOf("sk-SK")))
        rule.onNodeWithText("Machové schody").assertLanguage("sk")
        rule.onNodeWithText("Krátky výstup.").assertLanguage("sk")
        rule.onNodeWithText("by Ann").assertExists()
        rule.onNodeWithText("Licence: CC0").assertExists()
    }

    @Test fun `titles and their order follow the language`() {
        val game = road.withPack(moss())
        val here = books + ("moss" to PackBook(SagaBook(), 1, slovak))
        val rows = storyRows(game, here, Speak(choice = "sk")) { if (it == "moss") slovakInfo() else null }
        val row = rows.single { it.id == "moss" }
        assertEquals(listOf("Machové schody", "sk"), listOf(row.title, row.lang))
        assertEquals(setOf("en", "sk"), row.languages)
        assertEquals(listOf(LANTERN_ROAD, "moss"), rows.map { it.id })
    }
}
