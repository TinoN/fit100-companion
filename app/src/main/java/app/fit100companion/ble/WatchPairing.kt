package app.fit100companion.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.link.Fit100Gatt
import java.util.regex.Pattern

/**
 * Bluetooth permissions the app asks for at runtime, by Android version.
 *
 * The watch is found with the system's companion device picker, which needs neither the
 * scan permission nor location access, so the app never asks for the phone's location.
 * Android 12 and newer only need `BLUETOOTH_CONNECT` to talk to the paired watch; older
 * versions grant Bluetooth access at install time.
 */
object BluetoothPermissions {
    val runtime: List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()

    fun granted(context: Context): Boolean =
        runtime.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun bluetoothOn(context: Context): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    fun hasBluetooth(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)
}

/** Finds a Fit100 M with the system's companion device picker. */
class WatchPairing(private val context: Context) {
    private val manager: CompanionDeviceManager? = context.getSystemService(CompanionDeviceManager::class.java)

    /**
     * Asks the system to look for a watch. [onChooser] receives the picker to launch; [onFailure]
     * a short reason when no watch was found or the request could not start.
     */
    fun start(onChooser: (IntentSender) -> Unit, onFailure: (String?) -> Unit) {
        val cdm = manager ?: return onFailure(null)
        val filter = BluetoothLeDeviceFilter.Builder()
            .setNamePattern(Pattern.compile(Pattern.quote(Fit100Gatt.NAME_PREFIX) + ".*"))
            .build()
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(false).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Callbacks arrive on the main thread, where the picker may be launched.
            val executor = ContextCompat.getMainExecutor(context)
            cdm.associate(
                request,
                executor,
                object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) = onChooser(intentSender)

                    override fun onAssociationCreated(associationInfo: AssociationInfo) = Unit

                    override fun onFailure(error: CharSequence?) = onFailure(error?.toString())
                },
            )
        } else {
            @Suppress("DEPRECATION")
            cdm.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    @Deprecated("Replaced by onAssociationPending on Android 13")
                    override fun onDeviceFound(chooserLauncher: IntentSender) = onChooser(chooserLauncher)

                    override fun onFailure(error: CharSequence?) = onFailure(error?.toString())
                },
                null,
            )
        }
    }

    /** The watch the user picked, read from the picker's result. */
    @SuppressLint("MissingPermission")
    fun chosenWatch(result: Intent?): PairedWatch? {
        result ?: return null
        val fromAssociation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            result.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
                ?.associatedDevice?.bleDevice?.device
        } else {
            null
        }
        // Before Android 14 (and as a fallback) the picker reports the device in EXTRA_DEVICE,
        // deprecated since Android 13 but still filled in.
        @Suppress("DEPRECATION")
        val device: BluetoothDevice? = fromAssociation
            ?: when (val extra = result.getParcelableExtra<android.os.Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)) {
                is ScanResult -> extra.device
                is BluetoothDevice -> extra
                else -> null
            }
        device ?: return null
        val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: Fit100Gatt.NAME_PREFIX
        return PairedWatch(address = device.address, name = name)
    }

    /** Ends the system association, e.g. when the user removes the watch from the app. */
    fun forget(address: String) {
        val cdm = manager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.myAssociations.filter { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }
                    .forEach { cdm.disassociate(it.id) }
            } else {
                @Suppress("DEPRECATION")
                cdm.disassociate(address)
            }
        }
    }
}
