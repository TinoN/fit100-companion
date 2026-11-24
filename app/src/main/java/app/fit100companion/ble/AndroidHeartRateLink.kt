package app.fit100companion.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import app.fit100companion.heartrate.HeartRateGatt
import app.fit100companion.heartrate.HeartRateLink
import app.fit100companion.heartrate.HeartRateLinkEvent
import app.fit100companion.heartrate.HeartRateLinkException
import app.fit100companion.heartrate.HeartRateProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * [HeartRateLink] on Android's `BluetoothGatt`: a GATT connection of its own to the paired
 * watch's standard Heart Rate Service, apart from the sync's connection and its code.
 *
 * It only ever switches the Heart Rate Measurement's notifications on and, before
 * disconnecting, off again, so a bonded watch does not keep sending them on a later
 * connection. It writes nothing else to the watch.
 */
class AndroidHeartRateLink(
    private val context: Context,
    /** The paired watch's Bluetooth address, read anew for every connection; null when none is paired. */
    private val watchAddress: () -> String?,
) : HeartRateLink {
    override fun open(): Flow<HeartRateLinkEvent> = flow {
        val address = watchAddress() ?: throw HeartRateLinkException(HeartRateProblem.NO_WATCH)
        if (!BluetoothPermissions.granted(context)) throw HeartRateLinkException(HeartRateProblem.NO_PERMISSION)
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "this phone has no Bluetooth")
        if (!adapter.isEnabled) throw HeartRateLinkException(HeartRateProblem.BLUETOOTH_OFF)
        val connection = HeartRateConnection(context, adapter.getRemoteDevice(address))
        try {
            try {
                connection.open()
            } catch (e: SecurityException) {
                // The user took the permission back while the screen was open.
                throw HeartRateLinkException(HeartRateProblem.NO_PERMISSION, e.message)
            }
            emit(HeartRateLinkEvent.Subscribed)
            emitAll(connection.measurements)
        } finally {
            withContext(NonCancellable) { connection.close() }
        }
    }
}

/** One GATT connection to the watch's Heart Rate Service. Callers must hold `BLUETOOTH_CONNECT` (Android 12+). */
@SuppressLint("MissingPermission")
private class HeartRateConnection(private val context: Context, private val device: BluetoothDevice) {
    /** Measurements as they arrive; ends with [HeartRateProblem.LOST] when the link breaks off. */
    private val incoming = Channel<ByteArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val measurements: Flow<HeartRateLinkEvent> = incoming.receiveAsFlow().map { HeartRateLinkEvent.Measurement(it) }

    @Volatile private var gatt: BluetoothGatt? = null

    @Volatile private var measurement: BluetoothGattCharacteristic? = null

    /** The GATT step being waited for; Android runs one at a time per connection. */
    @Volatile private var step: CompletableDeferred<Unit>? = null

    @Volatile private var connected = false

    @Volatile private var subscribed = false

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                step?.complete(Unit)
            } else {
                connected = false
                step?.completeExceptionally(HeartRateLinkException(HeartRateProblem.NOT_REACHED, "connection ended (status $status)"))
                incoming.close(HeartRateLinkException(HeartRateProblem.LOST, "connection ended (status $status)"))
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                step?.complete(Unit)
            } else {
                step?.completeExceptionally(HeartRateLinkException(HeartRateProblem.NOT_REACHED, "service discovery failed (status $status)"))
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                step?.complete(Unit)
            } else {
                step?.completeExceptionally(HeartRateLinkException(HeartRateProblem.NO_HEART_RATE, "notifications refused (status $status)"))
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == MEASUREMENT) incoming.trySend(value.copyOf())
        }

        @Deprecated("Used below Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == MEASUREMENT) {
                @Suppress("DEPRECATION")
                incoming.trySend(characteristic.value?.copyOf() ?: return)
            }
        }
    }

    /** Connects, finds the Heart Rate Measurement and switches its notifications on. */
    suspend fun open() {
        await {
            // The newest Android deprecates this overload for one taking connection settings;
            // it remains the only one available down to the app's minimum Android version.
            @Suppress("DEPRECATION")
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "could not open a GATT connection")
        }
        val g = requireConnected()
        await { if (!g.discoverServices()) throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "service discovery not started") }
        val characteristic = requireConnected().getService(SERVICE)?.getCharacteristic(MEASUREMENT)
            ?: throw HeartRateLinkException(HeartRateProblem.NO_HEART_RATE, "no heart rate service")
        if (!g.setCharacteristicNotification(characteristic, true)) {
            throw HeartRateLinkException(HeartRateProblem.NO_HEART_RATE, "notifications not enabled")
        }
        measurement = characteristic
        await { writeClientConfig(g, characteristic, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
        subscribed = true
    }

    /** Switches the notifications off again if the link still stands, then disconnects. */
    suspend fun close() {
        val g = gatt ?: return
        val characteristic = measurement
        if (subscribed && connected && characteristic != null) {
            runCatching {
                withTimeoutOrNull(UNSUBSCRIBE_TIMEOUT) {
                    await { writeClientConfig(g, characteristic, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) }
                }
            }
            runCatching { g.setCharacteristicNotification(characteristic, false) }
        }
        gatt = null
        runCatching { g.disconnect() }
        runCatching { g.close() }
        incoming.close()
    }

    private fun writeClientConfig(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        val descriptor = characteristic.getDescriptor(CLIENT_CONFIG)
            ?: throw HeartRateLinkException(HeartRateProblem.NO_HEART_RATE, "no client configuration on the measurement")
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
        if (!started) throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "client configuration write not started")
    }

    /** Starts one GATT step and waits for its callback. */
    private suspend fun await(start: () -> Unit) {
        val deferred = CompletableDeferred<Unit>()
        step = deferred
        try {
            start()
            deferred.await()
        } finally {
            step = null
        }
    }

    private fun requireConnected(): BluetoothGatt {
        val g = gatt
        if (g == null || !connected) throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "not connected")
        return g
    }

    private companion object {
        val SERVICE: UUID = UUID.fromString(HeartRateGatt.SERVICE)
        val MEASUREMENT: UUID = UUID.fromString(HeartRateGatt.MEASUREMENT)
        val CLIENT_CONFIG: UUID = UUID.fromString(HeartRateGatt.CLIENT_CONFIG)
        val UNSUBSCRIBE_TIMEOUT = 1.seconds
    }
}
