package app.fit100companion.importer

import java.io.IOException

/** The bytes are not a FIT file that can be decoded: wrong header, cut short, or failing their checksum. */
class FitFormatException(message: String) : IOException(message)

/**
 * One decoded FIT data message: its global message number and the values of its fields by field
 * number. A value is a [Long] for every integer type, a [Double] for floats and a [String] for
 * text; a field holding its type's "invalid" value, an array, or an unknown type is left out.
 */
internal class FitMessage(val number: Int, val fields: Map<Int, Any>) {
    fun long(field: Int): Long? = fields[field] as? Long

    fun double(field: Int): Double? = when (val v = fields[field]) {
        is Long -> v.toDouble()
        is Double -> v
        else -> null
    }

    fun string(field: Int): String? = fields[field] as? String
}

/**
 * Decodes the binary FIT container (Garmin's Flexible and Interoperable Data Transfer protocol) into
 * its data messages, as the FIT protocol describes it:
 * - a 12 or 14 byte header with the data size and ".FIT", the data, and a CRC-16 over both, which
 *   must match (a file cut short or damaged is refused, not half read);
 * - definition messages that give each local message type its global number, byte order and
 *   fields, data messages with a normal header, and data messages with a compressed timestamp
 *   header (a 5 bit offset on the last full timestamp);
 * - developer fields, which are skipped (their meaning lives in other messages and is not read);
 * - several FIT files chained one after another.
 *
 * Only the messages a caller asks for are kept; field values are decoded by the base type each
 * definition declares, with scales and offsets left to the caller.
 */
internal object FitDecoder {

    /** The FIT epoch, 1989-12-31T00:00:00Z, in Unix seconds. */
    const val FIT_EPOCH_SECONDS = 631_065_600L

    /** Timestamps below this count seconds since the device was switched on, not since the FIT epoch. */
    const val MIN_UTC_TIMESTAMP = 0x10000000L

    /** Field number of the timestamp every message may carry. */
    const val TIMESTAMP_FIELD = 253

    fun decode(bytes: ByteArray, wanted: Set<Int>): List<FitMessage> {
        val out = mutableListOf<FitMessage>()
        var pos = 0
        var files = 0
        while (pos < bytes.size) {
            // Bytes after a complete file that do not start another one are padding, not data.
            if (files > 0 && !startsFile(bytes, pos)) break
            pos = decodeFile(bytes, pos, wanted, out)
            files++
        }
        if (files == 0) throw FitFormatException("empty file")
        return out
    }

    /** Whether [bytes] begin like a FIT file. */
    fun looksLikeFit(bytes: ByteArray): Boolean = startsFile(bytes, 0)

    private fun startsFile(bytes: ByteArray, pos: Int): Boolean {
        if (bytes.size - pos < 12) return false
        val headerSize = bytes[pos].toInt() and 0xFF
        return (headerSize == 12 || headerSize == 14) &&
            bytes[pos + 8] == '.'.code.toByte() && bytes[pos + 9] == 'F'.code.toByte() &&
            bytes[pos + 10] == 'I'.code.toByte() && bytes[pos + 11] == 'T'.code.toByte()
    }

    /** Decodes the file starting at [start] and returns the position after its CRC. */
    private fun decodeFile(bytes: ByteArray, start: Int, wanted: Set<Int>, out: MutableList<FitMessage>): Int {
        if (!startsFile(bytes, start)) throw FitFormatException("no FIT header")
        val headerSize = bytes[start].toInt() and 0xFF
        val dataSize = Reader(bytes, false).u32(start + 4)
        val dataStart = start + headerSize
        if (dataStart + dataSize + 2 > bytes.size) throw FitFormatException("cut short")
        val dataEnd = dataStart + dataSize.toInt()
        val stored = (bytes[dataEnd].toInt() and 0xFF) or ((bytes[dataEnd + 1].toInt() and 0xFF) shl 8)
        if (crc(bytes, start, dataEnd) != stored) throw FitFormatException("checksum does not match")
        decodeRecords(bytes, dataStart, dataEnd, wanted, out)
        return dataEnd + 2
    }

