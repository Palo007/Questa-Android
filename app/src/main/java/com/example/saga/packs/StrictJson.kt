package com.example.saga.packs

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Strict JSON for files from strangers: UTF-8 without BOM, RFC 8259, no key twice, depth up to 32.
 *
 * A whole number (no fraction, no exponent) becomes a number whose content is digits only; beyond
 * the Long range it stops at the end of the range, which keeps every limit check right. Any other
 * number (1.0, 1e0) becomes a Double, so it never counts as whole.
 */
object StrictJson {
    private const val MAX_DEPTH = 32

    /** The tree, or null when the bytes are not strict JSON. */
    fun parse(bytes: ByteArray): JsonElement? {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return null
        val text = utf8(bytes) ?: return null
        return try {
            Scanner(text).document()
        } catch (e: Bad) {
            null
        }
    }

    /** The text of well formed UTF-8, or null. */
    fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }

    private class Bad : Exception()

    /** An object or array that is still open. */
    private class Open(val map: LinkedHashMap<String, JsonElement>?, val list: ArrayList<JsonElement>?) {
        var key = ""
        fun add(value: JsonElement) {
            if (map != null) map[key] = value else list!!.add(value)
        }
        fun done(): JsonElement = if (map != null) JsonObject(map) else JsonArray(list!!)
    }

    /** No recursion: the open containers are kept in a list. */
    private class Scanner(private val s: String) {
        private var at = 0

        fun document(): JsonElement {
            val open = ArrayList<Open>()
            while (true) {
                skipSpace()
                var value: JsonElement
                val c = peek()
                if (c == '{' || c == '[') {
                    at++
                    if (open.size >= MAX_DEPTH) throw Bad()
                    val next = if (c == '{') Open(LinkedHashMap(), null) else Open(null, ArrayList())
                    skipSpace()
                    if (!take(if (c == '{') '}' else ']')) {
                        open.add(next)
                        if (next.map != null) key(next)
                        continue
                    }
                    value = next.done()
                } else {
                    value = scalar()
                }
                // Put the value into its container and close every container that ends here.
                while (true) {
                    if (open.isEmpty()) {
                        skipSpace()
                        if (at != s.length) throw Bad()
                        return value
                    }
                    val top = open[open.size - 1]
                    top.add(value)
                    skipSpace()
                    if (take(',')) {
                        if (top.map != null) {
                            skipSpace()
                            key(top)
                        }
                        break
                    }
                    if (!take(if (top.map != null) '}' else ']')) throw Bad()
                    open.removeAt(open.size - 1)
                    value = top.done()
                }
            }
        }

        private fun key(into: Open) {
            val key = string()
            if (into.map!!.containsKey(key)) throw Bad()
            into.key = key
            skipSpace()
            if (!take(':')) throw Bad()
        }

        private fun peek(): Char = if (at < s.length) s[at] else throw Bad()

        private fun take(c: Char): Boolean {
            if (at >= s.length || s[at] != c) return false
            at++
            return true
        }

        private fun skipSpace() {
            while (at < s.length && (s[at] == ' ' || s[at] == '\t' || s[at] == '\n' || s[at] == '\r')) at++
        }

        private fun scalar(): JsonElement = when (peek()) {
            '"' -> JsonPrimitive(string())
            't' -> word("true", JsonPrimitive(true))
            'f' -> word("false", JsonPrimitive(false))
            'n' -> word("null", JsonNull)
            else -> number()
        }

        private fun word(word: String, value: JsonElement): JsonElement {
            if (!s.startsWith(word, at)) throw Bad()
            at += word.length
            return value
        }

        private fun digits() {
            val from = at
            while (at < s.length && s[at] in '0'..'9') at++
            if (at == from) throw Bad()
        }

        private fun number(): JsonElement {
            val from = at
            take('-')
            if (!take('0')) digits()
            var whole = true
            if (take('.')) {
                whole = false
                digits()
            }
            if (take('e') || take('E')) {
                whole = false
                if (!take('+')) take('-')
                digits()
            }
            val token = s.substring(from, at)
            if (!whole) return JsonPrimitive(token.toDouble())
            // Not BigInteger: its parsing is quadratic in the number of digits.
            val value = token.toLongOrNull() ?: if (token[0] == '-') Long.MIN_VALUE else Long.MAX_VALUE
            return JsonPrimitive(value)
        }

        private fun string(): String {
            if (!take('"')) throw Bad()
            val out = StringBuilder()
            while (true) {
                val c = peek()
                at++
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> throw Bad()
                    c != '\\' -> out.append(c)
                    else -> out.append(escape())
                }
            }
        }

        private fun escape(): Char {
            val c = peek()
            at++
            return when (c) {
                '"', '\\', '/' -> c
                'b' -> '\b'
                'f' -> 12.toChar()
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    var code = 0
                    repeat(4) {
                        val h = peek()
                        at++
                        val digit = when (h) {
                            in '0'..'9' -> h - '0'
                            in 'a'..'f' -> h - 'a' + 10
                            in 'A'..'F' -> h - 'A' + 10
                            else -> throw Bad()
                        }
                        code = code * 16 + digit
                    }
                    code.toChar()
                }
                else -> throw Bad()
            }
        }
    }
}
