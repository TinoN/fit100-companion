package app.fit100companion.protocol.assist

import app.fit100companion.protocol.frame.ShortPacket

/**
 * The watch's file transfer, used for the GPS assist file (`docs/fit100-protocol.md`,
 * section 3.5, from Decathlon Hub's own implementation for this watch family and IDO's SDK). Every
 * request goes to `0x0AF6`, every answer comes as a short packet on `0x0AF7`; integers are
 * little-endian.
 *
 * ```
 * 03 35 <mode>, 9 zero bytes                                         connection mode, check (0) then fast (1): answer 03 35 ...
 * D1 01 <type> <size u32> <compression> <name, 12 bytes zero-padded>   start      answer D1 01 <err>
 * D1 05 <prn>                                                         PRN        answer D1 05 <err> <prn>
 * D1 02 00 <bytes>                                                    one piece  the watch's notice after every
 *                                                                                <prn>-th piece: D1 02 <err> <check 4 B> <offset 4 B>
 * D1 03 <sum u32>                                                     end        answer D1 03 <err>
 * ```
 *
 * The sum of the end is the unsigned sum of every byte of the file. The pieces go out as the
 * official app sends them for this watch: in batches of PRN pieces, written without response, with
 * one notice awaited after each full batch; after a final partial batch the watch sends none, and
 * the end follows at once.
 */
object AssistTransfer {
    const val COMMAND = 0xD1
    const val KEY_START = 0x01
    const val KEY_PIECE = 0x02
    const val KEY_END = 0x03
    const val KEY_PRN = 0x05

    /** Hub's transfer type for a named file (`lfl.OTHER`); the watch recognises `EPO.DAT` by its name. */
    const val TYPE_NAMED_FILE = 0xFF

    /** Hub sends the assist file uncompressed (`oa4.NOT_COMPRESS`). */
    const val NOT_COMPRESSED = 0

    /** The name's slot in the start request (bytes 8..19); IDO's native code zero-pads it (`strncpy`, 12). */
    const val NAME_SLOT = 12

    /** The bytes in front of each piece: `D1 02 00`. */
    const val PIECE_HEADER = 3

    /** The PRN this app asks for, the official app's: an acknowledgement after every tenth piece. */
    const val PREFERRED_PRN = 10

    /** The PRNs the app can follow; a watch that grants another gets no piece. */
    val ACCEPTED_PRN = 1..PREFERRED_PRN

    /** `03 35`: the connection mode, written before a transfer. */
    const val CONNECTION_COMMAND = 0x03
    const val CONNECTION_KEY = 0x35
    const val CHECK_MODE = 0
    const val FAST_MODE = 1

    fun connectionMode(mode: Int): ShortPacket =
        ShortPacket(CONNECTION_COMMAND, CONNECTION_KEY, ByteArray(10).also { it[0] = mode.toByte() })

    /** IDO's read-only GPS status query (`02 A5`): answer `02 A5 <gps state> <AGPS valid u16>`. */
    val GPS_STATUS: ShortPacket get() = ShortPacket(0x02, 0xA5)

    /**
     * The GPS state taken for "at rest" until a push has recorded the watch's own: 0, "off". An
     * assumption; a watch that reports another state gets no automatic push.
     */
    const val GPS_AT_REST = 0

    fun start(size: Int, name: String): ShortPacket {
        val ascii = name.toByteArray(Charsets.US_ASCII)
        require(ascii.size in 1 until NAME_SLOT) { "name '$name' does not fit the start request" }
        val payload = ByteArray(6 + NAME_SLOT)
        payload[0] = TYPE_NAMED_FILE.toByte()
        for (i in 0..3) payload[1 + i] = (size ushr (8 * i)).toByte()
        payload[5] = NOT_COMPRESSED.toByte()
        ascii.copyInto(payload, 6)
        return ShortPacket(COMMAND, KEY_START, payload)
    }

    fun prn(count: Int): ShortPacket = ShortPacket(COMMAND, KEY_PRN, byteArrayOf(count.toByte()))

    fun piece(bytes: ByteArray): ShortPacket = ShortPacket(COMMAND, KEY_PIECE, byteArrayOf(0) + bytes)

    fun end(sum: Long): ShortPacket = ShortPacket(COMMAND, KEY_END, ByteArray(4) { (sum ushr (8 * it)).toByte() })

    /** The unsigned 32-bit sum of every byte of [bytes]: the check the end request carries. */
    fun byteSum(bytes: ByteArray): Long = bytes.fold(0L) { acc, b -> (acc + (b.toLong() and 0xFF)) and 0xFFFF_FFFFL }

