package app.fit100companion.protocol.frame

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NotificationDecoderTest {
    private val frame = V3Frame(0x0004, 3, ByteArray(50) { it.toByte() })
    private val small = V3Frame(0x0004, 4, byteArrayOf(0x33, 0x33))

    private fun frames(messages: List<WatchMessage>) = messages.filterIsInstance<WatchMessage.Frame>().map { it.frame }

    @Test
    fun `pieces of a frame are reassembled`() {
        val decoder = NotificationDecoder()
        val pieces = frame.pieces(20)
        val messages = pieces.flatMap { decoder.feed(it) }
        assertEquals(listOf(WatchMessage.Frame(frame)), messages)
        assertEquals(false, decoder.inFrame)
    }

    @Test
    fun `short packets between frame pieces are read on their own`() {
        val decoder = NotificationDecoder()
        val pieces = frame.pieces(20)
        val messages = decoder.feed(byteArrayOf(0x02, 0x05, 0x50)) +
            decoder.feed(pieces[0]) +
            decoder.feed(byteArrayOf(0x07, 0x40, 0x00)) +
            pieces.drop(1).flatMap { decoder.feed(it) } +
            decoder.feed(small.encode())
        assertEquals(
            listOf(
                WatchMessage.Packet(ShortPacket(0x02, 0x05, byteArrayOf(0x50))),
                WatchMessage.Packet(ShortPacket(0x07, 0x40, byteArrayOf(0x00))),
                WatchMessage.Frame(frame),
                WatchMessage.Frame(small),
            ),
            messages,
        )
    }

    @Test
    fun `a new frame start drops an unfinished frame`() {
        val decoder = NotificationDecoder()
        decoder.feed(frame.pieces(20)[0])
        val messages = decoder.feed(small.encode())
        assertIs<WatchMessage.Corrupt>(messages[0])
        assertEquals(listOf(small), frames(messages))
    }

    @Test
    fun `a piece without a frame start is corrupt`() {
        assertIs<WatchMessage.Corrupt>(NotificationDecoder().feed(byteArrayOf(0x33, 1, 2, 3)).single())
    }

    @Test
    fun `a frame with a bad crc is corrupt and the decoder carries on`() {
        val decoder = NotificationDecoder()
        val bad = small.encode().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertIs<WatchMessage.Corrupt>(decoder.feed(bad).single())
        assertEquals(listOf(small), frames(decoder.feed(small.encode())))
    }

    @Test
    fun `bytes after the CRC are cut off by the length field`() {
        val bytes = small.encode() + byteArrayOf(1)
        assertEquals(listOf(small), frames(NotificationDecoder().feed(bytes)))
    }

    @Test
    fun `an implausible length is corrupt`() {
        val bytes = small.encode().also { it[6] = 2; it[7] = 0 }
        assertIs<WatchMessage.Corrupt>(NotificationDecoder().feed(bytes).single())
    }

    @Test
    fun `a one byte notification is corrupt`() {
        assertIs<WatchMessage.Corrupt>(NotificationDecoder().feed(byteArrayOf(0x02)).single())
    }

    @Test
    fun `a last piece padded after the CRC still gives the frame, and the CRC still decides`() {
        val pieces = frame.pieces(20)
        val padded = pieces.dropLast(1) + (pieces.last() + ByteArray(4))
        val decoder = NotificationDecoder()
        assertEquals(WatchMessage.Frame(frame), padded.flatMap { decoder.feed(it) }.single())

        val broken = padded.toMutableList().also { it[0] = it[0].copyOf().apply { this[14] = (this[14] + 1).toByte() } }
        val fresh = NotificationDecoder()
        val message = assertIs<WatchMessage.Corrupt>(broken.flatMap { fresh.feed(it) }.single())
        assertTrue("CRC" in message.reason && "pieces carried" in message.reason, message.reason)
    }

    @Test
    fun `reset drops a half collected frame`() {
        val decoder = NotificationDecoder()
        decoder.feed(frame.pieces(20)[0])
        decoder.reset()
        assertIs<WatchMessage.Corrupt>(decoder.feed(frame.pieces(20)[1]).single(), "the rest no longer belongs to a frame")
    }

    @Test
    fun `short packets encode command key and payload`() {
        assertContentEquals(byteArrayOf(0x03, 0x01, 0x7E, 0x0A), ShortPacket(0x03, 0x01, byteArrayOf(0x7E, 0x0A)).encode())
        assertEquals(ShortPacket(0x03, 0x01, byteArrayOf(0x7E)), ShortPacket.decode(byteArrayOf(0x03, 0x01, 0x7E)))
        assertFailsWith<IllegalArgumentException> { ShortPacket(0x33, 0x01) }
    }
}
