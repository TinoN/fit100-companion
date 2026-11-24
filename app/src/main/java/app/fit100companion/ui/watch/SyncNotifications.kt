package app.fit100companion.ui.watch

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.fit100companion.R
import app.fit100companion.sync.SyncOutcome
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState

/**
 * The notifications of a watch sync: the ongoing one while it runs, with its step and a Stop
 * action, and the one that says how it ended when the user was not in the app. Both are quiet:
 * no sound, no vibration, nothing popping up over what the user is doing.
 */
class SyncNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val res = context.resources

    init {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(res.getString(R.string.sync_channel_name))
                .setDescription(res.getString(R.string.sync_channel_description))
                .setShowBadge(false)
                .build(),
        )
    }

    /** The ongoing notification of the sync in [state]; [stop] is the Stop action's intent. */
    fun running(state: WatchUiState, stop: PendingIntent): Notification {
        val phase = state.phase
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(res.getString(R.string.sync_notification_title))
            .setContentText(SyncWording.step(res, phase))
            .setContentIntent(openApp())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (phase is WatchPhase.Syncing) setProgress(phase.total, phase.index, false) else setProgress(0, 0, true)
                // Once stopping, the sync is already closing as gently as it can; a second Stop would add nothing.
                if (phase != WatchPhase.Stopping) addAction(0, res.getString(R.string.watch_stop), stop)
            }
            .build()
    }

    /** Shows [running] in place of the ongoing notification, when notifications are allowed. */
    fun update(state: WatchUiState, stop: PendingIntent) {
        post(RUNNING_ID, running(state, stop))
    }

    /** Says how the sync ended; tapping it opens the app, where the watch card has the details. */
    fun showResult(outcome: SyncOutcome) {
        if (!canNotify()) return
        val text = SyncWording.outcome(res, outcome)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(res.getString(R.string.sync_notification_result_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        post(RESULT_ID, notification)
    }

    /** Takes back the result of an earlier sync, once a new one starts. */
    fun clearResult() = manager.cancel(RESULT_ID)

    private fun canNotify(): Boolean = manager.areNotificationsEnabled() && notificationsAllowed(context)

    private fun post(id: Int, notification: Notification) {
        if (!canNotify()) return
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // The user turned notifications off just now; the sync goes on without them.
        }
    }

    private fun openApp(): PendingIntent? = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL = "watch-sync"
        const val RUNNING_ID = 1
        const val RESULT_ID = 2

        /** Android 13 and newer show the app's notifications only once the user allowed them. */
        fun notificationsAllowed(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}
