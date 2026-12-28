package com.example.reminders

import com.example.text.tr
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.data.sync.SyncKeys
import com.example.data.sync.syncDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * WP-8.11 (PX-75): the reminder channel, as in Bubblewrap `ReminderReceiver.ensureChannel`:
 * id "reminders", name "Reminders", IMPORTANCE_DEFAULT; [ensure] renews the name in the app's language.
 */
object NotificationChannels {
    const val REMINDERS = "reminders"

    fun ensure(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Also for an existing channel, for its name in the app's language; the user's importance stays.
        val importance = nm.getNotificationChannel(REMINDERS)?.importance ?: NotificationManager.IMPORTANCE_DEFAULT
        nm.createNotificationChannel(NotificationChannel(REMINDERS, tr("Reminders"), importance))
    }
}

/** Posts one reminder notification. The single notification path (no dedupe layer, E5). */
fun interface ReminderNotifier {
    fun post(payload: ReminderPayload)
}

/**
 * Opti's gate in `checkReminders` (app.js:2166-2167): nothing fires and nothing is marked when
 * notifications cannot be shown.
 */
fun interface NotificationGate {
    suspend fun canNotify(): Boolean
}

/**
 * WP-8.14: Opti's full gate `if (!S.prefs || !S.prefs.notificationsEnabled) return;` (app.js:2166)
 * then the permission (app.js:2167). [enabled] is the Settings pref (default false); a read error
 * counts as off.
 */
class PrefNotificationGate(
    private val enabled: suspend () -> Boolean,
    private val os: NotificationGate,
) : NotificationGate {
    override suspend fun canNotify(): Boolean {
        val on = try { enabled() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        return on && os.canNotify()
    }

    companion object {
        /** The app's pref from the DataStore, and the "Reminders" channel not switched off in Android. */
        fun forApp(ctx: Context): PrefNotificationGate {
            val app = ctx.applicationContext
            return PrefNotificationGate(
                enabled = { app.syncDataStore.data.first()[SyncKeys.NOTIFICATIONS_ENABLED] ?: false },
                os = AndroidNotificationGate(app, NotificationChannels.REMINDERS),
            )
        }
    }
}

/** The permission, notifications of the app, and with [channel] that channel are all on. */
class AndroidNotificationGate(private val ctx: Context, private val channel: String? = null) : NotificationGate {
    override suspend fun canNotify(): Boolean = allowed()

    fun allowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return false
        return channel == null || nm.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }
}

/**
 * Builds the notification like Bubblewrap (content intent = launch activity, FLAG_IMMUTABLE,
 * auto-cancel, PRIORITY_DEFAULT) and posts it under the payload's tag: the same tag replaces the older
 * one, as a web Notification with the same tag does.
 */
class AndroidReminderNotifier(private val ctx: Context) : ReminderNotifier {
    override fun post(payload: ReminderPayload) {
        NotificationChannels.ensure(ctx)
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val contentPi = launch?.let {
            PendingIntent.getActivity(
                ctx, payload.tag.hashCode(), it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val n = NotificationCompat.Builder(ctx, NotificationChannels.REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(payload.title)
            .setContentText(payload.body.ifEmpty { null })
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(payload.tag, NOTIFICATION_ID, n)
        } catch (e: SecurityException) {
            // Permission revoked between the gate and here: skip, as Bubblewrap does.
        }
    }

    /**
     * Removes reminder notifications of tasks that are not in [liveTaskIds] (deleted, a done to-do, no
     * reminder any more). Tags: `questa-<taskId>-<HHMM>`, from older versions `questa-<taskId>`.
     */
    fun cancelStale(liveTaskIds: Set<String>) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        for (n in nm.activeNotifications) {
            val tag = n.tag ?: continue
            if (n.notification.channelId != NotificationChannels.REMINDERS || !tag.startsWith(TAG_PREFIX) || tag == TEST_TAG) continue
            val id = tag.removePrefix(TAG_PREFIX)
            if (id !in liveTaskIds && id.substringBeforeLast('-') !in liveTaskIds) nm.cancel(tag, n.id)
        }
    }

    companion object {
        private const val TAG_PREFIX = "questa-"
        /** The test notification of the Settings screen. */
        private const val TEST_TAG = "questa-test"
        const val NOTIFICATION_ID = 0
    }
}
