package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncLogTest {
    private var now = 1_763_200_800_000L // 2025-11-15T10:00:00Z

    @Test
    fun `lines carry the local time and the time since the line before`() {
        val log = SyncLog({ now })
        log.note("first")
        now += 750
        log.note("second")
        assertEquals(
            listOf("Header", "", "10:00:00.000             first", "10:00:00.750  +   750 ms  second", ""),
            log.render(ZoneOffset.UTC, listOf("Header")).lines(),
        )
    }

    @Test
    fun `a long log keeps its start and its end and says how much was left out`() {
        val log = SyncLog({ now }, headCapacity = 3, tailCapacity = 2)
        repeat(10) { log.note("line $it") }
        assertEquals(listOf("line 0", "line 1", "line 2", "... 5 entries left out to keep the log short ...", "line 8", "line 9"), log.entries().map { it.text })
    }

    @Test
    fun `bytes and messages are described readably and long ones are cut short`() {
        assertEquals("33 da ad", SyncLog.hex(byteArrayOf(0x33, 0xDA.toByte(), 0xAD.toByte())))
        assertEquals("00 01 ... (+2 B)", SyncLog.hex(byteArrayOf(0, 1, 2, 3), max = 2))
        assertEquals("frame id 0x0004 seq 7, payload 2 B: 00 09", SyncLog.describe(V3Frame(0x0004, 7, byteArrayOf(0, 9))))
        assertTrue(SyncLog.describe(WatchMessage.Packet(ShortPacket(0x07, 0x40, byteArrayOf(1)))).endsWith("(watch event)"))
        assertEquals("corrupt: bad CRC", SyncLog.describe(WatchMessage.Corrupt("bad CRC")))
    }
}
