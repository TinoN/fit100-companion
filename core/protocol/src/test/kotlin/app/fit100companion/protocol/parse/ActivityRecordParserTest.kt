package app.fit100companion.protocol.parse

import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.RecordFormatException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivityRecordParserTest {
    private val parser = ActivityRecordParser(ProtocolSamples.CATALOG)
    private val zone = ProtocolSamples.ZONE
    private val sessions = listOf(ProtocolSamples.run(), SampleSessions.treadmillRun(), SampleSessions.yoga())

    private fun parse(record: ByteArray) = parser.parse(record, zone)

    /** Writes [value] little-endian over [size] bytes at [offset] of a copy of [record]. */
    private fun ByteArray.with(offset: Int, size: Int, value: Long) = copyOf().also { r ->
        for (i in 0 until size) r[offset + i] = ((value shr (8 * i)) and 0xFF).toByte()
    }

    @Test
    fun `every field of a 112-byte head record is parsed back exactly`() {
        sessions.forEach { session ->
            assertEquals(session.copy(gpsTrack = null), parse(RecordFixtures.activityRecord(session)))
        }
    }

    @Test
    fun `every field of a 118-byte real-time record is parsed back, under either training code`() {
        sessions.forEach { session ->
            // That layout has no real-speed series and no interval phases.
            val expected = session.copy(
                gpsTrack = null,
                series = session.series.copy(speed = SampledSeries(SessionSeries.DEFAULT_FAST_INTERVAL_SECONDS, emptyList()), intervals = emptyList()),
            )
            for (code in listOf(0x0D, 0x0E)) {
                val parsed = parse(RecordFixtures.realTimeActivityRecord(session, dataType = code))
                assertEquals(expected.copy(recordFormat = expected.recordFormat.copy(dataType = code)), parsed)
            }
        }
    }

    @Test
    fun `summary fields of the 112-byte head sit at their documented offsets`() {
        assertOffsets(
            RecordFixtures.activityRecord(blankSession()),
            listOf(
                Probe(33, 2) { it.summary.heartRateIntervalRaw.toLong() }, Probe(36, 1) { it.startType.toLong() },
                Probe(37, 1) { it.sport.idoCode.toLong() }, Probe(38, 4) { it.summary.steps },
                Probe(42, 4) { it.summary.durationSeconds }, Probe(46, 4) { it.summary.calories },
                Probe(50, 4) { it.summary.distanceMeters }, Probe(54, 1) { it.summary.heartRate.avg.toLong() },
                Probe(55, 1) { it.summary.heartRate.max.toLong() }, Probe(56, 1) { it.summary.heartRate.min.toLong() },
                Probe(57, 1) { it.summary.stepFrequency.avg.toLong() }, Probe(58, 1) { it.summary.stepFrequency.max.toLong() },
                Probe(59, 1) { it.summary.strideLengthCm.avg.toLong() }, Probe(60, 1) { it.summary.strideLengthCm.max.toLong() },
                Probe(61, 2) { it.summary.speedRaw.avg.toLong() }, Probe(63, 2) { it.summary.speedRaw.max.toLong() },
                Probe(65, 2) { it.summary.kmPaceSeconds.avg.toLong() }, Probe(67, 2) { it.summary.kmPaceSeconds.fastest.toLong() },
                Probe(69, 2) { it.summary.paceSpeedRaw.avg.toLong() }, Probe(71, 2) { it.summary.paceSpeedRaw.fastest.toLong() },
                Probe(73, 4) { it.summary.zoneTimes.warmUp }, Probe(77, 4) { it.summary.zoneTimes.fatBurning },
                Probe(81, 4) { it.summary.zoneTimes.aerobic }, Probe(85, 4) { it.summary.zoneTimes.anaerobic },
                Probe(89, 4) { it.summary.zoneTimes.extreme }, Probe(93, 1) { it.summary.trainingEffectRaw.toLong() },
                Probe(94, 2) { it.summary.vo2Max.toLong() },
            ),
        )
    }

    @Test
    fun `summary fields of the 118-byte real-time head sit at their documented offsets`() {
        assertOffsets(
            RecordFixtures.realTimeActivityRecord(blankSession()),
            listOf(
                Probe(34, 2) { it.summary.heartRateIntervalRaw.toLong() }, Probe(37, 1) { it.startType.toLong() },
                Probe(38, 1) { it.sport.idoCode.toLong() }, Probe(42, 4) { it.summary.steps },
                Probe(46, 4) { it.summary.durationSeconds }, Probe(50, 4) { it.summary.calories },
                Probe(54, 4) { it.summary.distanceMeters }, Probe(58, 1) { it.summary.heartRate.avg.toLong() },
                Probe(59, 1) { it.summary.heartRate.max.toLong() }, Probe(60, 1) { it.summary.heartRate.min.toLong() },
                Probe(61, 1) { it.summary.stepFrequency.avg.toLong() }, Probe(62, 1) { it.summary.stepFrequency.max.toLong() },
                Probe(63, 1) { it.summary.strideLengthCm.avg.toLong() }, Probe(64, 1) { it.summary.strideLengthCm.max.toLong() },
                Probe(65, 2) { it.summary.speedRaw.avg.toLong() }, Probe(67, 2) { it.summary.speedRaw.max.toLong() },
                Probe(69, 2) { it.summary.kmPaceSeconds.avg.toLong() }, Probe(71, 2) { it.summary.kmPaceSeconds.fastest.toLong() },
                Probe(73, 2) { it.summary.paceSpeedRaw.avg.toLong() }, Probe(75, 2) { it.summary.paceSpeedRaw.fastest.toLong() },
                Probe(77, 4) { it.summary.zoneTimes.warmUp }, Probe(81, 4) { it.summary.zoneTimes.fatBurning },
                Probe(85, 4) { it.summary.zoneTimes.aerobic }, Probe(89, 4) { it.summary.zoneTimes.anaerobic },
                Probe(93, 4) { it.summary.zoneTimes.extreme }, Probe(97, 1) { it.summary.trainingEffectRaw.toLong() },
                Probe(98, 1) { it.summary.vo2Max.toLong() },
            ),
        )
    }

    private class Probe(val offset: Int, val size: Int, val field: (TrainingSession) -> Long)

    /** Writes one distinct value at each probe's offset of an otherwise blank record; exactly that field must pick it up. */
    private fun assertOffsets(blank: ByteArray, probes: List<Probe>) {
        val baseline = parse(blank)
        probes.forEach { probe ->
            // Values inside the plausible ranges, so the probe tests the offset and nothing else.
            val value = when (probe.size) { 1 -> 0x5AL; 2 -> 0xA55AL; else -> 0x0002_3C4DL }
            assertEquals(value, probe.field(parse(blank.with(probe.offset, probe.size, value))), "field at offset ${probe.offset}")
            assertEquals(0L, probe.field(baseline), "baseline at offset ${probe.offset}")
        }
    }

    @Test
    fun `start time is local watch time in the given zone`() {
        val parsed = parse(RecordFixtures.activityRecord(ProtocolSamples.run()))
        assertEquals(SampleSessions.START_LOCAL, parsed.startLocal)
        assertEquals(3600, parsed.utcOffsetSeconds)
        assertEquals("2015-11-14T06:30:00Z", parsed.startInstant.toString())
    }

    @Test
    fun `the end stamp is read on the watch's wall clock, unless only the UTC reading fits the duration`() {
        val run = ProtocolSamples.run()
        val record = RecordFixtures.activityRecord(run)
        val end = run.startEpochSecond + run.summary.durationSeconds
        assertEquals(end, parse(record.with(121, 4, end + 3600)).endEpochSecond, "wall clock: local time read as UTC")
        assertEquals(end, parse(record.with(121, 4, end)).endEpochSecond, "a stamp in true UTC that alone matches start plus duration")
        // A paused workout ends later than start plus duration: the wall-clock reading stands.
        assertEquals(end + 600, parse(record.with(121, 4, end + 600 + 3600)).endEpochSecond)
    }

    @Test
    fun `a missing end stamp becomes null and the end follows from the duration`() {
        val session = ProtocolSamples.run().copy(endEpochSecond = null)
        val parsed = parse(RecordFixtures.activityRecord(session))
        assertNull(parsed.endEpochSecond)
        assertEquals(session.startEpochSecond + session.summary.durationSeconds, parsed.effectiveEndEpochSecond)
    }

    @Test
    fun `an end stamp before the start is left out and named as a gap`() {
        val parsed = parse(RecordFixtures.activityRecord(ProtocolSamples.run()).with(121, 4, 1_000_000))
        assertNull(parsed.endEpochSecond)
        assertTrue(parsed.decodeGaps.single().startsWith("end stamp 1000000"), parsed.decodeGaps.toString())
    }

    @Test
    fun `unknown sport codes are kept`() {
        val parsed = ActivityRecordParser().parse(RecordFixtures.activityRecord(ProtocolSamples.run()), zone)
        assertEquals(1, parsed.sport.idoCode)
        assertEquals(SportKind.UNKNOWN, parsed.sport.kind)
    }

    @Test
    fun `implausible heads stay raw instead of becoming wrong sessions`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run())
        listOf(
            record.with(26, 2, 2010) to "start year 2010",
            record.with(42, 4, 8 * 24 * 3600L) to "duration",
            record.with(54, 1, 0xFA + 3) to "average heart rate 253",
            record.with(56, 1, 5) to "minimum heart rate 5",
            record.with(81, 4, 30L * 24 * 3600) to "zone time",
        ).forEach { (bad, what) ->
            val error = assertFailsWith<RecordFormatException> { parse(bad) }
            assertTrue(what in error.message!!, "${error.message} should name $what")
        }
    }

    @Test
    fun `a version other than 0x20 is decoded by its head size and named as a gap`() {
        val parsed = parse(RecordFixtures.activityRecord(ProtocolSamples.run()).with(25, 1, 0x21))
        assertEquals(0x21, parsed.recordFormat.version)
        assertEquals(listOf("record version 0x21, decoded with the without-sport-plan layout its head size matches"), parsed.decodeGaps)
    }

    @Test
    fun `undocumented head bytes that carry data are named as gaps`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run()).with(98, 2, 0x0201).with(136, 1, 0x7F)
        assertEquals(
            listOf("head bytes 96..102 carry 00 00 01 02 00 00 00 (meaning unknown)", "head bytes 127..136 carry 00 00 00 00 00 00 00 00 00 7f (meaning unknown)"),
            parse(record).decodeGaps,
        )
    }

    @Test
    fun `real-time action items are left undecoded and named`() {
        val parsed = parse(RecordFixtures.realTimeActivityRecord(SampleSessions.yoga(), actions = 2))
        assertEquals(listOf("2 action item(s) not decoded: their layout is not in our sources", "12 byte(s) after the series not decoded"), parsed.decodeGaps)
        assertEquals(SampleSessions.yoga().series.heartRate, parsed.series.heartRate, "the series before them are decoded")
    }

    @Test
    fun `malformed interval phases become a gap, the session is kept`() {
        val run = ProtocolSamples.run()
        val record = RecordFixtures.activityRecord(run)
        // Make the last phase claim one more 5-byte value than the detail holds.
        val lastPhase = record.size - 4 - 5 * run.series.intervals.last().values.size
        val parsed = parse(record.with(lastPhase + 3, 1, run.series.intervals.last().values.size + 1L))
        assertEquals(emptyList(), parsed.series.intervals)
        assertTrue(parsed.decodeGaps.single().startsWith("interval phases not decoded"), parsed.decodeGaps.toString())
        assertEquals(run.series.heartRate, parsed.series.heartRate)
    }

    @Test
    fun `series are read only inside the detail the header announces`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run())
        val error = assertFailsWith<RecordFormatException> { parse(record.with(113, 2, 60_000)) }
        assertTrue("heart rate" in error.message!!, error.message)
    }

    @Test
    fun `a unified sports record is kept raw, never read with a training layout`() {
        // The 0x0D layout's head size, so only the data type tells the record apart.
        val record = RecordFixtures.realTimeActivityRecord(ProtocolSamples.run(), dataType = 0x15)
        val error = assertFailsWith<RecordFormatException> { parse(record) }
        assertEquals("a unified sports record (data type 0x15): its layout is not decoded yet", error.message)
    }

    @Test
    fun `truncated records are rejected with a precise reason`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run())
        listOf(300, 100, record.size - 3).forEach { size ->
            val error = assertFailsWith<RecordFormatException> { parse(record.copyOf(size)) }
            assertTrue("announces" in error.message!! || "needs" in error.message!!, error.message)
        }
    }

    @Test
    fun `a head size without a known layout is rejected`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run()).with(18, 2, 74)
        assertEquals("training head of 74 bytes has no known layout", assertFailsWith<RecordFormatException> { parse(record) }.message)
    }

    @Test
    fun `wrong data type, magic, frame id or date are rejected`() {
        val record = RecordFixtures.activityRecord(ProtocolSamples.run())
        assertFailsWith<RecordFormatException> { parse(record.with(12, 1, 0x05)) }
        assertFailsWith<RecordFormatException> { parse(record.with(0, 1, 0x00)) }
        assertFailsWith<RecordFormatException> { parse(record.with(7, 1, 0x05)) }
        assertFailsWith<RecordFormatException> { parse(record.with(28, 1, 13)) }
    }

    /** A session with a real start date and nothing else, for the offset probes. */
    private fun blankSession() = SampleSessions.yoga().let {
        it.copy(
            sport = it.sport.copy(idoCode = 0, kind = SportKind.UNKNOWN),
            startType = 0,
            endEpochSecond = null,
            summary = it.summary.copy(
                durationSeconds = 0, distanceMeters = 0, steps = 0, calories = 0,
                heartRate = HeartRateStats(0, 0, 0),
                zoneTimes = HeartRateZoneTimes.Zero,
            ),
            series = SessionSeries(),
        )
    }
}
