package app.fit100companion.protocol.frame

/**
 * One short (unframed) IDO packet: a command byte, a key byte and a payload, carried in a
 * single BLE write or notification. The watch answers a short request with a packet that
 * starts with the same command and key.
 */
class ShortPacket(val command: Int, val key: Int, val payload: ByteArray = ByteArray(0)) {
    init {
        require(command in 0..0xFF) { "command out of range: $command" }
        require(key in 0..0xFF) { "key out of range: $key" }
        require(command != V3Frame.COMMAND) { "0x33 is the framed command; use V3Frame" }
    }

    fun encode(): ByteArray = byteArrayOf(command.toByte(), key.toByte()) + payload

    /** True when [other] has the same command and key, i.e. answers this request. */
    fun sameKind(other: ShortPacket): Boolean = command == other.command && key == other.key

    override fun equals(other: Any?): Boolean =
        other is ShortPacket && command == other.command && key == other.key && payload.contentEquals(other.payload)

    override fun hashCode(): Int = (command * 31 + key) * 31 + payload.contentHashCode()

    override fun toString(): String = "ShortPacket(%02x %02x, payload=%s)".format(command, key, payload.toHex())

    companion object {
        fun decode(bytes: ByteArray): ShortPacket {
            if (bytes.size < 2) throw V3FrameException("short packet needs 2 bytes, got ${bytes.size}")
            return ShortPacket(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF, bytes.copyOfRange(2, bytes.size))
        }
    }
}

/** Something the watch sent, as decoded from its notifications. */
sealed interface WatchMessage {
    data class Frame(val frame: V3Frame) : WatchMessage
    data class Packet(val packet: ShortPacket) : WatchMessage
    data class Corrupt(val reason: String) : WatchMessage
}

/**
 * Turns the watch's notifications into V3 frames and short packets.
 *
 * - A notification that starts with 0x33 and the magic opens a frame; its size comes from the
 *   length field.
 * - While a frame is open, a notification that starts with 0x33 but not with the magic
 *   continues it: its first byte is dropped and the rest appended.
 * - Any other notification is one complete short packet, even between two pieces of a frame.
 * - A new frame start while one is still open drops the old one (reported as corrupt).
 */
class NotificationDecoder(private val maxFrameSize: Int = V3Frame.MAX_LENGTH_FIELD + V3Frame.SIZE_MINUS_LENGTH) {
    private var buffer: ByteArray? = null

    /** True while a frame has been opened and not completed. */
    val inFrame: Boolean get() = buffer != null

    fun feed(chunk: ByteArray): List<WatchMessage> {
        if (chunk.isEmpty()) return emptyList()
        val messages = mutableListOf<WatchMessage>()
        val marker = chunk[0].toInt() and 0xFF == V3Frame.COMMAND
        when {
            marker && hasMagic(chunk) -> {
                if (buffer != null) messages += WatchMessage.Corrupt("frame dropped: a new frame started before it was complete")
                buffer = chunk
            }
            marker && buffer != null -> buffer = buffer!! + chunk.copyOfRange(1, chunk.size)
            marker -> return listOf(WatchMessage.Corrupt("frame piece without a frame start"))
            chunk.size < 2 -> return listOf(WatchMessage.Corrupt("notification of ${chunk.size} byte(s)"))
            else -> return listOf(WatchMessage.Packet(ShortPacket.decode(chunk)))
        }
        val bytes = buffer!!
        if (bytes.size < V3Frame.MIN_PIECE_SIZE) return messages
        val size = LeReader(bytes).u16(6) + V3Frame.SIZE_MINUS_LENGTH
        when {
            size < V3Frame.HEADER_SIZE + V3Frame.CRC_SIZE || size > maxFrameSize -> {
                buffer = null
                messages += WatchMessage.Corrupt("implausible frame size $size")
            }
            // A last piece longer than the frame (padding after the CRC) is cut to the length
            // field; the CRC still decides whether the frame is good.
            bytes.size >= size -> {
                buffer = null
                messages += try {
                    WatchMessage.Frame(V3Frame.decode(if (bytes.size == size) bytes else bytes.copyOf(size)))
                } catch (e: V3FrameException) {
                    val extra = if (bytes.size > size) " (pieces carried ${bytes.size} bytes, frame has $size)" else ""
                    WatchMessage.Corrupt((e.message ?: "corrupt frame") + extra)
                }
            }
        }
        return messages
    }

    /** Discards a partly collected frame, e.g. after an aborted exchange. */
    fun reset() {
        buffer = null
    }

    private fun hasMagic(chunk: ByteArray): Boolean {
        if (chunk.size < 1 + V3Frame.MAGIC.size) return false
        for (i in V3Frame.MAGIC.indices) if (chunk[1 + i] != V3Frame.MAGIC[i]) return false
        return true
    }
}
