package com.example.saga

import com.example.saga.packs.PackLang
import com.example.saga.shared.LANTERN_CONTENT
import com.example.saga.shared.LANTERN_ROAD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * The checked book of a story package and the number of its content. A book without classes gets the usual ones.
 * [texts] = language code -> key -> text of its other languages.
 */
class PackBook(book: SagaBook, val content: Long, private val texts: Map<String, Map<String, String>> = emptyMap()) {
    /** English: everything is decided, counted and saved with it. */
    val book: SagaBook = if (book.classes.isEmpty()) book.copy(classes = SagaContent.CLASSES) else book

    val languages: Set<String> = texts.keys + PackLang.EN

    private val laid = ConcurrentHashMap<String, SagaBook>()

    /** The book for the screens, made once for a language. */
    fun shown(lang: String): SagaBook {
        val of = texts[lang] ?: return book
        return laid.getOrPut(lang) { PackLang.lay(book, of) }
    }

    /** The title and summary of a package in [lang]; null when it has none. */
    fun title(lang: String): String? = texts[lang]?.get("manifest/title")

    fun summary(lang: String): String? = texts[lang]?.get("manifest/summary")
}

/**
 * The books on this device by pack id, only of packs whose files are here. The first value is complete before a
 * [SagaRepository] gets it; every install and delete gives a new map.
 */
interface PackBooks {
    val books: StateFlow<Map<String, PackBook>>
}

/** Only The Lantern Road, which comes with the app. */
class OwnBook(book: SagaBook, texts: Map<String, Map<String, String>> = emptyMap()) : PackBooks {
    override val books = MutableStateFlow(mapOf(LANTERN_ROAD to PackBook(book, LANTERN_CONTENT, texts)))
}
