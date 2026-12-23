package com.example.saga

/** What the screens show. Built by [SagaRepository]; plain data, no Android. */

data class SagaView(
    /** False until the first read is done. */
    val ready: Boolean = false,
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
)

sealed interface NextStep {
    /** A free prologue scene. */
    data class Prologue(val sceneId: String) : NextStep
    /** The prologue is over: the user picks a class. */
    data class ChooseClass(val suggested: String?) : NextStep
    /** A free extra scene: the comeback after 0 HP, or the welcome back after days away. */
    data class Extra(val sceneId: String) : NextStep
    /** The next story scene; opening it costs 1 ember. */
    data class Road(val sceneId: String, val stage: Stage, val numberInStage: Int) : NextStep
    /** All scenes are walked. Embers keep collecting. */
    data object RoadGoesOn : NextStep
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
)

data class ChoiceView(
    val choice: Choice,
    val locked: Boolean,
    /** The dice bonus without the skill (the virtue value); 0 without a roll. */
    val bonus: Int = 0,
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
)

data class ChronicleEntry(
    val sceneId: String,
    val title: String,
    val choiceText: String,
    val resultText: String,
    val tier: Tier?,
)
