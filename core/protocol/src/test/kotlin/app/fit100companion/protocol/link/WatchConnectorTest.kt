package app.fit100companion.protocol.link

import app.fit100companion.protocol.sync.SyncLedger
import app.fit100companion.protocol.sync.WatchSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchConnectorTest {
    private class FakeTransport(
        var characteristics: Set<String> = setOf(Fit100Gatt.WRITE, Fit100Gatt.NOTIFY, OTHER_NOTIFY),
        var mtu: Int = 185,
    ) : GattTransport {
        val channel = Channel<GattNotification>(Channel.UNLIMITED)
        override val notifications: Flow<GattNotification> = channel.receiveAsFlow()
        val calls = mutableListOf<String>()
        val writes = mutableListOf<Pair<String, ByteArray>>()
        var hangOn: String? = null
        var failOn: String? = null
        var closed = 0

        private suspend fun step(name: String) {
            calls += name
            if (failOn == name) throw IOException("$name failed")
            if (hangOn == name) awaitCancellation()
        }

        override suspend fun connect() = step("connect")
        override suspend fun discoverCharacteristics(): Set<String> = characteristics.also { step("discover") }
        override suspend fun requestMtu(mtu: Int): Int = this.mtu.also { step("mtu $mtu") }
        override suspend fun enableNotifications(characteristic: String) = step("notify ${characteristic.substring(4, 8)}")
        override suspend fun ensureBonded() = step("bond")
        override suspend fun write(characteristic: String, value: ByteArray) {
            writes += characteristic to value
        }

        override fun close() {
            closed++
            channel.close()
        }
    }

    @Test
    fun `a connection pairs first, then agrees on an mtu and turns on notifications`() = runTest {
        val transport = FakeTransport()
        val steps = mutableListOf<ConnectStep>()
        val connection = WatchConnector().open(transport) { steps += it }
        assertEquals(listOf("connect", "discover", "bond", "mtu 247", "notify 0af7"), transport.calls)
        assertEquals(ConnectStep.entries.toList(), steps.toList())
        assertEquals(185, connection.mtu)
        assertEquals(182, connection.link.maxWriteSize)
        connection.close()
        assertEquals(1, transport.closed)
    }

    @Test
    fun `the link writes to the request characteristic and hears only the answer characteristic`() = runTest {
        val transport = FakeTransport()
        val connection = WatchConnector().open(transport)
        val received = mutableListOf<ByteArray>()
        val listener = launch { connection.link.incoming.collect { received += it } }
        runCurrent()
        transport.channel.send(GattNotification(Fit100Gatt.NOTIFY, byteArrayOf(1, 2)))
        transport.channel.send(GattNotification(OTHER_NOTIFY, byteArrayOf(9)))
        transport.channel.send(GattNotification(Fit100Gatt.NOTIFY, byteArrayOf(3)))
        runCurrent()
        connection.link.write(byteArrayOf(0x02, 0x01))
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3)), received.map { it.toList() })
        assertEquals(Fit100Gatt.WRITE, transport.writes.single().first)
        assertContentEquals(byteArrayOf(0x02, 0x01), transport.writes.single().second)
        listener.cancel()
    }

    @Test
    fun `notifications that arrive before anyone reads are kept for the session, in order`() = runTest {
        val transport = FakeTransport()
        val connection = WatchConnector().open(transport)
        // A watch event right after notifications were turned on, before the session listens.
        transport.channel.send(GattNotification(Fit100Gatt.NOTIFY, byteArrayOf(0x07, 0x40, 0x37)))
        transport.channel.send(GattNotification(Fit100Gatt.NOTIFY, byteArrayOf(8)))
        transport.channel.close()
        assertEquals(listOf(listOf<Byte>(0x07, 0x40, 0x37), listOf<Byte>(8)), connection.link.incoming.toList().map { it.toList() })
    }

    @Test
    fun `a dropped connection completes the notification stream`() = runTest {
        val transport = FakeTransport()
        val connection = WatchConnector().open(transport)
        val listener = launch { connection.link.incoming.toList() }
        runCurrent()
        transport.channel.close()
        runCurrent()
        assertTrue(listener.isCompleted)
    }

    @Test
    fun `on the user's phone the link carries 514 bytes per write, and its session still cuts requests at 244`() = runTest {
        val transport = FakeTransport(mtu = 517)
        val connection = WatchConnector().open(transport)
        assertEquals(514, connection.link.maxWriteSize)
        assertEquals(Fit100Gatt.MAX_WRITE_PIECE, WatchSession(connection.link, backgroundScope, SyncLedger()).pieceSize)
    }

    @Test
    fun `a refused mtu request keeps the default link size`() = runTest {
        val transport = FakeTransport().apply { failOn = "mtu 247" }
        val connection = WatchConnector().open(transport)
        assertEquals(Fit100Gatt.DEFAULT_MTU, connection.mtu)
        assertEquals(20, connection.link.maxWriteSize)
    }

    @Test
    fun `a device without the ido characteristics is refused and disconnected`() = runTest {
        val transport = FakeTransport(characteristics = setOf(Fit100Gatt.NOTIFY))
        val error = assertFailsWith<ConnectException> { WatchConnector().open(transport) }
        assertEquals(ConnectStep.DISCOVERING, error.step)
        assertFalse(error.unreachable, "the watch answered the connection")
        assertEquals(1, transport.closed)
    }

    @Test
    fun `declined pairing fails at the pairing step and closes the transport`() = runTest {
        val transport = FakeTransport().apply { failOn = "bond" }
        val error = assertFailsWith<ConnectException> { WatchConnector().open(transport) }
        assertEquals(ConnectStep.PAIRING, error.step)
        assertFalse(error.unreachable, "the watch answered the connection")
        assertEquals(1, transport.closed)
        assertEquals(listOf("connect", "discover", "bond"), transport.calls, "nothing is written to an unpaired watch")
    }

    @Test
    fun `a watch that never connects times out and is released`() = runTest {
        val transport = FakeTransport().apply { hangOn = "connect" }
        val error = assertFailsWith<ConnectException> { WatchConnector(ConnectTimeouts()).open(transport) }
        assertEquals(ConnectStep.CONNECTING, error.step)
        assertTrue(error.unreachable, "out of range, or held by another device")
        assertEquals("CONNECTING: timed out", error.message)
        assertEquals(20_000, testScheduler.currentTime)
        assertEquals(1, transport.closed)
    }

    @Test
    fun `a connection the stack drops before it is up counts as unreachable`() = runTest {
        val transport = FakeTransport().apply { failOn = "connect" }
        val error = assertFailsWith<ConnectException> { WatchConnector().open(transport) }
        assertEquals(ConnectStep.CONNECTING, error.step)
        assertTrue(error.unreachable)
        assertEquals(1, transport.closed)
    }

    private companion object {
        /** Another notify characteristic of the IDO service, which the app never listens to. */
        const val OTHER_NOTIFY = "00000af2-0000-1000-8000-00805f9b34fb"
    }
}
