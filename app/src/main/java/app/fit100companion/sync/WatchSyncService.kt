package app.fit100companion.sync

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.ui.watch.SyncNotifications
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/** What [WatchSyncService] needs from the app. */
interface SyncServiceHost {
    /** The app's watch controller, whose running sync the service follows. */
    val syncController: WatchController

    /** True while one of the app's screens is visible, where the watch card shows how a sync ended. */
    val inForeground: Boolean
}

/**
 * Keeps a running watch sync going when the user leaves the app.
 *
 * The service never talks to the watch. The sync is the app's one [WatchController] sync, run
 * exactly as it runs in the app: the same requests, one at a time, with the same pauses and
 * timeouts. [ForegroundSyncController] starts this service with every sync; for as long as the
 * sync runs, the service keeps the app in the foreground, so Android does not stop it, keeps the
 * processor awake, so the sync's pauses and timeouts keep their length with the screen off, and
 * shows the sync's step in a notification with a Stop action. Stop is the app's own Stop: at
 * most one closing request for the type being fetched, then the connection closes.
 *
 * As soon as the sync has ended, however it ended, the service takes its notification away,
 * says how the sync went if the user was not in the app, and ends itself. It is never restarted
 * by the system: a sync only ever starts because the user asked for one.
 */
class WatchSyncService : Service() {
    private val scope = MainScope()
    private lateinit var host: SyncServiceHost
    private lateinit var notifications: SyncNotifications
    private var following: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastStartId = 0

    private val stopIntent: PendingIntent by lazy {
        PendingIntent.getService(this, 0, Intent(this, WatchSyncService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onCreate() {
        super.onCreate()
        host = application as SyncServiceHost
        notifications = SyncNotifications(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            host.syncController.stop()
            // A Stop that arrives when no sync is followed has nothing left to end.
            if (following == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val controller = host.syncController
        notifications.clearResult()
        try {
            ServiceCompat.startForeground(this, SyncNotifications.RUNNING_ID, notifications.running(controller.state.value, stopIntent), FOREGROUND_TYPE)
        } catch (e: RuntimeException) {
            // Android refused the foreground. [start] checks for this first, so it should not
            // happen; if it does, the service leaves the sync alone rather than fail with it.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        keepAwake()
        if (following == null) following = scope.launch { controller.state.collect(::follow) }
        return START_NOT_STICKY
    }

    private fun follow(state: WatchUiState) {
        if (state.phase.busy) notifications.update(state, stopIntent) else finish(state)
    }

    /** The sync has ended: no notification left running, the result if the user was away, and no service. */
    private fun finish(state: WatchUiState) {
        following?.cancel()
        following = null
        letSleep()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (!host.inForeground) state.lastOutcome?.let(notifications::showResult)
        stopSelf(lastStartId)
    }

    private fun keepAwake() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        // Bounded, so a sync that never ends could not keep the phone awake for good.
        lock.acquire(LONGEST_SYNC.inWholeMilliseconds)
    }

    private fun letSleep() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        scope.cancel()
        letSleep()
        super.onDestroy()
    }

    companion object {
        const val ACTION_FOLLOW = "app.fit100companion.sync.FOLLOW"
        const val ACTION_STOP = "app.fit100companion.sync.STOP"
        const val WAKE_LOCK_TAG = "fit100companion:watch-sync"

        /**
         * Far longer than any sync can take: every fetch is bounded to 60 s, and a sync has a
         * handful of types, one more attempt for each that stalled and at most three reconnects.
         */
        val LONGEST_SYNC = 30.minutes

        private val FOREGROUND_TYPE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

        /**
         * Starts the service to follow the sync that just started. Returns false when Android
         * does not let it run in the foreground now; the sync then runs in the app as before.
         */
        fun start(context: Context): Boolean {
            if (!canRunInForeground(context)) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, WatchSyncService::class.java).setAction(ACTION_FOLLOW))
                true
            } catch (e: IllegalStateException) {
                false
            } catch (e: SecurityException) {
                false
            }
        }

        /**
         * Android 14 and newer let a connected-device service run in the foreground only with
         * the Bluetooth permission granted. Checked before starting, because a service started
         * to run in the foreground that cannot is ended by Android together with the app.
         */
        fun canRunInForeground(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || BluetoothPermissions.granted(context)
    }
}
