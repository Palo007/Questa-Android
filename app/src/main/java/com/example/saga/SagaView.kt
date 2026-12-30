package com.example.saga

import com.example.saga.shared.CanPlay
import com.example.saga.shared.GearRow
import com.example.saga.shared.LanternGear
import com.example.saga.shared.ref

/** What the screens show. Built by [SagaRepository]; plain data, no Android. */

data class SagaView(
    /** False until the first read is done. */
    val ready: Boolean = false,
    /** The stored game is damaged or from a newer app: nothing is counted or played. */
    val broken: Boolean = false,
    /** A newer app made the game, here or in Dropbox: nothing is counted or played until the update. */
    val newer: Boolean = false,
    /** The active story, "" = none. Its parts below are empty when it can't be played, see [NextStep.None]. */
    val pack: String = "",
    /** Its title as the game remembers it, for a story without files. */
    val title: String = "",
    /** The book of [pack]; null when it can't be played here. */
    val book: SagaBook? = null,
    /** The language [book] and the other story texts are in. */
    val lang: String = "en",
    val embers: Int = 0,
    val classId: String? = null,
    val virtues: Map<Virtue, Int> = emptyMap(),
    /** Memory ids, in the order they were gained. */
    val memories: List<String> = emptyList(),
    /** Item ids carried. */
    val items: List<String> = emptyList(),
    /** `{nemesis}` and friends, defaults filled in. */
    val words: Map<String, String> = emptyMap(),
    /** The scene on the table, or null (then see [next]). */
    val scene: OpenScene? = null,
    val next: NextStep = NextStep.RoadGoesOn,
    val chronicle: List<ChronicleEntry> = emptyList(),
    /** tagId -> virtue id. */
    val tagLinks: Map<String, String> = emptyMap(),
    /** Road scenes finished, out of [roadLength]. */
    val walked: Int = 0,
    val roadLength: Int = 0,
    /** The Shade of the stage the hero is in, standing or fallen; null when there is none. */
    val shade: ShadeView? = null,
    val today: TodayView = TodayView(),
    /** The user's habits and dailies, for links and the vow. */
    val tasks: List<TaskRef> = emptyList(),
    /** taskId -> virtue id. */
    val taskLinks: Map<String, String> = emptyMap(),
    /** Tasks counted towards the next point of each virtue. */
    val virtueProgress: Map<Virtue, Int> = emptyMap(),
    /** The tasks that fed each virtue most. */
    val fedBy: Map<Virtue, List<String>> = emptyMap(),
    /** What happened to each fallen Shade, in order. */
    val fallen: List<FallenShade> = emptyList(),
    /** The road finds, newest first. */
    val finds: List<FindView> = emptyList(),
    val gear: GearView = GearView(),
    /** Titles of the user's own rewards. */
    val rewards: List<String> = emptyList(),
    /** Tasks finished while this story was played, one a day each. */
    val doneTasks: Int = 0,
    /** The picture that grows with [doneTasks]. */
    val village: PictureView? = null,
    /** Titles of the tasks that struck most. */
    val helpers: List<String> = emptyList(),
    /** Null when the story has no page for it. */
    val summary: SagaSummary? = null,
)

data class PictureView(val name: String, val alt: String)

data class FindView(val text: String, val picture: String? = null)

/** The road so far. The user's words are only here once they are saved. */
data class SagaSummary(
    val days: Int,
    val tasks: Int,
    val fallen: Int,
    /** The title the user chose for the saga. */
    val title: String? = null,
    val kept: List<KeptRow> = emptyList(),
)

/** A line of the story and the user's own words behind it. */
data class KeptRow(val label: String, val words: List<String>)

/** The hero as he is drawn. */
data class HeroLook(
    val classId: String? = null,
    /** Slot -> worn item, only for slots that have one, in the order of `LanternGear.SLOTS`. */
    val worn: Map<String, LanternGear.Owned> = emptyMap(),
    /** `skin`, `hair`, `haircolor`, `face`, defaults filled in. */
    val looks: Map<String, Int> = emptyMap(),
)

/** One item the user has. [row] holds its present virtue and level. */
data class OwnedGear(val pack: String, val info: GearInfo, val row: GearRow, val worn: Boolean) {
    /** Names the item in the steps for owned gear. */
    val ref: String get() = ref(pack, info.id)
}

data class ShopGear(val pack: String, val info: GearInfo)

/** A fallen Shade of [pack] left something: the user takes one of [items]. */
data class GearPick(val pack: String, val stage: Long, val shadeName: String, val items: List<GearInfo>)

data class GearView(
    val hero: HeroLook = HeroLook(),
    /** What the worn gear adds to a roll, for every virtue. */
    val bonus: Map<Virtue, Int> = emptyMap(),
    val waiting: GearPick? = null,
    /** Slot -> owned items, only for slots that have some. */
    val owned: Map<String, List<OwnedGear>> = emptyMap(),
    /** Of all packs that are on and have their files here. */
    val shop: List<ShopGear> = emptyList(),
    val price: Int = LanternGear.PRICE,
    val attunePrice: Int = LanternGear.ATTUNE,
    val temperPrice: Int = LanternGear.TEMPER,
    /** The character's gold. */
    val gold: Double = 0.0,
)

