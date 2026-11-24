package app.fit100companion.sync

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.fit100companion.Fit100App
import app.fit100companion.R
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** The reminder that no sync worked for a while. */
interface SyncReminder {
    /** Shows the reminder; [lastSyncMillis] is the last sync that worked, null when none ever did. */
    fun show(lastSyncMillis: Long?)

    /** Takes the reminder back: a sync worked again. */
    fun clear()
}

/**
 * The user's daily automatic sync, one run of it: the same sync as "Sync now", started once a
 * day by [DailySyncWorker] while the user has turned it on, so the watch's records reach the
 * phone before the watch's few days of memory let them go. It changes who starts the sync, not
 * what goes over the air: the same connect sequence, round and history phase, and never while a
 * sync runs. Afterwards, when no sync has worked for [REMIND_AFTER], [reminder] says so.
 */
class DailySync(
    private val settings: AppSettings,
    private val watch: WatchController,
    private val clock: Clock,
    private val reminder: SyncReminder,
    /** Whether the app may connect to the watch now (the Bluetooth permission and Bluetooth on). */
    private val canConnect: () -> Boolean,
) {
    enum class Result {
        /** The user has not turned the daily sync on. */
        OFF,

        /** No watch is paired. */
        NO_WATCH,

        /** A sync ran; the reminder follows what it did. */
        SYNCED,

        /** No sync could start now (one is running, or Bluetooth is off or not allowed); the reminder follows the last one. */
        SKIPPED,
    }

    suspend fun run(): Result {
        if (!settings.dailySync.value) return Result.OFF
        if (settings.pairedWatch.value == null) return Result.NO_WATCH
        val result = if (canConnect() && !watch.state.value.phase.busy) {
            watch.syncNow()
            try {
                // The sync ends on its own, within its own limits; this is only how long the run waits for it.
                withTimeoutOrNull(LONGEST_WAIT) { watch.state.first { !it.phase.busy } }
            } catch (e: CancellationException) {
                // The system ends the run: the sync stops as gently as Stop does.
                withContext(NonCancellable) { watch.stop() }
                throw e
            }
            Result.SYNCED
        } else {
            Result.SKIPPED
        }
        val last = settings.lastSyncMillis.value
        if (last == null || clock.millis() - last >= REMIND_AFTER.inWholeMilliseconds) reminder.show(last) else reminder.clear()
        return result
    }

    companion object {
        /** No sync for this long, and the user is reminded. */
        val REMIND_AFTER: Duration = 48.hours

        /** How long a run waits for its sync; inside the system's 10 minutes for background work. */
        val LONGEST_WAIT: Duration = 9.minutes
    }
}

/** Runs [DailySync] once a day, while the user has it turned on. */
class DailySyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as Fit100App
        val container = app.container
        DailySync(
            settings = container.settings,
            watch = container.watch,
            clock = container.clock,
            reminder = SyncReminderNotification(applicationContext),
            canConnect = { BluetoothPermissions.granted(applicationContext) && BluetoothPermissions.bluetoothOn(applicationContext) },
        ).run()
        return Result.success()
    }

    companion object {
        private const val WORK = "daily-sync"

        /**
         * Schedules the daily run while [enabled], and takes it away when not; calling it again
         * with the same choice changes nothing. A failure to reach the scheduler is left for the
         * next start.
         */
        fun apply(context: Context, enabled: Boolean) {
            val work = try {
                WorkManager.getInstance(context)
            } catch (e: IllegalStateException) {
                return
            }
            if (enabled) {
                val request = PeriodicWorkRequestBuilder<DailySyncWorker>(1, TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .build()
                work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
            } else {
                work.cancelUniqueWork(WORK)
            }
        }
    }
}

/** The reminder as a notification: tapping it opens the app, where "Sync now" is. */
class SyncReminderNotification(private val context: Context) : SyncReminder {
    private val manager = NotificationManagerCompat.from(context)

    override fun show(lastSyncMillis: Long?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val res = context.resources
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(res.getString(R.string.reminder_channel_name))
                .setDescription(res.getString(R.string.reminder_channel_description))
                .build(),
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val body = res.getString(R.string.reminder_body)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(res.getString(R.string.reminder_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        try {
            manager.notify(ID, notification)
        } catch (e: SecurityException) {
            // Notifications were turned off just now.
        }
    }

    override fun clear() = manager.cancel(ID)

    private companion object {
        const val CHANNEL = "sync-reminder"
        const val ID = 3
    }
}
