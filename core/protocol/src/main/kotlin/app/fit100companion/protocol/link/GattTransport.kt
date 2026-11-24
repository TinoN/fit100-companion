package app.fit100companion.protocol.link

import kotlinx.coroutines.flow.Flow

/** A notification from one GATT characteristic. */
class GattNotification(val characteristic: String, val value: ByteArray)

/**
 * The few GATT operations the watch needs, one at a time. The Android implementation wraps
 * `BluetoothGatt`; tests use a scripted fake. Characteristics are named by their full
 * lower-case 128-bit UUID string.
 *
 * Every suspending call completes when the BLE stack reports the operation done, or throws
 * when it reports a failure or the connection drops. The caller bounds each call with a timeout.
 */
interface GattTransport {
    /**
     * Notifications in order, buffered from the moment the connection is up until they are read,
     * so none is lost before the connection's session starts listening. It has one collector.
     * Completes when the connection is gone.
     */
    val notifications: Flow<GattNotification>

    suspend fun connect()

    /** Discovers services and returns the UUIDs of every characteristic found. */
    suspend fun discoverCharacteristics(): Set<String>

    /** Asks for an ATT MTU and returns the one the stack agreed on. */
    suspend fun requestMtu(mtu: Int): Int

    /** Writes the client configuration descriptor that turns notifications (or, for an indicate-only characteristic, indications) on. */
    suspend fun enableNotifications(characteristic: String)

    /** Makes sure the phone and the watch are bonded (paired), starting pairing if needed. */
    suspend fun ensureBonded()

    suspend fun write(characteristic: String, value: ByteArray)

    /** Disconnects and releases the connection. Safe to call more than once. */
    fun close()
}
