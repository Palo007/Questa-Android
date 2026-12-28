package com.example.text

import android.app.Application
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.test.core.app.ApplicationProvider
import com.example.saga.Speak
import com.example.saga.ui.ScreenText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** The wording of the app and `app-text/sk.json`; tests/app-text.test.js in the web app is its twin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppTextTest {
    private val assets = ApplicationProvider.getApplicationContext<Application>().assets
    private val texts = ScreenText.read(File("src/main/assets/app-text/sk.json").readText())

    @After fun english() = AppText.use(assets, Speak("en"))

    private class Call(val file: String, val kind: String, val key: String?, val joined: Boolean)

    private val calls: List<Call> = File("src/main/java").walk().filter { it.extension == "kt" }
        .map { it to it.readText() }.filter { (_, text) -> "import com.example.text." in text }
        .flatMap { (file, text) ->
            CALL.findAll(text).map { m ->
                val (kind, first, second, plus) = m.destructured
                val key = if (kind == "trn") second else first
                Call("${file.name} ${m.value.take(70)}", kind, key.ifEmpty { null }?.let(::value), plus.isNotEmpty())
            }
        }.toList()

    private fun value(literal: String) = Regex("""\\(u([0-9a-fA-F]{4})|.)""").replace(literal.substring(1, literal.length - 1)) {
        when (val c = it.groupValues[1]) {
            "n" -> "\n"
            "t" -> "\t"
            else -> if (c.length == 5) c.drop(1).toInt(16).toChar().toString() else c
        }
    }

    @Test fun `every text is one literal`() {
        assertTrue("the scan found only ${calls.size} texts", calls.size > 700)
        assertEquals(emptyList<String>(), calls.filter { it.key == null || it.joined }.map { it.file })
    }

    @Test fun `every text has its Slovak, with forms where there is a number`() {
        assertEquals(emptyList<String>(), calls.filter { it.key !in texts }.map { it.file })
        val counted = calls.filter { it.kind == "trn" }.mapTo(HashSet()) { it.key }
        assertEquals(emptyList<String>(), calls.filter { (it.key in counted) != ("few" in texts.getValue(it.key!!)) }.map { it.file })
    }

    @Test fun `translations name the same values as their keys and have their forms`() {
        val names = { text: String -> Regex("""\{([^{}]+)\}""").findAll(text).map { it.groupValues[1] }.toSet() }
        // "o jeden deň" may leave out the number, nothing else
        assertEquals(emptySet<String>(), texts.filter { (key, forms) -> forms.values.any { names(it) + "n" != names(key) + "n" } }.keys)
        assertEquals(emptySet<String>(), texts.filter { (_, f) -> f.keys != setOf("other") && f.keys != setOf("one", "few", "other") }.keys)
    }

    @Test fun `English is the key without its context`() {
        AppText.use(assets, Speak("en"))
        assertEquals("Log", tr("difficulty|Log"))
        assertEquals("Nobody|has this", tr("Nobody|has this"))
        assertEquals("1 and {a}, {c}", tr("{a} and {b}, {c}", "a" to 1, "b" to "{a}"))
        assertEquals(listOf("1 day", "0 days"), listOf(1, 0).map { trn("{n} day", "{n} days", it) })
    }

    @Test fun `the language follows the choice, then the device`() {
        AppText.use(assets, Speak("", listOf("sk", "en")))
        assertEquals("sk" to "Zrušiť", AppText.lang to tr("Cancel"))
        assertEquals("dates as the device", Locale.getDefault(), AppText.locale)
        assertEquals("Not there 2", tr("x|Not there {n}", "n" to 2))
        AppText.use(assets, Speak("en", listOf("sk")))
        assertEquals("Cancel", tr("Cancel"))
        assertEquals("en", AppText.locale.language)
        AppText.use(assets, Speak("sk", listOf("en")))
        assertEquals("Zrušiť", tr("Cancel"))
        assertEquals("sk", AppText.locale.language)
        AppText.use(assets, Speak("cs", listOf("en")))
        assertEquals("a language only a story has", "Cancel", tr("Cancel"))
    }

    @Test fun `the English of the device stays when English is chosen`() {
        val device = Locale.getDefault()
        try {
            Locale.setDefault(Locale.UK)
            AppText.use(assets, Speak("en", listOf("en")))
            assertEquals(Locale.UK, AppText.locale)
            Locale.setDefault(Locale.GERMANY)
            AppText.use(assets, Speak("", listOf("de")))
            assertEquals("a decimal in an English sentence", Locale.GERMANY to Locale.US, AppText.locale to AppText.decimals)
        } finally {
            Locale.setDefault(device)
        }
    }

    @Test fun `one, a few and many`() {
        AppText.use(assets, Speak("sk"))
        val (key, forms) = texts.entries.first { (_, f) -> f.values.toSet().size == 3 && f.values.all { "{n}" in it } }
        val want = mapOf(0 to "other", 1 to "one", 2 to "few", 4 to "few", 5 to "other", 22 to "other")
        assertEquals(want.map { (n, form) -> forms.getValue(form).replace("{n}", "$n") }, want.keys.map { trn(key, key, it) })
    }

    @Test fun `a marked value keeps its marks`() {
        AppText.use(assets, Speak("en"))
        val bold = buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Ann") } }
        val said = trStyled("Hello {who}!", "who" to bold)
        assertEquals("Hello Ann!", said.text)
        assertEquals(listOf(6 to 9), said.spanStyles.map { it.start to it.end })
    }

    private companion object {
        const val LIT = """"(?:[^"\\\n]|\\.)*""""
        /** tr(variable) is left out: its table has trKey(). */
        val CALL = Regex("""(?<![\w.$])(tr|trn|trKey|trStyled)\(\s*(?=")($LIT)(?:\s*,\s*($LIT))?(\s*\+)?""")
    }
}
