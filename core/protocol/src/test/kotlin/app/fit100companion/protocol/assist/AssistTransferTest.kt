package app.fit100companion.protocol.assist

import app.fit100companion.protocol.frame.ShortPacket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The file transfer's bytes, as Hub's schema and IDO's native code lay them out (report section 1.3). */
class AssistTransferTest {
    private fun hex(text: String) = text.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `the start is 20 bytes with the name zero-padded in its 12-byte slot`() {
        assertContentEquals(
            hex("d1 01 ff 5a 0f 01 00 00 45 50 4f 2e 44 41 54 00 00 00 00 00"),
            AssistTransfer.start(69466, "EPO.DAT").encode(),
        )
        assertFailsWith<IllegalArgumentException> { AssistTransfer.start(1, "TWELVE.CHARS") }
    }

    @Test
    fun `PRN, piece and end`() {
        assertContentEquals(hex("d1 05 01"), AssistTransfer.prn(1).encode())
        assertContentEquals(hex("d1 02 00 aa bb"), AssistTransfer.piece(hex("aa bb")).encode())
        assertContentEquals(hex("d1 03 78 56 34 12"), AssistTransfer.end(0x12345678).encode())
        assertContentEquals(hex("02 a5"), AssistTransfer.GPS_STATUS.encode())
    }

    @Test
    fun `the sum is the unsigned 32-bit sum of every byte`() {
        assertEquals(0L, AssistTransfer.byteSum(ByteArray(0)))
        assertEquals(255L + 1 + 128, AssistTransfer.byteSum(hex("ff 01 80")))
        assertEquals(69466L * 255, AssistTransfer.byteSum(ByteArray(69466) { -1 }))
    }

    @Test
    fun `a notice confirms the offset read little- or big-endian, and only without an error`() {
        val le = AssistTransfer.notice(ShortPacket.decode(hex("d1 02 00 11 22 33 44 f1 00 00 00")))!!
        assertEquals(0x44332211L, le.checkCode)
        assertTrue(le.confirms(241))
        assertFalse(le.confirms(240))
        val be = AssistTransfer.notice(ShortPacket.decode(hex("d1 02 00 00 00 00 00 00 00 00 f1")))!!
        assertTrue(be.confirms(241))
        assertFalse(AssistTransfer.notice(ShortPacket.decode(hex("d1 02 0d 00 00 00 00 f1 00 00 00")))!!.confirms(241), "an error is never a confirmation")
        assertNull(AssistTransfer.notice(ShortPacket.decode(hex("d1 02 00"))), "too short")
        assertNull(AssistTransfer.notice(ShortPacket.decode(hex("d1 03 00 00 00 00 00 00 00 00 00"))), "not a notice")
    }

    @Test
    fun `answers carry their error and the granted PRN`() {
        assertEquals(0, AssistTransfer.error(ShortPacket.decode(hex("d1 01 00"))))
        assertEquals(22, AssistTransfer.error(ShortPacket.decode(hex("d1 01 16"))))
        assertNull(AssistTransfer.error(ShortPacket.decode(hex("d1 01"))))
        assertEquals(10, AssistTransfer.grantedPrn(ShortPacket.decode(hex("d1 05 00 0a"))))
        assertEquals(AssistTransfer.GpsStatus(1, 0x0102), AssistTransfer.GpsStatus.of(ShortPacket.decode(hex("02 a5 01 02 01"))))
        assertNull(AssistTransfer.GpsStatus.of(ShortPacket.decode(hex("02 a5 01"))))
    }
}