data class ShadeView(
    val name: String,
    val picture: String?,
    val pictureAlt: String?,
    /** How it arrives, or how it fell. */
    val text: String,
    val health: Int,
    /** Strikes landed, at most [health]. */
    val damage: Int,
    val fallen: Boolean,
    /** Title of the vowed task, or null when no vow is made in this stage or its task can no longer strike. */
    val vow: String?,
    /** A later stage has a Shade too, so strikes after this one fell still help. */
    val moreToCome: Boolean = true,
)

data class FallenShade(val name: String, val text: String, val picture: PictureView? = null)

data class TaskRef(
    val id: String,
    val title: String,
    val type: String,
    /** False for habits that can never strike: tally-only ones and those without a plus. */
    val canStrike: Boolean = true,
)

data class StrikeLine(val title: String, val strikes: Int, val notes: Set<StrikeNote>)

data class TodayView(
    val strikes: List<StrikeLine> = emptyList(),
    /** Different tasks until the next ember; null = no more today. */
    val toNextEmber: Int? = 1,
    /** Different tasks until today's find; null when [find] is set or there is nothing to find. */
    val toFind: Int? = null,
    val find: FindView? = null,
    /** The story [find] is from. */
    val findPack: String = "",
    /** The picture of who brought [find], null = none, and the line that says so, "" = the hero found it. */
    val finder: PictureView? = null,
    val finderLine: String = "",
    /** Dailies due today and still open; null = none is due. */
    val dailiesLeft: Int? = null,
    val fullLantern: Boolean = false,
)

/** What one look at the log brought in; for the short message after a task. */
data class Collected(
    val embers: Int = 0,
    val strikes: Int = 0,
    val shadeName: String? = null,
    val damage: Int = 0,
    val health: Int = 0,
    val fell: Boolean = false,
    /** The Shade was down already: these strikes are for the next one. */
    val forNext: Boolean = false,
    val fullLantern: Boolean = false,
    val find: Boolean = false,
    /** When the newest counted event happened; 0 = nothing new. */
    val newestAt: Long = 0,
    /** The story that is played, for its words; "" = none. */
    val pack: String = "",
)

sealed interface NextStep {
    /** A free prologue scene. */
    data class Prologue(val sceneId: String) : NextStep
    /** The prologue is over: the user picks a class. */
    data class ChooseClass(val suggested: String?) : NextStep
    /** A free extra scene: the comeback after 0 HP, or the welcome back after days away. */
    data class Extra(val sceneId: String) : NextStep
    /** The next story scene; opening it costs 1 ember. */
    data class Road(
        val sceneId: String,
        val stage: Stage,
        val numberInStage: Int,
        /** The stage's Shade still stands in front of this scene. */
        val guarded: Boolean = false,
    ) : NextStep
    /** All scenes are walked. Embers keep collecting. */
    data object RoadGoesOn : NextStep
    /** No story, or one that can't be played here. [why] is never [CanPlay.OK]. */
    data class None(val why: CanPlay) : NextStep
}

data class OpenScene(
    val scene: Scene,
    val choices: List<ChoiceView>,
    /** Set once a choice is made; then only "Continue" is left. */
    val result: SceneResult? = null,
    /** True when the class skill can be used on a roll now (once per chapter). */
    val skillReady: Boolean = false,
    /** Stage title shown above the scene, or null for prologue and extras. */
    val stageTitle: String? = null,
    /** A task that can stand with the hero on one roll now (once per stage). */
    val ally: String? = null,
    /** More paragraphs, for what this hero has lived through. */
    val also: List<String> = emptyList(),
)

data class ChoiceView(
    val choice: Choice,
    val locked: Boolean,
    /** The dice bonus without the skill and the ally (virtue value, gear and ward); 0 without a roll. */
    val bonus: Int = 0,
    /** How much of [bonus] comes from gear. */
    val gear: Int = 0,
    /** 1 when the user's ward helps, inside [bonus]. */
    val ward: Int = 0,
    /** Null without a roll. */
    val odds: Odds? = null,
    val oddsWithSkill: Odds? = null,
)

data class SceneResult(
    val choiceId: String,
    val choiceText: String,
    val outcome: Outcome,
    /** Null without a roll; then the dice fields are 0. */
    val tier: Tier? = null,
    val die1: Int = 0,
    val die2: Int = 0,
    val bonus: Int = 0,
    val target: Int = 0,
    val skillUsed: Boolean = false,
    val ally: String? = null,
)

data class ChronicleEntry(
    val sceneId: String,
    val title: String,
    val choiceText: String,
    val resultText: String,
    val tier: Tier?,
)
