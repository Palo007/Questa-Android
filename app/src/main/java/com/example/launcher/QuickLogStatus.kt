package com.example.launcher

import android.icu.text.RelativeDateTimeFormatter
import com.example.text.AppText
import com.example.text.trKey
import com.example.text.tr
import android.text.format.DateUtils
import com.example.data.sync.auth.AuthState

/**
 * WP-8.22-B: the Bubblewrap quick-log status rows (Questa-Bubblewrap
 * `quicklog/SettingsActivity.kt:115-121, :145-146`, `ago` :169-171) that review 34 item 3 found
 * missing. Same texts and formats; Settings shows them in the Sync block and the Notifications
 * option. Read-only: no row shows a token or starts anything.
 */
object QuickLogStatus {
    val DROPBOX_NOT_CONNECTED = trKey("Dropbox: not connected")
    val DROPBOX_LOGIN_EXPIRED = trKey("Dropbox: login expired. Connect again.")
    val DROPBOX_CONNECTED = trKey("Dropbox: connected")

    /**
     * Bubblewrap `!connected` / `broken` / else. Review 44 item 1: expired first (invalid_grant
     * clears DROPBOX_ENABLED together with RECONNECT_REQUIRED), then [connected], the same flag
     * as the Connect / Disconnect button, so a pre-8.1 install (enabled, no AUTH_STATE key, read
     * as NOT_LINKED) shows "connected".
     */
    fun dropbox(connected: Boolean, auth: AuthState): String = when {
        auth == AuthState.RECONNECT_REQUIRED -> tr(DROPBOX_LOGIN_EXPIRED)
        !connected -> tr(DROPBOX_NOT_CONNECTED)
        else -> tr(DROPBOX_CONNECTED)
    }

    fun waitingToUpload(n: Int): String = tr("Waiting to upload: {n}", "n" to n)

    fun reminders(n: Int): String = tr("Reminders: {n} scheduled", "n" to n)

    fun lastChecked(ms: Long, nowMs: Long): String = tr("Last checked: {when}", "when" to ago(ms, nowMs))

    /** Bubblewrap `ago`: "never" at <= 0, else Android's minute-resolution relative time. */
    fun ago(ms: Long, nowMs: Long): String =
        if (ms <= 0) tr("never")
        else if (AppText.lang == "en") DateUtils.getRelativeTimeSpanString(ms, nowMs, DateUtils.MINUTE_IN_MILLIS).toString()
        else agoInLanguage(maxOf(0L, nowMs - ms) / DateUtils.MINUTE_IN_MILLIS)

    // DateUtils words it in the language of the device, not in the one chosen in the app.
    private fun agoInLanguage(minutes: Long): String {
        val (n, unit) = when {
            minutes < 60 -> minutes to RelativeDateTimeFormatter.RelativeUnit.MINUTES
            minutes < 24 * 60 -> minutes / 60 to RelativeDateTimeFormatter.RelativeUnit.HOURS
            else -> minutes / (24 * 60) to RelativeDateTimeFormatter.RelativeUnit.DAYS
        }
        return RelativeDateTimeFormatter.getInstance(AppText.locale)
            .format(n.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
    }

    /**
     * "Waiting to upload: N". Bubblewrap counts tap files not yet in Dropbox. Here a tap is an
     * event at once, so N = this device's events the next push would send
     * ([uploadableEvents] = `EventLogDao.countUploadableSince`, the push's own
     * [com.example.data.sync.events.EvtUploadPolicy.uploadable] rule past the event watermark)
     * + taps still in `PENDING_TAPS` (gated or failed, so not an event yet). Review 34 item 3:
     * not `LocalTapQueue.pending().size` alone.
     */
    fun uploadBacklog(uploadableEvents: Int, pendingTaps: Int): Int = uploadableEvents + pendingTaps
}
