package app.fit100companion.ui.watch

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.fit100companion.R
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.ble.WatchPairing
import app.fit100companion.sync.WatchController

/** The user's watch actions, each preceded by the permission and Bluetooth checks it needs. */
@Stable
class WatchActions internal constructor(
    val pair: () -> Unit,
    val sync: () -> Unit,
    private val noticeState: () -> Int?,
    val dismissNotice: () -> Unit,
) {
    /** A short explanation when an action could not start, as a string resource. */
    @get:StringRes
    val notice: Int? get() = noticeState()
}

private enum class Pending { PAIR, SYNC }

/**
 * Pairing: Nearby devices permission (Android 12+), Bluetooth on, then the system's companion
 * device picker filtered to the Fit100 M; the chosen watch is remembered and synced at once.
 * Syncing: the same permission and Bluetooth checks, then [WatchController.syncNow].
 *
 * Before a sync, Android 13 and newer ask once whether the app may show notifications, so the
 * notification of a sync running while the user is away can be seen. The sync starts whatever
 * the answer.
 */
@Composable
fun rememberWatchActions(controller: WatchController): WatchActions {
    val context = LocalContext.current
    val pairing = remember(context) { WatchPairing(context) }
    var pending by remember { mutableStateOf<Pending?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    lateinit var proceed: (Pending) -> Unit
    lateinit var sync: (Pending) -> Unit

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val watch = pairing.chosenWatch(result.data)
        if (watch == null) {
            notice = R.string.watch_notice_not_found
        } else {
            controller.pair(watch)
            sync(Pending.SYNC)
        }
    }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val action = pending
        pending = null
        if (BluetoothPermissions.bluetoothOn(context)) action?.let(proceed) else notice = R.string.watch_notice_bluetooth
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val action = pending
        pending = null
        if (granted.values.all { it }) action?.let(proceed) else notice = R.string.watch_notice_permission
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val action = pending
        pending = null
        if (action != null) controller.syncNow()
    }

    sync = { action ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedForNotifications && !SyncNotifications.notificationsAllowed(context)) {
            askedForNotifications = true
            pending = action
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            controller.syncNow()
        }
    }

    proceed = { action ->
        notice = null
        when {
            !BluetoothPermissions.hasBluetooth(context) -> notice = R.string.watch_notice_unsupported
            !BluetoothPermissions.granted(context) -> {
                pending = action
                permissions.launch(BluetoothPermissions.runtime.toTypedArray())
            }
            !BluetoothPermissions.bluetoothOn(context) -> {
                pending = action
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
            action == Pending.PAIR -> pairing.start(
                onChooser = { chooser.launch(IntentSenderRequest.Builder(it).build()) },
                onFailure = { notice = R.string.watch_notice_not_found },
            )
            else -> sync(action)
        }
    }

    return remember(controller) {
        WatchActions(
            pair = { proceed(Pending.PAIR) },
            sync = { proceed(Pending.SYNC) },
            noticeState = { notice },
            dismissNotice = { notice = null },
        )
    }
}
