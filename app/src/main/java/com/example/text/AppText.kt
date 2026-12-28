package com.example.text

import android.content.res.AssetManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import com.example.saga.Speak
import com.example.saga.packs.PackLang
import com.example.saga.ui.Forms
import com.example.saga.ui.ScreenText
import java.util.Locale

/**
 * The wording of the app outside the story screens. The English sentence in the code is the key of its translation in
 * `assets/app-text/LL.json` (the same file as in the web app); without one the English is shown.
 *
 * It is Compose state: what a composable reads with [tr] is shown anew when the language changes. Text that is kept (in
 * a view model, a table) stays English, or is a [trKey], and goes through [tr] only where it is shown.
 * Anything that is saved, synced, exported, logged or compared stays English: never [tr] there.
 */
object AppText {
    internal class Words(val lang: String, val texts: Map<String, Forms>, val locale: Locale?)

    private val ENGLISH = Words(PackLang.EN, emptyMap(), null)

    internal var now by mutableStateOf(ENGLISH)

    val lang: String get() = now.lang

    /** For dates and numbers: that of the device, unless the user chose another language. */
    val locale: Locale get() = now.locale ?: Locale.getDefault()

    /** For a decimal inside a sentence: "1.5" in an English one, on any device. */
    val decimals: Locale get() = if (lang == PackLang.EN) Locale.US else locale

    fun use(assets: AssetManager, speak: Speak) {
        val lang = speak.of(PackLang.SCREENS)
        // the device's own kind of the chosen language (en-GB) is kept
        val locale = if (speak.choice in PackLang.SCREENS && Locale.getDefault().language != lang) Locale.forLanguageTag(lang) else null
        if (lang == now.lang && locale == now.locale) return
        now = try {
            val texts = if (lang == PackLang.EN) emptyMap() else if (lang == now.lang) now.texts
            else assets.open("app-text/$lang.json").use { ScreenText.read(it.readBytes().decodeToString()) }
            Words(lang, texts, locale)
        } catch (e: Exception) {
            Log.w("AppText", "no texts in $lang", e)
            ENGLISH
        }
    }

    private val PLACE = Regex("\\{([^{}]+)\\}")
    private val CONTEXT = Regex("^[a-z][a-z ]*\\|")

    internal fun build(one: String, other: String, n: Int?, values: Map<String, Any>): AnnotatedString {
        val words = now
        val text = words.texts[other]?.let { ScreenText.inForm(it, n, words.lang) }
            ?: CONTEXT.replace(if (n == 1) one else other, "")
        return buildAnnotatedString {
            var from = 0
            for (place in PLACE.findAll(text)) {
                append(text.substring(from, place.range.first))
                when (val value = values[place.groupValues[1]] ?: place.value) {
                    is AnnotatedString -> append(value)
                    else -> append(value.toString())
                }
                from = place.range.last + 1
            }
            append(text.substring(from))
        }
    }
}

/**
 * [text] in the language of the app, with `{name}` replaced by its value. One English word that needs two translations
 * gets a context: `tr("difficulty|Log")` shows "Log" in English.
 */
fun tr(text: String, vararg values: Pair<String, Any>): String = trStyled(text, *values).text

/** [one] and [other]: the English for 1 and for other numbers; the number is `{n}`, or a value "n" that is given. */
fun trn(one: String, other: String, n: Int, vararg values: Pair<String, Any>): String =
    AppText.build(one, other, n, mapOf<String, Any>("n" to n) + values).text

/** As [tr], but a value that is an [AnnotatedString] keeps its marks. */
fun trStyled(text: String, vararg values: Pair<String, Any>): AnnotatedString =
    AppText.build(text, text, null, values.toMap())

/** Marks an English text in a table that is shown with [tr] elsewhere, so that the tests ask for its translation. */
fun trKey(text: String): String = text
