package com.example.saga.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The sample packages that the web app checks too (CONTRACT-PACKAGES.md 6.2). */
class PackSamplesTest {

    private fun resource(name: String): ByteArray =
        javaClass.getResourceAsStream("/lantern/samples/$name")!!.readBytes()

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    // A unit test has no platform decoder; the header has been checked before this is asked.
    private fun check(data: ByteArray, installed: PackInstalled?) =
        PackCheck.check(data, 1, installed) { true }

    private fun installedFrom(p: PackChecked) =
        PackInstalled(p.manifest.id, p.manifest.version, p.manifest.content, p.sha256, p.book)

    private fun outcome(sample: JsonObject): String {
        var installed: PackInstalled? = null
        for (name in sample.getValue("after").jsonArray) {
            installed = installedFrom(check(resource(name.jsonPrimitive.content), installed))
        }
        val file = sample.getValue("file")
        val data = if (file is JsonNull) {
            build(sample.getValue("make").jsonObject)
        } else {
            resource(file.jsonPrimitive.content)
        }
        return try {
            when (check(data, installed).kind) {
                PackKind.NEW -> "installs"
                PackKind.UPDATE -> "update"
                PackKind.REPAIR -> "repair"
            }
        } catch (e: PackError) {
            e.code.name
        }
    }

    @Test
    fun samples() {
        val all = Json.parseToJsonElement(resource("samples.json").toString(Charsets.UTF_8))
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val failed = all.mapNotNull { sample ->
            val got = runCatching { outcome(sample) }.getOrElse { it.toString() }
            if (got == sample.str("expect")) null else "${sample.str("name")}: ${sample.str("expect")} expected, got $got"
        }
        assertEquals("${failed.size} of ${all.size} failed", "", failed.joinToString("\n"))
    }

    @Test
    fun otherLanguages() {
        assertEquals(setOf("sk"), check(resource("good-moss-sk.questapack"), null).langs.keys)
        assertEquals(emptySet<String>(), check(resource("good-en-text.questapack"), null).langs.keys)
        // The message names the language file, also a missing one.
        for (name in listOf("lang-missing-key", "lang-no-file", "lang-not-listed")) {
            val error = runCatching { check(resource("$name.questapack"), null) }.exceptionOrNull() as PackError
            assertEquals(name, PackCode.E_LANG, error.code)
            assertEquals(name, true, PackLang.isFile(error.path))
        }
    }

    // ---------------------------------------------------------------- recipes (README.md of the samples)

    private fun build(make: JsonObject): ByteArray {
        val known = setOf("base", "add", "padWithSpaces", "growWebp")
        assertEquals(emptySet<String>(), make.keys - known)
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(resource(make.str("base")))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes()
            }
        }
        (make["add"] as JsonObject?)?.forEach { (name, text) ->
            files[name] = text.jsonPrimitive.content.toByteArray(Charsets.US_ASCII)
        }
        (make["padWithSpaces"] as JsonObject?)?.forEach { (name, n) ->
            val old = files.getValue(name)
            val padded = old.copyOf(n.jsonPrimitive.int)
            padded.fill(0x20, old.size)
            files[name] = padded
        }
        (make["growWebp"] as JsonObject?)?.forEach { (name, n) ->
            val old = files.getValue(name)
            val size = n.jsonPrimitive.int
            val grown = old.copyOf(size)
            "JUNK".toByteArray(Charsets.US_ASCII).copyInto(grown, old.size)
            putLe(grown, old.size + 4, size - old.size - 8)
            putLe(grown, 4, size - 8)
            files[name] = grown
        }
        val manifest = Json.parseToJsonElement(files.getValue("manifest.json").toString(Charsets.UTF_8)).jsonObject
        val rows = files.filterKeys { it != "manifest.json" }.map { (path, bytes) ->
            JsonObject(
                mapOf(
                    "path" to JsonPrimitive(path),
                    "size" to JsonPrimitive(bytes.size),
                    "sha256" to JsonPrimitive(sha256(bytes)),
                ),
            )
        }
        files["manifest.json"] = JsonObject(manifest + ("files" to JsonArray(rows))).toString().toByteArray(Charsets.UTF_8)
        return stored(files)
    }

    private fun putLe(into: ByteArray, at: Int, value: Int) {
        for (i in 0 until 4) into[at + i] = (value shr (8 * i)).toByte()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun stored(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in files) {
                val entry = ZipEntry(name)
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                entry.compressedSize = bytes.size.toLong()
                entry.crc = CRC32().apply { update(bytes) }.value
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- broken input

    /** A good result or a coded error; anything else thrown fails the test. */
    private fun survives(data: ByteArray) {
        try {
            check(data, null)
        } catch (e: PackError) {
            assertNotNull(e.code)
        } catch (e: Throwable) {
            throw AssertionError("not a package error: $e", e)
        }
    }

    @Test
    fun everyCutIsRefusedCleanly() {
        val good = resource("good-moss.questapack")
        for (length in 0 until good.size) survives(good.copyOf(length))
    }

    @Test
    fun flippedBytesNeverCrash() {
        val good = resource("good-moss.questapack")
        val random = Random(20261226L)
        repeat(2000) {
            val data = good.copyOf()
            val at = random.nextInt(data.size)
            data[at] = (data[at].toInt() xor (1 + random.nextInt(255))).toByte()
            survives(data)
        }
    }

    @Test
    fun strictJson() {
        fun parse(text: String) = StrictJson.parse(text.toByteArray(Charsets.UTF_8))
        assertEquals("[1,-2,1.0,1.0]", parse(" [1,-2,1.0,1e0] ").toString())
        assertNotNull(parse("[".repeat(32) + "]".repeat(32)))
        assertNull(parse("[".repeat(33) + "]".repeat(33)))
        for (bad in listOf("", "{", "{}x", "[1,]", "{\"a\":1,}", "{\"a\":1,\"a\":2}", "01", "1.", "NaN", "\"\t\"", "\uFEFF{}")) {
            assertNull(bad, parse(bad))
        }
        assertNull(StrictJson.parse(byteArrayOf('"'.code.toByte(), 0xC0.toByte(), 0xAF.toByte(), '"'.code.toByte())))
    }

    @Test
    fun tooBigBySizeAlone() {
        PackCheck.checkSize(60L * 1024 * 1024)
        val code = try {
            PackCheck.checkSize(60L * 1024 * 1024 + 1)
            null
        } catch (e: PackError) {
            e.code
        }
        assertEquals(PackCode.E_TOO_BIG, code)
    }
}
