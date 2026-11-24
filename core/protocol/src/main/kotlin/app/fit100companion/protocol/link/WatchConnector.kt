package app.fit100companion.protocol.link

import app.fit100companion.protocol.sync.WatchLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The steps of setting up a connection, in order; shown to the user while connecting. */
enum class ConnectStep { CONNECTING, DISCOVERING, PAIRING, PREPARING }

/** Time limits for each connection step. */
data class ConnectTimeouts(
    val connect: Duration = 20.seconds,
    val discover: Duration = 15.seconds,
    /** Pairing may wait for the user to confirm a system dialog. */
    val pair: Duration = 60.seconds,
    val operation: Duration = 10.seconds,
)

/**
 * Setting up the connection failed at [step]; the connection has been closed. [unreachable] when
 * the watch never answered the connection itself: out of range, or held by another device, since
 * the watch takes one connection at a time.
 */
class ConnectException(val step: ConnectStep, message: String, cause: Throwable? = null, val unreachable: Boolean = false) :
    Exception("$step: $message", cause)

/** An open connection to the watch. Closing it disconnects. */
class WatchConnection(val link: WatchLink, val mtu: Int, private val transport: GattTransport) {
    fun close() = transport.close()
}

/**
 * Opens a connection: connect, find the IDO service, pair, agree on an MTU and turn on
 * notifications. Any failure closes the transport, so a failed attempt never leaves a
 * half-open link behind; the next attempt starts from scratch.
 */
class WatchConnector(private val timeouts: ConnectTimeouts = ConnectTimeouts()) {

    suspend fun open(transport: GattTransport, onStep: (ConnectStep) -> Unit = {}): WatchConnection {
        var step = ConnectStep.CONNECTING
        suspend fun <T> stage(s: ConnectStep, limit: Duration, block: suspend () -> T): T {
            step = s
            onStep(s)
            return withTimeout(limit) { block() }
        }
        try {
            stage(ConnectStep.CONNECTING, timeouts.connect) { transport.connect() }
            val characteristics = stage(ConnectStep.DISCOVERING, timeouts.discover) { transport.discoverCharacteristics() }
            val missing = listOf(Fit100Gatt.WRITE, Fit100Gatt.NOTIFY).filter { it !in characteristics }
            if (missing.isNotEmpty()) throw ConnectException(step, "this is not a supported watch (missing $missing)")
            stage(ConnectStep.PAIRING, timeouts.pair) { transport.ensureBonded() }
            val mtu = stage(ConnectStep.PREPARING, timeouts.operation) {
                runCatching { transport.requestMtu(Fit100Gatt.PREFERRED_MTU) }.getOrDefault(Fit100Gatt.DEFAULT_MTU)
            }
            // Only the answer characteristic, as on the path that synced the real watch. The
            // transport buffers every notification from here on until the session reads it.
            withTimeout(timeouts.operation) { transport.enableNotifications(Fit100Gatt.NOTIFY) }
            return WatchConnection(TransportLink(transport, mtu), mtu, transport)
        } catch (e: CancellationException) {
            transport.close()
            if (e is kotlinx.coroutines.TimeoutCancellationException) throw ConnectException(step, "timed out", e, unreachable = step == ConnectStep.CONNECTING)
            throw e
        } catch (e: ConnectException) {
            transport.close()
            throw e
        } catch (e: Exception) {
            transport.close()
            throw ConnectException(step, e.message ?: e.javaClass.simpleName, e, unreachable = step == ConnectStep.CONNECTING)
        }
    }
}

/**
 * A [WatchLink] over a [GattTransport]: the answer characteristic's notifications, in order, and
 * writes to the request characteristic. The transport buffers notifications from the moment the
 * connection is up, so the session that reads them for the whole connection misses none; the
 * stream completes when the connection is gone.
 */
private class TransportLink(private val transport: GattTransport, mtu: Int) : WatchLink {
    override val maxWriteSize: Int = (mtu - ATT_OVERHEAD).coerceAtLeast(Fit100Gatt.DEFAULT_MTU - ATT_OVERHEAD)

    override val incoming: Flow<ByteArray> = transport.notifications
        .filter { it.characteristic == Fit100Gatt.NOTIFY }
        .map { it.value }

    override suspend fun write(chunk: ByteArray) = transport.write(Fit100Gatt.WRITE, chunk)

    private companion object {
        const val ATT_OVERHEAD = 3
    }
}
