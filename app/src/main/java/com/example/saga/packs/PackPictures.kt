package com.example.saga.packs

import android.graphics.BitmapFactory

/** The check of a WebP picture's header (1.4), without the platform. */
object PackPictures {
    private const val MAX_SIDE = 2400

    private fun byte(b: ByteArray, at: Int): Int = b[at].toInt() and 0xFF

    private fun le(b: ByteArray, at: Int, count: Int): Long {
        var value = 0L
        for (i in 0 until count) value = value or (byte(b, at + i).toLong() shl (8 * i))
        return value
    }

    private fun tag(b: ByteArray, at: Int): String = String(b, at, 4, Charsets.ISO_8859_1)

    fun headerOk(data: ByteArray): Boolean {
        if (data.size < 20 || tag(data, 0) != "RIFF" || tag(data, 8) != "WEBP") return false
        if (le(data, 4, 4) + 8 != data.size.toLong()) return false
        val first = tag(data, 12)
        if (first != "VP8 " && first != "VP8L" && first != "VP8X") return false
        var pos = 12L
        while (pos + 8 <= data.size) {
            if (tag(data, pos.toInt()) == "ANIM") return false
            val length = le(data, pos.toInt() + 4, 4)
            pos += 8 + length + (length and 1L)
        }
        // The first chunk's content starts at byte 20.
        val width: Long
        val height: Long
        when (first) {
            "VP8X" -> {
                if (data.size < 30 || byte(data, 20) and 2 != 0) return false
                width = 1 + le(data, 24, 3)
                height = 1 + le(data, 27, 3)
            }
            "VP8L" -> {
                if (data.size < 25 || byte(data, 20) != 0x2F) return false
                val bits = le(data, 21, 4)
                width = 1 + (bits and 0x3FFF)
                height = 1 + ((bits shr 14) and 0x3FFF)
            }
            else -> {
                if (data.size < 30 || byte(data, 23) != 0x9D || byte(data, 24) != 0x01 || byte(data, 25) != 0x2A) return false
                width = le(data, 26, 2) and 0x3FFF
                height = le(data, 28, 2) and 0x3FFF
            }
        }
        return width >= 1 && width <= MAX_SIDE && height >= 1 && height <= MAX_SIDE
    }
}

/** Whether Android can decode the picture: bounds first, then a small sampled decode. */
object AndroidPictureDecoder {
    private const val SMALL = 256

    fun decodes(data: ByteArray): Boolean = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        val longest = maxOf(options.outWidth, options.outHeight)
        if (options.outWidth < 1 || options.outHeight < 1) {
            false
        } else {
            var sample = 1
            while (longest / sample > SMALL) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options)
            bitmap?.recycle()
            bitmap != null
        }
    } catch (e: Throwable) {
        false
    }
}
