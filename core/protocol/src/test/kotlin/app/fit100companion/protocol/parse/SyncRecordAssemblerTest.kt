package app.fit100companion.protocol.parse

import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.V3Frame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncRecordAssemblerTest {
    private val record = RecordFixtures.activityRecord(ProtocolSamples.run())

    @Test
    fun `a record split over many frames is rebuilt byte for byte`() {
        val frames = RecordFixtures.framesFor(record, contentPerFrame = 64)
        assertTrue(frames.size > 10)
        val assembler = SyncRecordAssembler()
        frames.forEach(assembler::accept)
        val rebuilt = assembler.finish().single()
        assertTrue(rebuilt.complete)
        assertEquals(0x04, rebuilt.dataType)
        // Length (5..6) and sequence (9..10) are per-frame transport fields; the rest must match.
        listOf(0..4, 7..8, 11..13, 16..24).forEach { range ->
            assertContentEquals(record.sliceArray(range), rebuilt.bytes.sliceArray(range), "header bytes $range")
        }
        assertContentEquals(record.copyOfRange(25, record.size), rebuilt.bytes.copyOfRange(25, rebuilt.bytes.size))
    }

    @Test
    fun `consecutive records are separated by their zero offset frame`() {
        val gps = RecordFixtures.gpsRecord(ProtocolSamples.run().gpsTrack!!)
        val assembler = SyncRecordAssembler()
        (RecordFixtures.framesFor(record) + RecordFixtures.framesFor(gps)).forEach(assembler::accept)
        val records = assembler.finish()
        assertEquals(listOf(0x04, 0x05), records.map { it.dataType })
        assertTrue(records.all { it.complete })
    }

    @Test
    fun `a missing continuation frame marks the record incomplete`() {
        val frames = RecordFixtures.framesFor(record, contentPerFrame = 64).toMutableList()
        frames.removeAt(3)
        val assembler = SyncRecordAssembler()
        frames.forEach(assembler::accept)
        assertFalse(assembler.finish().single().complete)
    }

    @Test
    fun `frames of other commands are ignored`() {
        val assembler = SyncRecordAssembler()
        assembler.accept(V3Frame(0x001A, 0, ByteArray(40)))
        assertEquals(emptyList(), assembler.finish())
    }

    @Test
    fun `finish clears the assembler`() {
        val assembler = SyncRecordAssembler()
        RecordFixtures.framesFor(record).forEach(assembler::accept)
        assertEquals(1, assembler.finish().size)
        assertEquals(0, assembler.finish().size)
    }
}
