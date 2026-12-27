package com.example.saga.packs

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.CRC32

/** Why a package is refused (CONTRACT-PACKAGES.md 1.5). */
enum class PackCode {
    E_TOO_BIG, E_ZIP, E_ZIP_PACKED, E_PATH, E_DUPLICATE, E_LIMIT, E_NO_MANIFEST, E_JSON, E_NEWER, E_ID,
    E_MANIFEST, E_FILES, E_HASH, E_SHAPE, E_REF, E_PLAY, E_LANG, E_HERO, E_PICTURE, E_OLDER, E_SAME, E_REMOVED,

    /** Not enough space or writing failed: thrown by the installer, not by the check. */
    E_SPACE,
}

/** [path] is a file of the package or "". The words for the player come from elsewhere. */
class PackError(val code: PackCode, val path: String = "") : Exception("$code $path")

/** A path from a stranger, made safe to show. */
internal fun shownPath(path: String): String =
    buildString { for (c in path.take(100)) append(if (c in ' '..'~') c else '?') }

/**
 * Writes the zip of a package (1.1). Nothing in it depends on the clock or the device, so phone and web make the same
 * bytes from the same files. [out] stays open.
 */
internal class PackZipWriter(private val out: OutputStream) {
    private val directory = ByteArrayOutputStream()
    private var count = 0
    private var at = 0

    private fun OutputStream.u16(vararg values: Int) = values.forEach { write(it); write(it shr 8) }

    private fun OutputStream.u32(vararg values: Int) = values.forEach { u16(it, it ushr 16) }

    fun add(path: String, bytes: ByteArray) {
        val name = path.toByteArray()
        val crc = CRC32().apply { update(bytes) }.value.toInt()
        val head = ByteArrayOutputStream()
        // Version 2.0, no flags, stored, 2026-01-01 00:00; then the lengths of the name and of no extra field.
        head.u16(20, 0, 0, 0, 0x5C21)
        head.u32(crc, bytes.size, bytes.size)
        head.u16(name.size, 0)

        directory.u32(0x02014B50)
        directory.u16(20)
        head.writeTo(directory)
        directory.u16(0, 0, 0) // comment, disk, kind
        directory.u32(0, at)
        directory.write(name)

        head.write(name)
        out.u32(0x04034B50)
        head.writeTo(out)
        out.write(bytes)
        at += 4 + head.size() + bytes.size
        count++
    }

    fun finish() {
        directory.writeTo(out)
        out.u32(0x06054B50)
        out.u16(0, 0, count, count)
        out.u32(directory.size(), at)
        out.u16(0)
    }
}

/**
 * Own reader for the stored-only zip of a package (1.1). Every offset and size is read as unsigned
 * (into a Long) and checked before the bytes are touched.
 */
internal object PackZip {
    const val MAX_BYTES = 60L * 1024 * 1024
    private const val MAX_ENTRIES = 2001

    private val PATH = Regex(
        "manifest\\.json|hero\\.json|CREDITS\\.md|en/[a-z0-9][a-z0-9_-]{0,63}\\.json|[a-z]{2}/text\\.json|art/[a-z0-9][a-z0-9_]{0,63}\\.webp",
    )

    private class Entry(
        val nameAt: Int,
        val nameLength: Int,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val packed: Long,
        val size: Long,
        val offset: Long,
    ) {
        var dataAt = 0
    }

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

    private fun need(ok: Boolean, code: PackCode = PackCode.E_ZIP) {
        if (!ok) throw PackError(code)
    }

    /** Path to bytes, in path order. With [only] just that file, for a package may be big. */
    fun read(data: ByteArray, only: String? = null): Map<String, ByteArray> {
        need(data.size <= MAX_BYTES, PackCode.E_TOO_BIG)
        need(data.size >= 22)
        val end = data.size - 22
        need(u32(data, end) == 0x06054B50L && u16(data, end + 20) == 0)
        val total = u16(data, end + 10)
        need(u16(data, end + 4) == 0 && u16(data, end + 6) == 0 && u16(data, end + 8) == total)
        need(total in 1..MAX_ENTRIES)
        val dirSize = u32(data, end + 12)
        val dirAt = u32(data, end + 16)
        need(dirSize != 0xFFFFFFFFL && dirAt != 0xFFFFFFFFL)
        need(dirAt + dirSize == end.toLong())

        // The directory. From here dirAt is within 0..end.
        val dir = dirAt.toInt()
        val entries = ArrayList<Entry>(total)
        var pos = dir
        repeat(total) {
            need(pos <= end - 46)
            need(u32(data, pos) == 0x02014B50L)
            val nameLength = u16(data, pos + 28)
            val length = 46 + nameLength + u16(data, pos + 30) + u16(data, pos + 32)
            need(length <= end - pos)
            val entry = Entry(
                nameAt = pos + 46,
                nameLength = nameLength,
                flags = u16(data, pos + 8),
                method = u16(data, pos + 10),
                crc = u32(data, pos + 16),
                packed = u32(data, pos + 20),
                size = u32(data, pos + 24),
                offset = u32(data, pos + 42),
            )
            need(entry.packed != 0xFFFFFFFFL && entry.size != 0xFFFFFFFFL && entry.offset != 0xFFFFFFFFL)
            entries.add(entry)
            pos += length
        }
        need(pos == end)
        need(entries.all { it.method == 0 }, PackCode.E_ZIP_PACKED)

        // The local entries fill the file up to the directory, without gap or overlap.
        var at = 0L
        for (e in entries.sortedBy { it.offset }) {
            need((e.flags == 0 || e.flags == 0x0800) && e.packed == e.size)
            need(e.offset == at && at + 30 <= dir)
            val o = at.toInt()
            need(u32(data, o) == 0x04034B50L)
            need(u16(data, o + 6) == e.flags && u16(data, o + 8) == e.method)
            need(u32(data, o + 14) == e.crc && u32(data, o + 18) == e.packed && u32(data, o + 22) == e.size)
            val nameLength = u16(data, o + 26)
            val start = at + 30 + nameLength + u16(data, o + 28)
            need(nameLength == e.nameLength && start + e.size <= dir)
            for (i in 0 until nameLength) need(data[o + 30 + i] == data[e.nameAt + i])
            e.dataAt = start.toInt()
            at = start + e.size
        }
        need(at == dir.toLong())

        // ISO-8859-1 keeps one char per byte; allowed paths are plain ASCII, so nothing else matches.
        val named = entries
            .map { String(data, it.nameAt, it.nameLength, Charsets.ISO_8859_1) to it }
            .sortedBy { it.first }
        for ((path, _) in named) {
            if (!PATH.matches(path)) throw PackError(PackCode.E_PATH, shownPath(path))
        }
        val files = LinkedHashMap<String, ByteArray>()
        for ((path, e) in named) {
            if (path in files) throw PackError(PackCode.E_DUPLICATE, path)
            if (only != null && path != only) continue
            files[path] = data.copyOfRange(e.dataAt, e.dataAt + e.size.toInt())
        }
        return files
    }
}
