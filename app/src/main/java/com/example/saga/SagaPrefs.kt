package com.example.saga

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.example.saga.packs.PackLang
import com.example.text.AppText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What [PackLang.pick] needs: the player's choice ("" = as this device) and the device's languages. */
data class Speak(val choice: String = "", val device: List<String> = emptyList()) {
    fun of(has: Collection<String>): String = PackLang.pick(choice, device, has)
}

/** The "The Lantern Road" switch in Settings: on by default, off hides everything of the game. */
class SagaPrefs private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("lantern_road", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
    }

    private val _strip = MutableStateFlow(prefs.getBoolean(KEY_STRIP, true))
    val strip: StateFlow<Boolean> = _strip.asStateFlow()

    fun setStrip(on: Boolean) {
        prefs.edit().putBoolean(KEY_STRIP, on).apply()
        _strip.value = on
    }

    /** Its own file, which no backup or phone transfer takes: another phone has its own language. */
    private val languagePrefs = context.getSharedPreferences("lantern_language", Context.MODE_PRIVATE)

    private val assets = context.assets

    /** The language of the whole app and the stories, a code; "" = as this device. Kept here only, never in the game. */
    private val _storyLanguage = MutableStateFlow(languagePrefs.getString(KEY_LANGUAGE, "").orEmpty())
    val storyLanguage: StateFlow<String> = _storyLanguage.asStateFlow()

    /** The languages of this device, best first. A test sets its own and calls [deviceChanged]. */
    internal var readDevice: () -> List<String> = {
        // Not those of the resources: there the languages the app itself has come first.
        val locales = LocaleList.getDefault()
        List(locales.size()) { locales[it].toLanguageTag() }
    }

    private val _language = MutableStateFlow(Speak(_storyLanguage.value, readDevice()))

    /** The choice with the device's languages: what decides the language a story is shown in. */
    val language: StateFlow<Speak> = _language.asStateFlow()

    fun setStoryLanguage(code: String) {
        languagePrefs.edit().putString(KEY_LANGUAGE, code).apply()
        _storyLanguage.value = code
        val speak = _language.value.copy(choice = code)
        AppText.use(assets, speak)
        _language.value = speak
    }

    /** The language to show a story in that has [has]. */
    fun shownLanguage(has: Collection<String>): String = language.value.of(has)

    fun deviceChanged() {
        val speak = _language.value.copy(device = readDevice())
        AppText.use(assets, speak)
        _language.value = speak
    }

    init {
        AppText.use(assets, _language.value)
        // The phone's language can change while the app lives.
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = deviceChanged()

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
    }

    companion object {
        private const val KEY_LANGUAGE = "language"
        private const val KEY_STRIP = "strip"
        private const val KEY_ENABLED = "enabled"
        @Volatile private var instance: SagaPrefs? = null
        @Volatile private var owner: Context? = null

        /** One per application object (tests make a new application each). */
        fun forApp(context: Context): SagaPrefs {
            val app = context.applicationContext
            return synchronized(this) {
                instance?.takeIf { owner === app } ?: SagaPrefs(app).also { instance = it; owner = app }
            }
        }
    }
}
