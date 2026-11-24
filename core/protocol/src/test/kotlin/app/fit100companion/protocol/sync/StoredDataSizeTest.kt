package app.fit100companion.protocol.sync

import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class StoredDataSizeTest {
    private fun payload(hex: String) = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `two announcement answers of one day read as two sizes`() {
        assertEquals(1862L, StoredDataSize.read(payload("46 07 00 00 00")), "17:20")
        assertEquals(1938L, StoredDataSize.read(payload("92 07 00 00 00")), "18:11")
    }

    @Test
    fun `the size is a little-endian 32-bit count in payload bytes 0 to 3`() {
        assertEquals(0x04030201L, StoredDataSize.read(payload("01 02 03 04 00")))
        assertEquals(0xFFFFFFFFL, StoredDataSize.read(payload("ff ff ff ff")), "unsigned")
    }

    @Test
    fun `an answer too short to hold a size gives none`() {
        assertNull(StoredDataSize.read(payload("00")))
        assertNull(StoredDataSize.read(ByteArray(0)))
    }

    @Test
    fun `the notification carries the size in its frame payload`() {
        val frame = assertIs<WatchMessage.Frame>(NotificationDecoder().feed(SyntheticSync.announceAnswer).single()).frame
        assertEquals(V3Frame.FRAME_ID_SYNC_TYPES, frame.frameId)
        assertEquals(1862L, StoredDataSize.read(frame.payload))
    }
}
