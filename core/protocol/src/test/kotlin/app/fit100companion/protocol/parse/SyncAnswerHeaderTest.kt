package app.fit100companion.protocol.parse

import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.frame.V3Frame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The sync answer header, checked against the fixture answers of a Fit100 M round ([SyntheticSync]). */
class SyncAnswerHeaderTest {
    private class Expected(val answer: SyntheticSync.Answer, val type: Int, val today: Int, val items: Int, val head: Int, val detail: Long)

    private val answers = listOf(
        Expected(SyntheticSync.steps, 0x08, 1, items = 70, head = 36, detail = 700),
        Expected(SyntheticSync.heartRate, 0x03, 1, items = 399, head = 31, detail = 798),
        Expected(SyntheticSync.training, 0x04, 0, items = 0, head = 112, detail = 0),
        Expected(SyntheticSync.gps, 0x05, 0, items = 0, head = 21, detail = 0),
        Expected(SyntheticSync.spo2, 0x01, 1, items = 0, head = 13, detail = 0),
    )

    @Test
    fun `each data answer announces exactly the bytes it carried`() {
        answers.forEach { e ->
            val record = e.answer.record()
            val header = SyncAnswerHeader.readComplete(record)
            val what = "type 0x%02x".format(e.type)
            assertEquals(SyncAnswerHeader(0, e.type, e.today, 0, e.items, e.head, e.detail, hasNext = false), header, what)
            assertEquals(e.answer.payloadSize - 14L, e.head + e.detail, "$what: head + detail is the payload after the header")
            assertEquals(record.size.toLong(), header.end, what)
        }
    }

    @Test
    fun `close confirmations pass the CRC and echo the item count and head size, with no detail`() {
        val expected = answers.associateBy { it.type }
        SyntheticSync.closeAnswers.forEach { (type, bytes) ->
            val frame = V3Frame.decode(bytes)
            val header = SyncAnswerHeader.read(frame.recordView())
            val data = expected.getValue(type)
            assertEquals(SyncAnswerHeader(1, type, data.today, 0, data.items, data.head, 0, hasNext = false), header, "close of 0x%02x".format(type))
        }
    }

    @Test
    fun `our frame encoder reproduces the SpO2 notification byte for byte`() {
        val encoded = SyntheticSync.spo2.frame().encode()
        assertEquals(41, encoded.size)
        assertContentEquals(SyntheticSync.spo2NotificationStart, encoded.copyOf(40))
    }

    @Test
    fun `the empty training and GPS answers hold no session, whatever the bytes the log cut off were`() {
        for (fill in listOf(0x00, 0xFF, 0x5A)) {
            for (answer in listOf(SyntheticSync.training, SyntheticSync.gps)) {
                val record = answer.record(fill)
                assertTrue(SyncAnswerHeader.readComplete(record).holdsNoSession(record), "fill 0x%02x".format(fill))
            }
        }
    }

    @Test
    fun `answers with detail, or with a dated head, are not empty`() {
        val steps = SyntheticSync.steps.record()
        assertFalse(SyncAnswerHeader.read(steps).holdsNoSession(steps))
        // A training head with a real start date but no series: a summary-only session.
        val dated = SyntheticSync.training.record().copyOf().also { it[26] = 0xDF.toByte(); it[27] = 0x07 }
        assertFalse(SyncAnswerHeader.readComplete(dated).holdsNoSession(dated))
        // A head too short to carry a date, with no detail, holds nothing.
        val bare = RecordFixtures.dailyRecord(0x04, ByteArray(0), ByteArray(0))
        assertTrue(SyncAnswerHeader.readComplete(bare).holdsNoSession(bare))
    }

    @Test
    fun `a record shorter than its header announces is rejected`() {
        val record = SyntheticSync.training.record()
        val error = assertFailsWith<RecordFormatException> { SyncAnswerHeader.readComplete(record.copyOf(record.size - 1)) }
        assertEquals("record 0x04 announces 137 bytes (head 112, detail 0), has 136", error.message)
        assertFailsWith<RecordFormatException> { SyncAnswerHeader.read(record.copyOf(20)) }
    }
}
