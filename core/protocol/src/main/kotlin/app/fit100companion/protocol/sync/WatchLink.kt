package app.fit100companion.protocol.sync

import kotlinx.coroutines.flow.Flow

/**
 * The raw BLE connection to the watch. Keeping it this small lets the whole protocol layer be
 * tested without a device.
 *
 * It has one reader: the [WatchSession] of the connection, which listens to [incoming] from the
 * moment it is created until the connection is gone, so no notification is ever lost between two
 * exchanges.
 */
interface WatchLink {
    /** Notification chunks from the watch's answer characteristic, in order. Completes when the connection is gone. */
    val incoming: Flow<ByteArray>

    /** Largest chunk the link could carry in one write (negotiated ATT MTU minus 3); requests are cut smaller still. */
    val maxWriteSize: Int

    /** Writes one chunk and suspends until the BLE stack has accepted it. */
    suspend fun write(chunk: ByteArray)
}
