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

    private val _kept = MutableStateFlow(all())
    /** Every copy that can be imported, newest first. */
    val kept: StateFlow<List<Copy>> = _kept.asStateFlow()

    private val _damaged = MutableStateFlow(allDamaged().firstOrNull())
    /** The newest damaged Dropbox file. It is no backup, so it is never in [kept]. */
    val damaged: StateFlow<Copy?> = _damaged.asStateFlow()

    /** Throws when the copy cannot be written: the caller must then replace nothing. */
    @Synchronized
    fun save(ofDropbox: Boolean, text: String) {
        fun same() = all().filter { it.ofDropbox == ofDropbox }
        val newest = same().firstOrNull()
        write("${stampAfter(newest)}-${if (ofDropbox) DROPBOX else DEVICE}.json", text, newest)
        same().drop(KEEP).forEach { it.file.delete() }
        _kept.value = all()
        _latest.value = _kept.value.firstOrNull()
    }

    /**
     * The raw text of a damaged Dropbox file, before it is overwritten. It is not a backup: its name
     * keeps it out of [all], so it is never offered for import. The newest [KEEP] stay. Throws like [save].
     */
    @Synchronized
    fun saveDamaged(text: String) {
        val newest = allDamaged().firstOrNull()
        write("${stampAfter(newest)}-$DAMAGED.txt", text, newest)
        allDamaged().drop(KEEP).forEach { it.file.delete() }
        _damaged.value = allDamaged().firstOrNull()
    }

    /** Always the newest, also when an older copy is from the future: the oldest ones are deleted. */
    private fun stampAfter(newest: Copy?): Long = maxOf(clock(), (newest?.savedAt ?: 0L) + 1)

    private fun write(name: String, text: String, newest: Copy?) {
        dir.mkdirs()
        dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }.forEach { it.delete() } // left when the app was stopped
        // The same again (a push that failed and is repeated) would only push out the older copies.
        if (newest != null && runCatching { newest.file.readText() }.getOrNull() == text) return
        val tmp = File(dir, "$name.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(File(dir, name))) throw IOException("The safety copy could not be saved")
        } finally {
            tmp.delete() // a part of a file would keep a full storage full; after the rename there is none
        }
    }

    /** For the reset: every copy, the damaged files and the game's own (a folder in this one) are deleted. False: some are left. */
    @Synchronized
    fun clear(): Boolean {
        val gone = dir.deleteRecursively()
        _kept.value = all()
        _latest.value = _kept.value.firstOrNull()
        _damaged.value = allDamaged().firstOrNull()
        return gone
    }

    /** Newest first. */
    fun all(): List<Copy> = files(NAME)

    private fun allDamaged(): List<Copy> = files(DAMAGED_NAME)

    private fun files(name: Regex): List<Copy> = dir.listFiles().orEmpty().filter { it.isFile }.mapNotNull { f ->
        val m = name.matchEntire(f.name) ?: return@mapNotNull null
        Copy(f, m.groupValues[1].toLong(), m.groupValues[2] != DEVICE)
    }.sortedByDescending { it.savedAt }

    companion object {
        const val KEEP = 5
        private const val DEVICE = "device"
        private const val DROPBOX = "dropbox"
        private const val DAMAGED = "damaged"
        private val NAME = Regex("(\\d{1,18})-($DEVICE|$DROPBOX)\\.json")
        private val DAMAGED_NAME = Regex("(\\d{1,18})-($DAMAGED)\\.txt")
    }
}
