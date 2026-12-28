package com.example.ui.settings

import androidx.datastore.preferences.core.Preferences
import com.example.data.local.entities.EventLogEntity
import com.example.data.sync.SyncKeys
import com.example.data.sync.merge.ConflictEvent
import com.example.text.tr
import com.example.text.trn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * WP-8.15 (PX-88): Opti's Appearance choices (`openOpt('notes')`, app.js:6874-6894) and the row
 * values of `openCat('appearance')` (app.js:6823-6851). The PWA's Interface width row is not shown
 * on Android (the phone fills the screen); `width_px` is kept only for the backup round trip.
 */
val NOTES_OPTIONS: List<Pair<String, Int>> = listOf("Off" to 0, "1 line" to 1, "2 lines" to 2, "3 lines" to 3, "5 lines" to 5)

object AppearanceTexts {
    val LANTERN_LABEL: String get() = tr("The Lantern Road")
    val LANTERN_DESC: String get() = tr("The story game behind your avatar. Turning it off hides it and keeps your progress.")
    val LANTERN_STRIP_LABEL: String get() = tr("Show the Shade above my tasks")
    val LANTERN_STRIP_DESC: String get() = tr("A slim line with the creature your tasks are wearing down. Tap it to open the game.")
    val LANTERN_TIP: String get() = tr("Finished tasks give sparks, and sparks open new scenes. The game never changes your tasks, gold or HP. A Questa backup contains the game too.")
    // English on purpose: the game screens use it as the key of their own translation.
    const val LANTERN_CREDITS = "Art: the fox, the moth, the other Shades and the small lantern drawn as SVG by Claude; " +
        "the river, the road, the ferrywoman and the large lantern generated with Google Gemini."
    val NOTES_LABEL: String get() = tr("Note lines")
    val NOTES_DESC: String get() = tr("Lines of a task's notes shown in the list preview.")
    val NOTES_TITLE: String get() = tr("Note lines on cards")
    val NOTES_HINT: String get() = tr("How many lines of a task's notes preview on the list (default 3, like Habitica).")
    val THICK_LABEL: String get() = tr("Card thickness")
    val THICK_DESC: String get() = tr("Minimum height of each card.")
    val STREAKS_LABEL: String get() = tr("Streak badges")
    val STREAKS_DESC: String get() = tr("Show the 🔥 streak count on daily cards. Streaks keep counting either way.")
    val HIDE_DIAG_LABEL: String get() = tr("Hide sync & diagnostic events")
    /** Matches [FeedFilters.DIAGNOSTIC_KINDS]; conflict decisions have their own toggle. */
    val HIDE_DIAG_DESC: String get() = tr("Hide diagnostic events (app lifecycle, storage, clock skew and clock resets, quota errors) from the Activity Feed.")
    val HIDE_CONFLICTS_LABEL: String get() = tr("Hide conflict decisions")
    val HIDE_CONFLICTS_DESC: String get() = tr("Hide sync conflict resolution events from the Activity Feed.")
    val PAUSE_LABEL: String get() = tr("Pause tracking")
    val PAUSE_DESC: String get() = tr("Prevent HP loss and streak breaks when away. Dailies still give rewards.")
    val HAPTICS_HINT: String get() = tr("Vibration feedback when you tap buttons, check tasks, and complete dailies. Requires device support.")
    val HAPTICS_DND: String get() = tr("If buzz() returns \"accepted\" but no vibration is felt: Android DND / Silent mode suppresses vibration silently. The API has no way to detect this.")
    val AVATAR_TIP: String get() = tr("Type an emoji, or upload a PNG, JPEG or GIF (max 1 MB) to use as your avatar. An uploaded image takes priority over the emoji.")

    /** Opti `nl === 0 ? 'Off' : nl + ' line' + (nl === 1 ? '' : 's')`. */
    fun notesLabel(n: Int): String = if (n == 0) tr("Off") else trn("{n} line", "{n} lines", n)

    /** Opti `cp === 0 ? 'Default' : '+' + cp + ' px'` (app.js:6842). */
    fun cardThickLabel(px: Int): String = if (px == 0) tr("Default") else "+$px px"

    /** Opti's haptics diagnostics line (app.js:6966). */
    fun hapticsDiagLine(d: HapticsDiag): String =
        tr("API: {type} · Last: {last} · Count: {count}", "type" to d.type, "last" to (d.lastResult?.toString() ?: tr("(none)")), "count" to d.count) +
            // MIUI/HyperOS and OEM skins ship haptic_feedback_enabled=0, which silently zeroes
            // the TOUCH vibration usage (vibrator service log: "ignored_for_settings").
            if (d.systemHapticsOff) " · " + tr("System touch vibration OFF — enable it in Android settings (Sound & vibration)") else ""
}

/**
 * WP-8.15 (PX-89): the Activity Feed filters (Opti `renderEvents` filter, app.js:4728-4736).
 * `conflictResolved` has its own toggle; every other kind in [DIAGNOSTIC_KINDS] is hidden by
 * [hideSyncDiag]. Defaults are Opti `migrate()`'s (hideSyncDiag true, hideConflictDecisions false).
 */
data class FeedFilters(val hideSyncDiag: Boolean = true, val hideConflictDecisions: Boolean = false) {

    fun shows(kind: String): Boolean =
        if (kind == ConflictEvent.CONFLICT_RESOLVED) !hideConflictDecisions
        else !(hideSyncDiag && kind in DIAGNOSTIC_KINDS)

    fun apply(events: List<EventLogEntity>): List<EventLogEntity> = events.filter { shows(it.kind) }

    companion object {
        /** Opti `DIAGNOSTIC_KINDS` (app.js:1114). */
        val DIAGNOSTIC_KINDS: List<String> = com.example.data.sync.EventKinds.DIAGNOSTIC_KINDS

        fun from(p: Preferences): FeedFilters = FeedFilters(
            hideSyncDiag = p[SyncKeys.HIDE_SYNC_DIAG] ?: true,
            hideConflictDecisions = p[SyncKeys.HIDE_CONFLICTS] ?: false,
        )

        fun flow(data: Flow<Preferences>): Flow<FeedFilters> = data.map { from(it) }.distinctUntilChanged()
    }
}

/**
 * WP-8.15 (PX-91): Opti `getBuzzDiag()` (app.js:98): the haptics API, the last result and the
 * number of buzzes. Kotlin's buzz is `View.performHapticFeedback`, which returns whether it ran.
 */
data class HapticsDiag(
    val type: String = "undefined",
    val lastResult: Boolean? = null,
    val count: Int = 0,
    /** The OS "haptic feedback" switch is off: the system silently drops every touch/unknown vibration. */
    val systemHapticsOff: Boolean = false,
)
