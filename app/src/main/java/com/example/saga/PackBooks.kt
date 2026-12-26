package com.example.saga

import com.example.saga.shared.LANTERN_CONTENT
import com.example.saga.shared.LANTERN_ROAD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The checked book of a story package and the number of its content. A book without classes gets the usual ones. */
class PackBook(book: SagaBook, val content: Long) {
    val book: SagaBook = if (book.classes.isEmpty()) book.copy(classes = SagaContent.CLASSES) else book
}

/**
 * The books on this device by pack id, only of packs whose files are here. The first value is complete before a
 * [SagaRepository] gets it; every install and delete gives a new map.
 */
interface PackBooks {
    val books: StateFlow<Map<String, PackBook>>
}

/** Only The Lantern Road, which comes with the app. */
class OwnBook(book: SagaBook) : PackBooks {
    override val books = MutableStateFlow(mapOf(LANTERN_ROAD to PackBook(book, LANTERN_CONTENT)))
}
