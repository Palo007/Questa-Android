package com.example.data.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/**
 * What a forced sync action or the first connection is about to replace, kept as a backup file on
 * this device: this device's data before Dropbox takes its place, or Dropbox's before it is
 * overwritten. The newest [KEEP] of each kind stay.
 */
class SafetyCopies(private val dir: File, private val clock: () -> Long) {

    data class Copy(val file: File, val savedAt: Long, val ofDropbox: Boolean)

    private val _latest = MutableStateFlow(all().firstOrNull())
    val latest: StateFlow<Copy?> = _latest.asStateFlow()

    /** Throws when the copy cannot be written: the caller must then replace nothing. */
    @Synchronized
    fun save(ofDropbox: Boolean, text: String) {
        dir.mkdirs()
        val name = "${clock()}-${if (ofDropbox) DROPBOX else DEVICE}.json"
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, name))) throw IOException("The safety copy could not be saved")
        all().filter { it.ofDropbox == ofDropbox }.drop(KEEP).forEach { it.file.delete() }
        _latest.value = all().firstOrNull()
    }

    /** Newest first. */
    fun all(): List<Copy> = dir.listFiles().orEmpty().mapNotNull { f ->
        val m = NAME.matchEntire(f.name) ?: return@mapNotNull null
        Copy(f, m.groupValues[1].toLong(), m.groupValues[2] == DROPBOX)
    }.sortedByDescending { it.savedAt }

    companion object {
        const val KEEP = 5
        private const val DEVICE = "device"
        private const val DROPBOX = "dropbox"
        private val NAME = Regex("(\\d{1,18})-($DEVICE|$DROPBOX)\\.json")
    }
}
