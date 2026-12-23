package com.example.saga

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    companion object {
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
