package app.fit100companion.ble

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * Android delivers some callbacks nobody asked for, such as an MTU change another app on the
 * phone negotiated; they must not answer the operation that is waiting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidGattTransportTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val device: BluetoothDevice =
        context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("00:11:22:33:44:55")
    private val transport = AndroidGattTransport(context, device)
    private val characteristic = UUID.fromString("00000af6-0000-1000-8000-00805f9b34fb")

    private val gatt: BluetoothGatt get() = shadowOf(device).bluetoothGatts.single()
    private val callback: BluetoothGattCallback get() = shadowOf(gatt).gattCallback

    private fun unrelatedCallbacks(callback: BluetoothGattCallback) {
        val ch = BluetoothGattCharacteristic(characteristic, 0, 0)
        callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        callback.onCharacteristicWrite(gatt, ch, BluetoothGatt.GATT_SUCCESS)
        callback.onDescriptorWrite(gatt, BluetoothGattDescriptor(characteristic, 0), BluetoothGatt.GATT_FAILURE)
    }

    @Test
    fun `unrelated callbacks do not answer a pending connect`() = runTest {
        val connect = async(start = CoroutineStart.UNDISPATCHED) { transport.connect() }
        unrelatedCallbacks(callback)
        callback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        testScheduler.runCurrent()
        assertFalse(connect.isCompleted)

        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        connect.await()
    }

    @Test
    fun `an unsolicited MTU change during discovery does not break it`() = runTest {
        connect()
        val service = BluetoothGattService(UUID.randomUUID(), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(characteristic, 0, 0))
        shadowOf(gatt).addDiscoverableService(service)
        // The shadow answers discovery at once, so the unrelated callbacks go in just ahead of the answer.
        val real = callback
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                unrelatedCallbacks(real)
                real.onServicesDiscovered(g, status)
            }
        })

        assertEquals(setOf(characteristic.toString()), transport.discoverCharacteristics())
    }

    @Test
    fun `a dropped connection fails the pending operation`() = runTest {
        val connect = async(start = CoroutineStart.UNDISPATCHED) { runCatching { transport.connect() } }
        callback.onConnectionStateChange(gatt, 8, BluetoothProfile.STATE_DISCONNECTED)

        assertFailsWith<GattException> { connect.await().getOrThrow() }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.connect() {
        val connect = async(start = CoroutineStart.UNDISPATCHED) { transport.connect() }
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        connect.await()
    }
}
