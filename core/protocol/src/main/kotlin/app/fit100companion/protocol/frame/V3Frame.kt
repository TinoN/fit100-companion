package app.fit100companion.protocol.frame

/**
 * One V3 frame of the watch's IDO protocol.
 *
 * Layout (from our protocol spec, multi-byte values little-endian):
 * ```
 * 0      0x33           frame marker
 * 1..4   DA AD DA AD    magic
 * 5      0x01           frame version
 * 6..7   length L       11 + payload size: magic through sequence, plus payload (frame size is L + 3)
 * 8..9   frame id       0x0004 = health / sport / GPS sync
 * 10..11 sequence       sender's running frame counter
 * 12..   payload
 * last 2 CRC-16 over bytes 1 up to the CRC
 * ```
 * The phone sends CRC-16/CCITT-FALSE, the variant every phone and watch frame of the real
 * captures carries; the official app's description calls it "Genibus" (the same CRC with a final
 * XOR), which the watch never sent, so [decode] accepts either and reports which one matched.
 */
class V3Frame(
    val frameId: Int,
    val sequence: Int,
    val payload: ByteArray,
) {
    init {
        require(frameId in 0..0xFFFF) { "frame id out of range: $frameId" }
        require(sequence in 0..0xFFFF) { "sequence out of range: $sequence" }
        require(payload.size <= MAX_LENGTH_FIELD - LENGTH_BASE) { "payload too large: ${payload.size}" }
    }

    /** The value of the length field. */
    val lengthField: Int get() = LENGTH_BASE + payload.size

    /** Size of the whole frame in bytes. */
    val size: Int get() = HEADER_SIZE + payload.size + CRC_SIZE

    fun encode(): ByteArray {
        val out = ArrayList<Byte>(size)
        out.add(COMMAND.toByte())
        MAGIC.forEach { out.add(it) }
        out.add(VERSION.toByte())
        out.addLe(lengthField.toLong(), 2)
        out.addLe(frameId.toLong(), 2)
        out.addLe(sequence.toLong(), 2)
        payload.forEach { out.add(it) }
        val bytes = out.toByteArray()
        val crc = Crc16.ccittFalse(bytes, 1, bytes.size)
        return bytes + byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte())
    }

    /**
     * The frame cut into BLE writes (or notifications) of at most [maxSize] bytes: the first
     * piece is the start of the frame, every later piece is 0x33 followed by the next
     * `maxSize - 1` bytes.
     */
    fun pieces(maxSize: Int): List<ByteArray> {
        require(maxSize >= MIN_PIECE_SIZE) { "pieces need at least $MIN_PIECE_SIZE bytes, got $maxSize" }
        val bytes = encode()
        if (bytes.size <= maxSize) return listOf(bytes)
        val pieces = mutableListOf(bytes.copyOfRange(0, maxSize))
        var at = maxSize
        while (at < bytes.size) {
            val end = minOf(bytes.size, at + maxSize - 1)
            pieces += byteArrayOf(COMMAND.toByte()) + bytes.copyOfRange(at, end)
            at = end
        }
        return pieces
    }

    /**
     * The frame without its leading marker and trailing CRC: the coordinate system our
     * record layouts use (magic at offset 0, frame id at 7, payload from 11).
     */
    fun recordView(): ByteArray = encode().let { it.copyOfRange(1, it.size - CRC_SIZE) }

    override fun equals(other: Any?): Boolean =
        other is V3Frame && frameId == other.frameId && sequence == other.sequence && payload.contentEquals(other.payload)

    override fun hashCode(): Int = (frameId * 31 + sequence) * 31 + payload.contentHashCode()

    override fun toString(): String = "V3Frame(id=0x%04x, seq=%d, payload=%d bytes)".format(frameId, sequence, payload.size)

    /** Which CRC variant a received frame carried. */
    enum class CrcVariant { CCITT_FALSE, GENIBUS }

    companion object {
        const val COMMAND = 0x33
        val MAGIC = byteArrayOf(0xDA.toByte(), 0xAD.toByte(), 0xDA.toByte(), 0xAD.toByte())
        const val VERSION = 0x01
        const val HEADER_SIZE = 12
        const val CRC_SIZE = 2

        /** Length field minus payload size: magic, version, length, id and sequence. */
        const val LENGTH_BASE = 11

        /** Frame size minus length field: marker and CRC. */
        const val SIZE_MINUS_LENGTH = 3
        const val MAX_LENGTH_FIELD = 0xFFFF

        /** Smallest piece that still carries the marker and the length field. */
        const val MIN_PIECE_SIZE = 8

        /** Frame id of the health, sport and GPS sync family. */
        const val FRAME_ID_SYNC = 0x0004

        /** Frame id that announces which data types a sync round asks for. */
        const val FRAME_ID_SYNC_TYPES = 0x0005

        /** Decodes one complete frame, verifying marker, magic, version, length and CRC. */
        fun decode(bytes: ByteArray): V3Frame = decodeWithCrc(bytes).first

        /** Like [decode], also telling which CRC variant matched. */
        fun decodeWithCrc(bytes: ByteArray): Pair<V3Frame, CrcVariant> {
            if (bytes.size < HEADER_SIZE + CRC_SIZE) throw V3FrameException("frame too short: ${bytes.size} bytes")
            if (bytes[0].toInt() and 0xFF != COMMAND) throw V3FrameException("not a V3 frame: first byte ${bytes[0]}")
            for (i in MAGIC.indices) {
                if (bytes[1 + i] != MAGIC[i]) throw V3FrameException("bad magic at byte ${1 + i}")
            }
            val reader = LeReader(bytes)
            if (reader.u8(5) != VERSION) throw V3FrameException("unsupported frame version ${reader.u8(5)}")
            val length = reader.u16(6)
            if (length + SIZE_MINUS_LENGTH != bytes.size) {
                throw V3FrameException("length field says ${length + SIZE_MINUS_LENGTH} bytes, frame has ${bytes.size}")
            }
            val actual = reader.u16(bytes.size - CRC_SIZE)
            val ccitt = Crc16.ccittFalse(bytes, 1, bytes.size - CRC_SIZE)
            val variant = when (actual) {
                ccitt -> CrcVariant.CCITT_FALSE
                ccitt xor 0xFFFF -> CrcVariant.GENIBUS
                else -> throw V3FrameException("CRC mismatch: computed %04x, frame has %04x".format(ccitt, actual))
            }
            return V3Frame(reader.u16(8), reader.u16(10), bytes.copyOfRange(HEADER_SIZE, bytes.size - CRC_SIZE)) to variant
        }
    }
}

/** Thrown for bytes that are not a valid V3 frame. */
class V3FrameException(message: String) : IllegalArgumentException(message)