    private class FieldDefinition(val number: Int, val size: Int, val baseType: Int)

    private class Definition(val global: Int, val bigEndian: Boolean, val fields: List<FieldDefinition>, val developerBytes: Int) {
        val size: Int = fields.sumOf { it.size } + developerBytes
    }

    private fun decodeRecords(bytes: ByteArray, start: Int, end: Int, wanted: Set<Int>, out: MutableList<FitMessage>) {
        val definitions = arrayOfNulls<Definition>(16)
        var lastTimestamp = -1L
        var p = start
        fun need(until: Int) {
            if (until > end) throw FitFormatException("a message runs past the end of the data")
        }
        while (p < end) {
            val header = bytes[p++].toInt() and 0xFF
            when {
                header and 0x80 != 0 -> {
                    // Compressed timestamp header: local type in bits 5-6, offset in bits 0-4.
                    val definition = definitions[(header shr 5) and 0x03] ?: throw FitFormatException("data before its definition")
                    if (lastTimestamp < 0) throw FitFormatException("a compressed timestamp before any full one")
                    val offset = (header and 0x1F).toLong()
                    var timestamp = (lastTimestamp and 0x1F.inv().toLong()) + offset
                    if (offset < (lastTimestamp and 0x1F)) timestamp += 0x20
                    lastTimestamp = timestamp
                    need(p + definition.size)
                    val message = read(bytes, p, definition, wanted)
                    if (message != null) out += FitMessage(message.number, message.fields + (TIMESTAMP_FIELD to timestamp))
                    p += definition.size
                }
                header and 0x40 != 0 -> {
                    val local = header and 0x0F
                    need(p + 5)
                    val bigEndian = when (bytes[p + 1].toInt()) {
                        0 -> false
                        1 -> true
                        else -> throw FitFormatException("unknown byte order")
                    }
                    val global = Reader(bytes, bigEndian).u16(p + 2)
                    val count = bytes[p + 4].toInt() and 0xFF
                    p += 5
                    need(p + 3 * count)
                    val fields = List(count) { i ->
                        val at = p + 3 * i
                        FieldDefinition(bytes[at].toInt() and 0xFF, bytes[at + 1].toInt() and 0xFF, bytes[at + 2].toInt() and 0xFF)
                    }
                    p += 3 * count
                    var developerBytes = 0
                    if (header and 0x20 != 0) {
                        need(p + 1)
                        val developerCount = bytes[p].toInt() and 0xFF
                        p += 1
                        need(p + 3 * developerCount)
                        for (i in 0 until developerCount) developerBytes += bytes[p + 3 * i + 1].toInt() and 0xFF
                        p += 3 * developerCount
                    }
                    definitions[local] = Definition(global, bigEndian, fields, developerBytes)
                }
                else -> {
                    val definition = definitions[header and 0x0F] ?: throw FitFormatException("data before its definition")
                    need(p + definition.size)
                    val message = read(bytes, p, definition, wanted)
                    val timestamp = message?.long(TIMESTAMP_FIELD) ?: timestampOf(bytes, p, definition)
                    if (timestamp != null) lastTimestamp = timestamp
                    if (message != null) out += message
                    p += definition.size
                }
            }
        }
    }

    /** The message at [at] if it is [wanted], else null. */
    private fun read(bytes: ByteArray, at: Int, definition: Definition, wanted: Set<Int>): FitMessage? {
        if (definition.global !in wanted) return null
        val reader = Reader(bytes, definition.bigEndian)
        val fields = HashMap<Int, Any>(definition.fields.size * 2)
        var p = at
        for (field in definition.fields) {
            value(reader, p, field)?.let { fields[field.number] = it }
            p += field.size
        }
        return FitMessage(definition.global, fields)
    }

