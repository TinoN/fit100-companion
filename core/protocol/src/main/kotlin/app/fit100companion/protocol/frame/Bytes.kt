package app.fit100companion.protocol.frame

/** Little-endian reads over a byte array, with bounds checks that name the field. */
class LeReader(private val bytes: ByteArray) {
    val size: Int get() = bytes.size

    fun u8(offset: Int, field: String = "byte"): Int {
        require(offset, 1, field)
        return bytes[offset].toInt() and 0xFF
    }

    fun u16(offset: Int, field: String = "u16"): Int {
        require(offset, 2, field)
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    fun u32(offset: Int, field: String = "u32"): Long {
        require(offset, 4, field)
        var value = 0L
        for (i in 3 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    fun slice(from: Int, toExclusive: Int): ByteArray = bytes.copyOfRange(from, toExclusive)

    private fun require(offset: Int, length: Int, field: String) {
        if (offset < 0 || offset + length > bytes.size) {
            throw RecordFormatException("$field at offset $offset needs $length byte(s), record has ${bytes.size}")
        }
    }
}

/** Thrown when bytes do not match the expected watch record layout. */
class RecordFormatException(message: String) : IllegalArgumentException(message)

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun MutableList<Byte>.addLe(value: Long, size: Int) {
    for (i in 0 until size) add(((value shr (8 * i)) and 0xFF).toByte())
}
