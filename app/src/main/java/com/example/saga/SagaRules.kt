package com.example.saga

import com.example.saga.shared.LanternDay

/** Small rules of the full saga, the same in the web app (CONTRACT-SAGA.md). They ask the English book only. */
object SagaRules {
    /** So many tasks are named as helpers. */
    const val HELPERS = 3

    /** 1 while the word that wards the stage of this scene is saved. [words] = the saved ones, no defaults. */
    fun ward(book: SagaBook, sceneId: String, words: Map<String, String>): Int =
        if (book.stageOf(sceneId)?.ward?.let { it in words } == true) 1 else 0

    /** The paragraphs that follow the text of [scene] for this hero, words not filled in. */
    fun also(scene: Scene, hero: HeroFacts): List<String> =
        scene.also.filter { SagaEngine.meets(it.requires, hero) }.map { it.text }

    /** The titles of the tasks with most strikes. [rows] = task id to strikes, [titles] = the tasks known here. */
    fun helpers(rows: List<Pair<String, Long>>, titles: Map<String, String>): List<String> = rows
        .filter { it.first.isNotEmpty() && it.first in titles }
        .groupingBy { it.first }.fold(0L) { sum, row -> sum + row.second }
        .entries.filter { it.value > 0 }
        .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .take(HELPERS).map { titles.getValue(it.key) }

    /** Which picture of `progress` shows for so many finished tasks; -1 = none. */
    fun progress(book: SagaBook, done: Int): Int = book.progress.indexOfLast { it.at <= done }

    /** Finished tasks: one task counts once a day. */
    fun done(days: List<LanternDay>): Int = days.sumOf { it.tasks.size }

    /** Whether today's find is brought by the finder. [stage] = the one the hero stands in. */
    fun finder(book: SagaBook, memories: Collection<String>, stage: Int): Boolean =
        book.finder?.let { it.memory in memories && stage >= it.stage } == true

    /** The title of the saga. [choices] = scene to choice, in the order they were made. */
    fun title(book: SagaBook, choices: List<Pair<String, String>>): String? {
        val last = choices.lastOrNull { made -> book.titles.any { it.scene == made.first } } ?: return null
        return book.titles.firstOrNull { it.scene == last.first && it.choice == last.second }?.title
    }
}
