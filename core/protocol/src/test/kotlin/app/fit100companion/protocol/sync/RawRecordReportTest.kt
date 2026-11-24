package app.fit100companion.protocol.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import java.time.LocalDateTime
import app.fit100companion.protocol.SyntheticBacklog
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RawRecordReportTest {
    private val receivedAt = LocalDateTime.of(2015, 11, 15, 17, 20, 51).toInstant(ProtocolSamples.ZONE).toEpochMilli() + 307

    @Test
    fun `each record is one line with its type, sequence and every byte`() {
        val training = StoredRawRecord(RawWatchRecord(RawRecordKind.ACTIVITY, receivedAt, SyntheticSync.training.record()), null)
        val line = RawRecordReport.line(training, ProtocolSamples.ZONE)
        val hex = SyntheticSync.training.record().joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
        assertEquals("type=0x04 seq=3 kind=activity received=2015-11-15T17:20:51+01:00 session=kept-raw len=137 $hex", line)
        assertEquals(137 * 3 - 1, line.substringAfter("len=137 ").length, "nothing cut short")
    }

    @Test
    fun `the report has a header, a legend and the records oldest first, decoded ones named by session`() {
        val gps = StoredRawRecord(RawWatchRecord(RawRecordKind.GPS, receivedAt, SyntheticSync.gps.record()), "session-1")
        val steps = StoredRawRecord(RawWatchRecord(RawRecordKind.DAILY, receivedAt, SyntheticSync.steps.record()), null)
        val text = RawRecordReport.render(listOf(steps, gps), ProtocolSamples.ZONE, listOf("Fit100 Companion raw watch records", "App: test"))
        val lines = text.lines()
        assertEquals(listOf("Fit100 Companion raw watch records", "App: test", "Records: 2"), lines.take(3))
        assertEquals("", lines[4])
        assertEquals(listOf("type=0x08 seq=1 kind=daily", "type=0x05 seq=5 kind=gps"), lines.drop(5).take(2).map { it.substringBefore(" received") })
        assertEquals("session=session-1", lines[6].split(' ').single { it.startsWith("session=") })
    }

    @Test
    fun `a record too short for a header still gets a line`() {
        val stub = StoredRawRecord(RawWatchRecord(RawRecordKind.OTHER, receivedAt, byteArrayOf(1, 2, 3)), null)
        assertEquals("type=? seq=? kind=other received=2015-11-15T17:20:51+01:00 session=kept-raw len=3 01 02 03", RawRecordReport.line(stub, ProtocolSamples.ZONE))
    }

    @Test
    fun `a report reads back into the records it was written from, every byte, instant and session`() {
        val training = StoredRawRecord(RawWatchRecord(RawRecordKind.ACTIVITY, receivedAt, SyntheticSync.training.record()), "session-1447609989")
        val steps = StoredRawRecord(RawWatchRecord(RawRecordKind.DAILY, receivedAt + 5_000, SyntheticSync.steps.record()), null)
        val text = RawRecordReport.render(listOf(training, steps), ProtocolSamples.ZONE, listOf(RawRecordReport.TITLE, "App: test"))

        val read = RawRecordReport.read(text)

        assertEquals(0, read.damagedLines)
        assertEquals(listOf("session-1447609989", null), read.records.map { it.sessionId })
        assertEquals(listOf(RawRecordKind.ACTIVITY, RawRecordKind.DAILY), read.records.map { it.record.kind })
        // The report keeps whole seconds.
        assertEquals(listOf(receivedAt - 307, receivedAt + 5_000 - 307), read.records.map { it.record.receivedAtEpochMillis })
        assertContentEquals(SyntheticSync.training.record(), read.records[0].record.bytes)
        assertContentEquals(SyntheticSync.steps.record(), read.records[1].record.bytes)
    }

    @Test
    fun `a record kept as other reads back as the kind its bytes name`() {
        val night = StoredRawRecord(RawWatchRecord(RawRecordKind.OTHER, receivedAt, SyntheticBacklog.storedNight1116), null)
        val read = RawRecordReport.read(RawRecordReport.render(listOf(night), ProtocolSamples.ZONE, listOf(RawRecordReport.TITLE)))
        assertEquals(RawRecordKind.DAILY, read.records.single().record.kind)
    }

    @Test
    fun `a line cut short or not hex is counted and left out`() {
        val good = RawRecordReport.line(StoredRawRecord(RawWatchRecord(RawRecordKind.ACTIVITY, receivedAt, SyntheticSync.training.record()), null), ProtocolSamples.ZONE)
        val text = listOf(
            RawRecordReport.TITLE,
            good,
            good.substringBeforeLast(' '),
            good.replaceAfterLast(' ', "zz"),
            "type=0x04 seq=3 kind=activity received=yesterday session=kept-raw len=1 da",
        ).joinToString("\n")
        val read = RawRecordReport.read(text)
        assertEquals(1, read.records.size)
        assertEquals(3, read.damagedLines)
    }

    @Test
    fun `a report is known by its first line, also after a byte order mark`() {
        assertTrue(RawRecordReport.mayBeReport("${RawRecordReport.TITLE}\nApp: 0.1.0".toByteArray()))
        assertTrue(RawRecordReport.mayBeReport("\uFEFF${RawRecordReport.TITLE}".toByteArray()))
        assertFalse(RawRecordReport.mayBeReport("<?xml version=\"1.0\"?><gpx>".toByteArray()))
        assertFalse(RawRecordReport.mayBeReport("Fit100 Companion sync log".toByteArray()))
    }
}
