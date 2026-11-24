package app.fit100companion.protocol.frame

/** The two CRC-16 variants with polynomial 0x1021 and initial value 0xFFFF, no reflection. */
object Crc16 {
    /** CRC-16/CCITT-FALSE: no final XOR. Check value for ASCII "123456789" is 0x29B1. */
    fun ccittFalse(bytes: ByteArray, from: Int = 0, toExclusive: Int = bytes.size): Int = raw(bytes, from, toExclusive)

    /** CRC-16/GENIBUS: final XOR 0xFFFF. Check value for ASCII "123456789" is 0xD64E. */
    fun genibus(bytes: ByteArray, from: Int = 0, toExclusive: Int = bytes.size): Int = raw(bytes, from, toExclusive) xor 0xFFFF

    private fun raw(bytes: ByteArray, from: Int, toExclusive: Int): Int {
        var crc = 0xFFFF
        for (i in from until toExclusive) {
            crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }
}
