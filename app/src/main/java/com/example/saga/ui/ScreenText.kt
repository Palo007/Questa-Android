package com.example.saga.ui

import android.content.res.AssetManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.QuestaApplication
import com.example.saga.SagaPrefs
import com.example.saga.Speak
import com.example.saga.packs.PackLang
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A translated text: "other" always, "one" and "few" where the number changes it. */
internal typealias Forms = Map<String, String>

/**
 * The wording of the story screens. The English sentence in the code is the key of its translation in
 * `assets/lantern-ui/LL.json` (the same file as in the web app); without one the English is shown.
 *
 * `{name}` is a value; `{opponent}`, `{road}` are words of the story: also `{opponents}`, `{Opponent}`,
 * `{an opponent}`. A sentence is looked up with the English words of the story first ("The road goes on"), for only
 * those can be declined. What the player gathers is a spark in every story, for there is one purse; in the code it
 * is still an ember. Anything that is saved stays English: never use this there.
 */
internal class ScreenText(
    val lang: String,
    private val texts: Map<String, Forms>,
    private val words: SagaWords = SagaWords.ROAD,
) {
    /** The same language with the words of another story. */
    fun of(words: SagaWords) = ScreenText(lang, texts, words)

    operator fun invoke(text: String, vararg values: Pair<String, Any>): String = styled(text, *values).text

    /** [one] and [other]: the English for 1 and for other numbers; the number is `{n}`. */
    fun n(one: String, other: String, n: Int, vararg values: Pair<String, Any>): String =
        build(one, other, n, values.toMap() + ("n" to n)).text

    /** As a call, but a value that is an [AnnotatedString] keeps its marks. */
    fun styled(text: String, vararg values: Pair<String, Any>): AnnotatedString = build(text, text, null, values.toMap())

    private fun build(one: String, other: String, n: Int?, values: Map<String, Any>): AnnotatedString {
        val english = PLACE.replace(other) { word(it.groupValues[1], PackLang.EN, null) ?: it.value }
        val entry = texts[english] ?: texts[other]
        val text = entry?.let { inForm(it, n, lang) } ?: if (n == 1) one else other
        return buildAnnotatedString {
            var from = 0
            for (place in PLACE.findAll(text)) {
                append(text.substring(from, place.range.first))
                val name = place.groupValues[1]
                when (val value = values[name] ?: word(name, if (entry != null) lang else PackLang.EN, n) ?: place.value) {
                    is AnnotatedString -> append(value)
                    else -> append(value.toString())
                }
                from = place.range.last + 1
            }
            append(text.substring(from))
        }
    }

    /** Null when [name] is no word of the story. Without a number `{opponents}` is the plural of a list. */
    private fun word(name: String, lang: String, n: Int?): String? {
        val (an, found, s) = STORY_WORD.matchEntire(name)?.destructured ?: return null
        val key = found.lowercase()
        val english = words[key]
        val forms = if (lang == PackLang.EN) null
        else words.forms(key, lang) ?: texts[key].takeIf { words.lantern || english == key }
        val text = when {
            forms != null -> if (s.isEmpty()) forms.getValue("one") else inForm(forms, n ?: 2, lang)
            else -> (if (s.isEmpty() || n == 1) english else "${english}s").let {
                if (an.isNotEmpty() && lang == PackLang.EN) withArticle(it) else it
            }
        }
        return if (name[0].isUpperCase()) capital(text) else text
    }

    companion object {
        private val PLACE = Regex("\\{([^{}]+)\\}")
        private val STORY_WORD = Regex("(an )?(opponent|road)(s?)", RegexOption.IGNORE_CASE)

        val ENGLISH = ScreenText(PackLang.EN, emptyMap())

        internal fun inForm(forms: Forms, n: Int?, lang: String): String {
            val form = when {
                n == 1 -> "one"
                (lang == "sk" || lang == "cs") && n in 2..4 -> "few"
                else -> "other"
            }
            return forms[form] ?: forms.getValue("other")
        }

        @Volatile private var loaded: ScreenText = ENGLISH

        /** In the language the player reads stories in, or the first of the device that is here. */
        fun load(assets: AssetManager, speak: Speak): ScreenText {
            val lang = speak.of(PackLang.SCREENS)
            if (lang == PackLang.EN) return ENGLISH
            loaded.takeIf { it.lang == lang }?.let { return it }
            return try {
                val bytes = assets.open("lantern-ui/$lang.json").use { it.readBytes() }
                ScreenText(lang, read(bytes.decodeToString())).also { loaded = it }
            } catch (e: Exception) {
                Log.w("LanternRoad", "no screen texts in $lang", e)
                ENGLISH
            }
        }

        fun read(json: String): Map<String, Forms> =
            Json.parseToJsonElement(json).jsonObject.getValue("texts").jsonObject.mapValues { (_, value) ->
                when (value) {
                    is JsonPrimitive -> mapOf("other" to value.content)
                    is JsonObject -> value.mapValues { it.value.jsonPrimitive.content }
                    else -> error("neither a text nor its forms")
                }
            }
    }
}

/** Set by tests; the app reads its own choice of language. */
internal val LocalScreenText = staticCompositionLocalOf<ScreenText?> { null }

/** The wording of the screens, with the words of the story that is shown. */
@Composable
internal fun screenText(words: SagaWords = SagaWords.ROAD): ScreenText {
    LocalScreenText.current?.let { set -> return remember(set, words) { set.of(words) } }
    val app = LocalContext.current.applicationContext as? QuestaApplication ?: return ScreenText.ENGLISH.of(words)
    val speak by SagaPrefs.forApp(app).language.collectAsStateWithLifecycle()
    return remember(speak, words) { ScreenText.load(app.assets, speak).of(words) }
}