    fun isAnswer(packet: ShortPacket, key: Int): Boolean = packet.command == COMMAND && packet.key == key

    /** The error byte of a `D1` answer; null when the answer is too short to carry one. */
    fun error(packet: ShortPacket): Int? = packet.payload.getOrNull(0)?.toInt()?.and(0xFF)

    /** The PRN the watch granted in its `D1 05` answer; null when the answer carries none. */
    fun grantedPrn(packet: ShortPacket): Int? = packet.payload.getOrNull(1)?.toInt()?.and(0xFF)

    /** The watch's notice after a piece, read from a `D1 02` answer; null when it is too short. */
    fun notice(packet: ShortPacket): Notice? {
        val p = packet.payload
        if (!isAnswer(packet, KEY_PIECE) || p.size < 9) return null
        fun le(at: Int) = (0..3).fold(0L) { acc, i -> acc or ((p[at + i].toLong() and 0xFF) shl (8 * i)) }
        fun be(at: Int) = (0..3).fold(0L) { acc, i -> (acc shl 8) or (p[at + i].toLong() and 0xFF) }
        return Notice(error = p[0].toInt() and 0xFF, checkCode = le(1), offsetLe = le(5), offsetBe = be(5))
    }

    /**
     * The watch's notice after a piece. Hub's schema reads the offset left to right (big-endian)
     * while IDO writes integers little-endian; both readings are kept, and the offset counts as
     * right when either equals the bytes sent so far.
     */
    data class Notice(val error: Int, val checkCode: Long, val offsetLe: Long, val offsetBe: Long) {
        fun confirms(sent: Long): Boolean = error == 0 && (offsetLe == sent || offsetBe == sent)
    }

    /** What `02 A5` said: the GPS state and whether the watch counts its assist data valid (meanings **Unknown**, logged as numbers). */
    data class GpsStatus(val gpsState: Int, val assistValid: Int) {
        companion object {
            fun of(packet: ShortPacket): GpsStatus? {
                if (packet.command != 0x02 || packet.key != 0xA5 || packet.payload.size < 3) return null
                val p = packet.payload
                return GpsStatus(p[0].toInt() and 0xFF, (p[1].toInt() and 0xFF) or ((p[2].toInt() and 0xFF) shl 8))
            }
        }
    }
}

/** How a push of the assist file ended. */
enum class AssistPushOutcome {
    /** Every piece was acknowledged and the watch accepted the end and its sum. */
    SUCCESS,

    /** A connection mode request (`03 35`) got no answer; no transfer was started. */
    NO_MODE_ANSWER,

    /** The watch did not answer the start in time; nothing else was written. */
    NO_START_ANSWER,

    /** The watch answered the start with an error; nothing else was written. */
    START_REFUSED,

    /** The watch did not answer the PRN request, or refused it. */
    PRN_FAILED,

    /** The watch granted no PRN from 1 to 10; the app stopped before any piece. */
    PRN_UNUSABLE,

    /** A batch of pieces got no notice in time. */
    NO_NOTICE,

    /** A notice carried an error, or an offset that does not match what was sent. */
    NOTICE_REFUSED,

    /** The end got no answer in time. */
    NO_END_ANSWER,

    /** The watch answered the end with an error (for example a sum it disagrees with). */
    END_REFUSED,

    /** The whole push took longer than its budget. */
    TOO_SLOW,

    /** The connection dropped during the push. */
    LINK_LOST,

    /** A write was not accepted in time, or the watch kept sending; nothing was written into its stream. */
    WRITE_FAILED,

    /** The link carries too few bytes per write for a push of sensible length; nothing was written. */
    LINK_TOO_NARROW,

    /** The automatic push found the GPS in another state than at rest (maybe a workout); it wrote nothing but the status query. */
    GPS_IN_USE,
}

/** What one push did, for its record and its log. */
data class AssistPushResult(
    val outcome: AssistPushOutcome,
    val fileBytes: Int,
    val bytesSent: Long,
    val piecesSent: Int,
    val piecesTotal: Int,
    /** The error byte of the watch's last `D1` answer, when it carried one. */
    val watchError: Int? = null,
    val grantedPrn: Int? = null,
    val gpsBefore: AssistTransfer.GpsStatus? = null,
    val gpsAfter: AssistTransfer.GpsStatus? = null,
    val detail: String? = null,
) {
    val succeeded: Boolean get() = outcome == AssistPushOutcome.SUCCESS
}