    /** The timestamp of a message nobody asked for: compressed timestamps count on from it. */
    private fun timestampOf(bytes: ByteArray, at: Int, definition: Definition): Long? {
        var p = at
        for (field in definition.fields) {
            if (field.number == TIMESTAMP_FIELD) return value(Reader(bytes, definition.bigEndian), p, field) as? Long
            p += field.size
        }
        return null
    }

    /** Sizes of the base types by their number (the low five bits of the declared type). */
    private val BASE_SIZES = intArrayOf(1, 1, 1, 2, 2, 4, 4, 1, 4, 8, 1, 2, 4, 1, 8, 8, 8)

    private fun value(reader: Reader, at: Int, field: FieldDefinition): Any? {
        val type = field.baseType and 0x1F
        if (type >= BASE_SIZES.size) return null
        if (type == 7) return reader.string(at, field.size)
        // Arrays and fields whose size does not fit their type are not single values.
        if (field.size != BASE_SIZES[type]) return null
        return when (type) {
            0, 2, 13 -> reader.u8(at).toLong().takeIf { it != 0xFFL }
            1 -> reader.s8(at).toLong().takeIf { it != 0x7FL }
            3 -> reader.s16(at).toLong().takeIf { it != 0x7FFFL }
            4 -> reader.u16(at).toLong().takeIf { it != 0xFFFFL }
            5 -> reader.s32(at).toLong().takeIf { it != 0x7FFFFFFFL }
            6 -> reader.u32(at).takeIf { it != 0xFFFFFFFFL }
            8 -> reader.s32(at).takeIf { it != -1 }?.let { Float.fromBits(it).toDouble() }?.takeIf { it.isFinite() }
            9 -> reader.s64(at).takeIf { it != -1L }?.let { Double.fromBits(it) }?.takeIf { it.isFinite() }
            10 -> reader.u8(at).toLong().takeIf { it != 0L }
            11 -> reader.u16(at).toLong().takeIf { it != 0L }
            12 -> reader.u32(at).takeIf { it != 0L }
            14 -> reader.s64(at).takeIf { it != Long.MAX_VALUE }
            15 -> reader.s64(at).takeIf { it != -1L && it >= 0 }
            16 -> reader.s64(at).takeIf { it != 0L && it > 0 }
            else -> null
        }
    }

    private class Reader(private val bytes: ByteArray, private val bigEndian: Boolean) {
        fun u8(at: Int): Int = bytes[at].toInt() and 0xFF

        fun s8(at: Int): Int = bytes[at].toInt()

        fun u16(at: Int): Int = if (bigEndian) (u8(at) shl 8) or u8(at + 1) else u8(at) or (u8(at + 1) shl 8)

        fun s16(at: Int): Int = u16(at).toShort().toInt()

        fun s32(at: Int): Int =
            if (bigEndian) (u8(at) shl 24) or (u8(at + 1) shl 16) or (u8(at + 2) shl 8) or u8(at + 3)
            else u8(at) or (u8(at + 1) shl 8) or (u8(at + 2) shl 16) or (u8(at + 3) shl 24)

        /** An unsigned 32 bit value; negative only when it does not fit an [Int], which FIT sizes never reach. */
        fun u32(at: Int): Long = s32(at).toLong() and 0xFFFFFFFFL

        fun s64(at: Int): Long {
            val a = s32(at).toLong() and 0xFFFFFFFFL
            val b = s32(at + 4).toLong() and 0xFFFFFFFFL
            return if (bigEndian) (a shl 32) or b else (b shl 32) or a
        }

        /** UTF-8 text up to its first NUL; null when empty. */
        fun string(at: Int, size: Int): String? {
            var end = at
            while (end < at + size && bytes[end] != 0.toByte()) end++
            return String(bytes, at, end - at, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }
    }

    private val CRC_TABLE = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    /** The FIT CRC-16 of [bytes] from [from] (inclusive) to [to] (exclusive). */
    fun crc(bytes: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) {
            val byte = bytes[i].toInt() and 0xFF
            var tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[byte and 0xF]
            tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[(byte shr 4) and 0xF]
        }
        return crc
    }
}
