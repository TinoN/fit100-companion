package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * A scripted stand-in for the watch: records every write and lets a test answer each complete
 * request (framed or short) with chunks, on virtual time. Every chunk in either direction is kept
 * in [transcript], with its time, for [WireCheck].
 */
class FakeWatchLink(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    override val maxWriteSize: Int = 20,
) : WatchLink {
    private val flow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 4096)
    override val incoming: Flow<ByteArray> = flow.takeWhile { it !== DROPPED }

    val chunks = mutableListOf<ByteArray>()
    val requests = mutableListOf<V3Frame>()
    val shortRequests = mutableListOf<ShortPacket>()
    val requestTimes = mutableListOf<Long>()

    /** Every chunk the phone wrote and the watch notified, in order, with its time. */
    val transcript = mutableListOf<WireChunk>()
    var responder: suspend FakeWatchLink.(V3Frame) -> Unit = {}
    var shortResponder: suspend FakeWatchLink.(ShortPacket) -> Unit = {}

    /** When set, every write fails with this exception (a link the BLE stack reports as gone). */
    var writeFailure: Exception? = null

    /** When true, writes never complete (a BLE stack that stopped answering). */
    var writesHang = false
    private val decoder = NotificationDecoder()

    override suspend fun write(chunk: ByteArray) {
        writeFailure?.let { throw it }
        if (writesHang) awaitCancellation()
        chunks += chunk
        transcript += WireChunk(now(), fromPhone = true, chunk.copyOf())
        decoder.feed(chunk).forEach { message ->
            when (message) {
                is WatchMessage.Frame -> {
                    requests += message.frame
                    requestTimes += now()
                    scope.launch { responder(message.frame) }
                }
                is WatchMessage.Packet -> {
                    shortRequests += message.packet
                    requestTimes += now()
                    scope.launch { shortResponder(message.packet) }
                }
                is WatchMessage.Corrupt -> error("test wrote a corrupt request: ${message.reason}")
            }
        }
    }

    /** Sends [frame] to the client, split into notification pieces of at most [chunkSize] bytes. */
    suspend fun send(frame: V3Frame, chunkSize: Int = 20) = sendBytes(frame.encode(), chunkSize)

    /** Sends one short packet as a single notification. */
    suspend fun send(packet: ShortPacket) = notify(packet.encode())

    /** Sends frame bytes (possibly corrupt) cut the way the watch cuts frames: 0x33 opens every later piece. */
    suspend fun sendBytes(bytes: ByteArray, chunkSize: Int = 20) {
        notify(bytes.copyOfRange(0, minOf(chunkSize, bytes.size)))
        var at = chunkSize
        while (at < bytes.size) {
            val end = minOf(bytes.size, at + chunkSize - 1)
            notify(byteArrayOf(V3Frame.COMMAND.toByte()) + bytes.copyOfRange(at, end))
            at = end
        }
    }

    /** Ends the notification stream, as a dropped BLE connection does. */
    suspend fun drop() = flow.emit(DROPPED)

    private suspend fun notify(chunk: ByteArray) {
        transcript += WireChunk(now(), fromPhone = false, chunk.copyOf())
        flow.emit(chunk)
    }

    private companion object {
        val DROPPED = ByteArray(0)
    }
}
