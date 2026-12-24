package app.fit100companion.meditation

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.text.format.DateFormat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.fit100companion.R
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.ui.components.uiLocale
import app.fit100companion.ui.watch.SyncNotifications
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What [MeditationService] needs from the app. */
interface MeditationServiceHost {
    /** The app's meditation timer, whose running sit the service keeps going. */
    val meditationSits: MeditationSits
}

/**
 * Keeps a sit going, on time, when the screen goes off or the user leaves the app.
 *
 * The service never runs the timer itself: the sit is the app's one [MeditationSits] sit, which
 * starts this service with every sit. For as long as the sit is [MeditationSits.active], until its
 * last gong has rung out, the service keeps the app in the foreground, so Android does not stop
 * it, and keeps the processor awake, so every wait ends on time and every gong sounds with the
 * screen off. Its quiet notification counts down to the next gong and can end the sit.
 *
 * Its foreground type is media playback, for the gongs it sounds, and connected device as well
 * while the sit records the watch's heart rate over Bluetooth. It is never restarted by the
 * system: a sit only ever starts because the user pressed Start.
 */
class MeditationService : Service() {
    private val scope = MainScope()
    private lateinit var sits: MeditationSits
    private var following: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastStartId = 0
    private var shown: Shown? = null

    /** What the notification shows, so it is posted again only when that changes. */
    private data class Shown(val phase: SitPhase?, val nextGongAt: Long?)

    private val endIntent: PendingIntent by lazy {
        PendingIntent.getService(this, 0, Intent(this, MeditationService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onCreate() {
        super.onCreate()
        sits = (application as MeditationServiceHost).meditationSits
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.meditation_channel_name))
                .setDescription(getString(R.string.meditation_channel_description))
                .setShowBadge(false)
                .build(),
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_END) {
            sits.stop()
            if (following == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val state = sits.state.value
        // Started to run in the foreground, the service always comes to the foreground first,
        // even for a sit that has ended already, as Android requires.
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state), foregroundType(state))
        } catch (e: RuntimeException) {
            // Android refused the foreground; the sit carries on in the app, with its screen on.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!sits.active.value) {
            finish()
            return START_NOT_STICKY
        }
        keepAwake(state)
        if (following == null) {
            following = scope.launch {
                combine(sits.state, sits.active) { s, active -> s to active }.collect { (s, active) -> if (active) update(s) else finish() }
            }
        }
        return START_NOT_STICKY
    }

    private fun update(state: SitState) {
        val next = shownFor(state)
        val previous = shown
        // A tick of the timer moves nothing the notification shows; a phase does, or a clock that jumped.
        if (previous != null && previous.phase == next.phase && Math.abs((previous.nextGongAt ?: 0) - (next.nextGongAt ?: 0)) < 2_000) return
        shown = next
        if (canNotify()) {
            try {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification(state))
            } catch (e: SecurityException) {
                // Notifications were turned off just now; the sit goes on without them.
            }
        }
    }

    private fun finish() {
        following?.cancel()
        following = null
        letSleep()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private fun shownFor(state: SitState): Shown = when (state) {
        is SitState.Running -> Shown(state.position.phase, roundedNextGong(state))
        else -> Shown(null, null)
    }

    /** The next gong's wall-clock time, to the second. */
    private fun roundedNextGong(state: SitState.Running): Long = (System.currentTimeMillis() + state.position.phaseRemainingMillis + 500) / 1_000 * 1_000

    private fun notification(state: SitState): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_meditation)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (state is SitState.Running) {
            val nextGong = roundedNextGong(state)
            val at = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", uiLocale()).format(Date(nextGong))
            val (title, text) = when (state.position.phase) {
                SitPhase.SETTLING -> R.string.meditation_phase_settling to getString(R.string.meditation_notification_settling)
                SitPhase.MAIN -> R.string.meditation_phase_main to getString(
                    if (state.plan.mettaMinutes != null) R.string.meditation_notification_metta_next else R.string.meditation_notification_end_at,
                    at,
                )
                SitPhase.METTA -> R.string.meditation_phase_metta to getString(R.string.meditation_notification_end_at, at)
            }
            builder.setContentTitle(getString(title))
                .setContentText(text)
                .setWhen(nextGong)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .addAction(0, getString(R.string.meditation_end), endIntent)
        } else {
            builder.setContentTitle(getString(R.string.meditation_title))
                .setContentText(getString(R.string.meditation_notification_ended))
                .setShowWhen(false)
        }
        return builder.build()
    }

    private fun foregroundType(state: SitState): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        val recordsHeartRate = (state as? SitState.Running)?.options?.recordHeartRate == true && BluetoothPermissions.granted(this)
        return ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or (if (recordsHeartRate) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
    }

    private fun keepAwake(state: SitState) {
        val plan = (state as? SitState.Running)?.plan
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        // Bounded by the sit itself, so a sit that never ended could not keep the phone awake for good.
        lock.acquire((plan?.totalMillis ?: 0) + LONGEST_RING_OUT_MILLIS + MARGIN_MILLIS)
    }

    private fun letSleep() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun canNotify() = NotificationManagerCompat.from(this).areNotificationsEnabled() && SyncNotifications.notificationsAllowed(this)

    private fun openApp(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onDestroy() {
        scope.cancel()
        letSleep()
        super.onDestroy()
    }

    companion object {
        const val ACTION_FOLLOW = "app.fit100companion.meditation.FOLLOW"
        const val ACTION_END = "app.fit100companion.meditation.END"
        const val CHANNEL = "meditation"
        const val NOTIFICATION_ID = 11
        const val WAKE_LOCK_TAG = "fit100companion:meditation"
        private const val LONGEST_RING_OUT_MILLIS = 30_000L
        private const val MARGIN_MILLIS = 5 * 60_000L

        /** Starts the service to keep the sit that just started going; false when Android does not let it run now. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, MeditationService::class.java).setAction(ACTION_FOLLOW))
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}
