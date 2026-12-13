package app.fit100companion.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import app.fit100companion.protocol.link.GattNotification
import app.fit100companion.protocol.link.GattTransport
import app.fit100companion.protocol.link.Fit100Gatt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume

/** A GATT operation the stack reported as failed, or a connection that went away. */
class GattException(message: String) : IOException(message)

/**
 * [GattTransport] on Android's `BluetoothGatt`.
 *
 * Android allows one outstanding GATT operation per connection, so every operation holds a
 * mutex and waits for its callback. A dropped connection fails the waiting operation and ends
 * the notification flow, which in turn fails any running exchange at once.
 *
 * Callers must hold `BLUETOOTH_CONNECT` (Android 12+) before using it.
 */
@SuppressLint("MissingPermission")
class AndroidGattTransport(private val context: Context, private val device: BluetoothDevice) : GattTransport {
    private val operation = Mutex()
    private val incoming = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications: Flow<GattNotification> = incoming.receiveAsFlow()

    @Volatile private var gatt: BluetoothGatt? = null

    private val pending = PendingGattOperation()

    @Volatile private var closed = false

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                pending.complete(GattOperation.CONNECT)
            } else {
                dropped("connection ended (status $status)")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return fail(GattOperation.DISCOVER, "service discovery failed (status $status)")
            pending.complete(GattOperation.DISCOVER, g.services.flatMap { s -> s.characteristics.map { it.uuid.toString().lowercase() } }.toSet())
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            // A refused MTU request keeps the link usable at its current MTU.
            pending.complete(GattOperation.MTU, if (status == BluetoothGatt.GATT_SUCCESS) mtu else Fit100Gatt.DEFAULT_MTU)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pending.complete(GattOperation.DESCRIPTOR_WRITE) else fail(GattOperation.DESCRIPTOR_WRITE, "enabling notifications failed (status $status)")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pending.complete(GattOperation.WRITE) else fail(GattOperation.WRITE, "write failed (status $status)")
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(GattNotification(characteristic.uuid.toString().lowercase(), value.copyOf()))
        }

        @Deprecated("Used below Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                incoming.trySend(GattNotification(characteristic.uuid.toString().lowercase(), characteristic.value?.copyOf() ?: ByteArray(0)))
            }
        }
    }

    override suspend fun connect() {
        run(GattOperation.CONNECT) {
            // The newest Android deprecates this overload for one taking connection settings;
            // it remains the only one available down to the app's minimum Android version.
            @Suppress("DEPRECATION")
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw GattException("could not open a GATT connection")
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun discoverCharacteristics(): Set<String> =
        run(GattOperation.DISCOVER) { if (!requireGatt().discoverServices()) throw GattException("service discovery not started") } as Set<String>

    override suspend fun requestMtu(mtu: Int): Int =
        run(GattOperation.MTU) { if (!requireGatt().requestMtu(mtu)) throw GattException("MTU request not started") } as Int

    override suspend fun enableNotifications(characteristic: String) {
        run(GattOperation.DESCRIPTOR_WRITE) {
            val g = requireGatt()
            val ch = characteristic(g, characteristic)
            if (!g.setCharacteristicNotification(ch, true)) throw GattException("notifications not enabled for $characteristic")
            val descriptor = ch.getDescriptor(UUID.fromString(Fit100Gatt.CCCD)) ?: throw GattException("no CCCD on $characteristic")
            // Notifications where the characteristic offers them, indications where it offers only those.
            val indicateOnly = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 &&
                ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
            val value = if (indicateOnly) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
            if (!started) throw GattException("CCCD write not started for $characteristic")
        }
    }

    override suspend fun ensureBonded() {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        operation.withLock {
            suspendCancellableCoroutine { continuation ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        val changed = bondDevice(intent) ?: return
                        if (changed.address != device.address) return
                        when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                            BluetoothDevice.BOND_BONDED -> finish(null)
                            BluetoothDevice.BOND_NONE -> finish(GattException("pairing was declined or failed"))
                        }
                    }

                    fun finish(error: Throwable?) {
                        runCatching { context.unregisterReceiver(this) }
                        if (!continuation.isActive) return
                        if (error == null) continuation.resume(Unit) else continuation.resumeWith(Result.failure(error))
                    }
                }
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                    ContextCompat.RECEIVER_EXPORTED,
                )
                continuation.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
                when {
                    device.bondState == BluetoothDevice.BOND_BONDED -> receiver.finish(null)
                    // Already bonding (started by the system or an earlier attempt): just wait for the outcome.
                    device.bondState == BluetoothDevice.BOND_BONDING -> Unit
                    !device.createBond() -> receiver.finish(GattException("pairing could not be started"))
                }
            }
        }
    }

    override suspend fun write(characteristic: String, value: ByteArray) {
        run(GattOperation.WRITE) {
            val g = requireGatt()
            val ch = characteristic(g, characteristic)
            // Requests go without response, as on every captured sync.
            val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = type
                @Suppress("DEPRECATION")
                ch.value = value
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            if (!started) throw GattException("write not started")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        dropped("closed by the app")
    }

    /** Starts one operation and waits for its callback; only one runs at a time. */
    private suspend fun run(kind: GattOperation, start: () -> Unit): Any? = operation.withLock {
        if (closed) throw GattException("connection is closed")
        pending.await(kind, start)
    }

    private fun fail(kind: GattOperation, reason: String) {
        pending.fail(kind, GattException(reason))
    }

    private fun dropped(reason: String) {
        pending.failAny(GattException(reason))
        incoming.close()
        if (!closed) {
            closed = true
            gatt?.let { runCatching { it.close() } }
            gatt = null
        }
    }

    private fun requireGatt(): BluetoothGatt = gatt ?: throw GattException("not connected")

    private fun characteristic(g: BluetoothGatt, uuid: String): BluetoothGattCharacteristic =
        g.getService(UUID.fromString(Fit100Gatt.SERVICE))?.getCharacteristic(UUID.fromString(uuid))
            ?: throw GattException("characteristic $uuid not found")

    private fun bondDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
}
