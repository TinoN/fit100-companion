package app.fit100companion.protocol.frame

import app.fit100companion.protocol.hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class V3FrameTest {
    @Test
    fun `crc check values`() {
        val check = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0x29B1, Crc16.ccittFalse(check))
        assertEquals(0xD64E, Crc16.genibus(check))
    }

    @Test
    fun `an empty function table query matches the spec example`() {
        assertContentEquals(hex("33 DA AD DA AD 01 0B 00 1A 00 01 00 0C AC"), V3Frame(0x001A, 1, ByteArray(0)).encode())
    }

    @Test
    fun `frame layout matches the spec byte for byte`() {
        val frame = V3Frame(frameId = 0x0004, sequence = 0x0102, payload = byteArrayOf(0x01, 0x04, 0x00))
        val bytes = frame.encode()
        val crc = Crc16.ccittFalse(bytes, 1, bytes.size - 2)
        val expected = hex(
            """
            33              # marker
            DA AD DA AD     # magic
            01              # frame version
            0E 00           # length 14 = 11 (magic to sequence) + 3 payload
            04 00           # frame id 0x0004
            02 01           # sequence 0x0102
            01 04 00        # payload
            """,
        ) + byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte())
        assertContentEquals(expected, bytes)
    }

    @Test
    fun `encode and decode round trip`() {
        val frame = V3Frame(0x001A, 65535, ByteArray(300) { (it * 7).toByte() })
        assertEquals(frame, V3Frame.decode(frame.encode()))
    }

    @Test
    fun `a frame sent with the genibus crc variant is accepted too`() {
        val bytes = V3Frame(0x0004, 1, byteArrayOf(5, 6)).encode()
        val crc = Crc16.genibus(bytes, 1, bytes.size - 2)
        bytes[bytes.size - 2] = (crc and 0xFF).toByte()
        bytes[bytes.size - 1] = (crc shr 8).toByte()
        val (frame, variant) = V3Frame.decodeWithCrc(bytes)
        assertEquals(V3Frame(0x0004, 1, byteArrayOf(5, 6)), frame)
        assertEquals(V3Frame.CrcVariant.GENIBUS, variant)
    }

    @Test
    fun `long frames are cut into pieces that each start with the marker`() {
        val frame = V3Frame(0x0004, 7, ByteArray(50) { it.toByte() })
        val pieces = frame.pieces(20)
        val bytes = frame.encode()
        assertEquals(listOf(20, 20, 20, 7), pieces.map { it.size })
        assertContentEquals(bytes.copyOfRange(0, 20), pieces[0])
        pieces.drop(1).forEach { assertEquals(0x33, it[0].toInt()) }
        assertContentEquals(bytes, pieces[0] + pieces.drop(1).flatMap { it.drop(1) }.toByteArray())
        assertEquals(listOf(bytes.size), frame.pieces(bytes.size).map { it.size }, "a frame that fits goes in one piece")
    }

    @Test
    fun `record view drops command byte and crc`() {
        val view = V3Frame(0x0004, 3, byteArrayOf(9, 8, 7)).recordView()
        assertEquals(14, view.size)
        assertContentEquals(V3Frame.MAGIC, view.copyOfRange(0, 4))
        assertEquals(0x04, view[7].toInt())
        assertEquals(9, view[11].toInt(), "payload starts at record byte 11")
    }

    @Test
    fun `decode rejects corrupted frames`() {
        val good = V3Frame(0x0004, 1, byteArrayOf(1, 2, 3, 4)).encode()
        val badCrc = good.copyOf().also { it[13] = (it[13] + 1).toByte() }
        assertTrue(assertFailsWith<V3FrameException> { V3Frame.decode(badCrc) }.message!!.contains("CRC"))
        val badMagic = good.copyOf().also { it[2] = 0 }
        assertFailsWith<V3FrameException> { V3Frame.decode(badMagic) }
        assertFailsWith<V3FrameException> { V3Frame.decode(good.copyOf(good.size - 1)) }
        val badVersion = good.copyOf().also { it[5] = 2 }
        assertFailsWith<V3FrameException> { V3Frame.decode(badVersion) }
        assertFailsWith<V3FrameException> { V3Frame.decode(byteArrayOf(0x33)) }
    }
}
