package com.example.ui.gestures

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * Opti `buzz(ms)` (app.js:2991): `navigator.vibrate(ms)` unless `S.prefs.haptics === false`.
 * Only the call sites Opti has buzz; see [GestureSpec] for the durations.
 */
fun interface Buzz {
    fun buzz(ms: Long)
}

val LocalBuzz = staticCompositionLocalOf { Buzz { } }

/** The device buzz: a one-shot vibration of exactly [ms], as `navigator.vibrate(ms)`. */
class DeviceBuzz(
    private val context: Context,
    private val enabled: () -> Boolean,
) : Buzz {
    override fun buzz(ms: Long) {
        if (!enabled()) return
        try {
            val vib: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (e: Exception) {
            android.util.Log.w("OptiBuzz", "buzz($ms) failed", e)
        }
    }
}

/**
 * The OS "haptic feedback" switch (`Settings.System.HAPTIC_FEEDBACK_ENABLED`). When it is off —
 * the factory default on MIUI/HyperOS and some OEM skins — the framework silently scales the
 * TOUCH/UNKNOWN vibration usages to zero, so every buzz is accepted but never played (the
 * vibrator service logs it as `ignored_for_settings`). Apps cannot override this; they can only
 * detect it and point the user at the system setting.
 */
@Suppress("DEPRECATION") // the replacement API (VibratorManager introspection) cannot read this switch
fun systemHapticFeedbackEnabled(context: Context): Boolean =
    try {
        android.provider.Settings.System.getInt(
            context.contentResolver, android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
        ) != 0
    } catch (e: Exception) {
        android.util.Log.w("OptiBuzz", "HAPTIC_FEEDBACK_ENABLED unreadable", e)
        true
    }

@Composable
fun rememberDeviceBuzz(hapticsEnabled: Boolean): Buzz {
    val context = LocalContext.current
    val on by rememberUpdatedState(hapticsEnabled)
    return remember(context) { DeviceBuzz(context) { on } }
}
