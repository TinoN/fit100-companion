package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.WatchMessage
import app.fit100companion.protocol.link.Fit100Gatt
import app.fit100companion.protocol.link.GattNotification
import app.fit100companion.protocol.link.GattTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * A Fit100 M behind a fake GATT connection: what the phone writes reaches a [ScriptedWatch],
 * and its answers come back as notifications cut into MTU-sized pieces.
 */
class FakeGattWatch(private val scope: CoroutineScope, private val mtu: Int = 185) : GattTransport {
    private val channel = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications: Flow<GattNotification> = channel.receiveAsFlow()
    private val decoder = NotificationDecoder()

    // After a disconnect the watch's answers go nowhere, as over a real radio.
    val watch = ScriptedWatch(
        sendFrame = { frame -> frame.pieces(mtu - 3).forEach { channel.trySend(GattNotification(Fit100Gatt.NOTIFY, it)) } },
        sendPacket = { packet -> channel.trySend(GattNotification(Fit100Gatt.NOTIFY, packet.encode())) },
    )

    /** When true, the watch is out of reach: connecting fails. */
    var unreachable = false

    /**
     * When true, another device holds the watch (it takes one connection at a time), so it does
     * not advertise and the phone's connect waits without any answer until its time limit.
     */
    var heldElsewhere = false

    /** When true, the user declines the system pairing request. */
    var declinePairing = false
    var closeCount = 0
        private set
    val written = mutableListOf<ByteArray>()

    override suspend fun connect() {
        if (unreachable) throw IOException("device not found")
        if (heldElsewhere) kotlinx.coroutines.awaitCancellation()
    }

    override suspend fun discoverCharacteristics(): Set<String> = setOf(Fit100Gatt.WRITE, Fit100Gatt.NOTIFY)

    override suspend fun requestMtu(mtu: Int): Int = minOf(mtu, this.mtu)

    /** The characteristics whose notifications the phone turned on, in order. */
    val notificationsEnabled = mutableListOf<String>()

    override suspend fun enableNotifications(characteristic: String) {
        notificationsEnabled += characteristic
    }

    override suspend fun ensureBonded() {
        if (declinePairing) throw IOException("pairing was declined")
    }

    override suspend fun write(characteristic: String, value: ByteArray) {
        if (closeCount > 0) throw IOException("connection is closed")
        written += value
        decoder.feed(value).forEach { message ->
            when (message) {
                is WatchMessage.Frame -> scope.launch { watch.answer(message.frame) }
                is WatchMessage.Packet -> scope.launch { watch.answer(message.packet) }
                is WatchMessage.Corrupt -> error("the phone wrote a corrupt request: ${message.reason}")
            }
        }
    }

    /** The link drops, as when the watch walks out of range. */
    fun drop() {
        channel.close()
    }

    override fun close() {
        closeCount++
        channel.close()
    }
}
