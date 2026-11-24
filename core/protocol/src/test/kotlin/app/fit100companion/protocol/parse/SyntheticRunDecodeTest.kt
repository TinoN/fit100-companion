package app.fit100companion.protocol.parse

import app.fit100companion.model.AvgFastest
import app.fit100companion.model.AvgMax
import app.fit100companion.model.GpsPoint
import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SessionSummary
import app.fit100companion.model.SportKind
import app.fit100companion.model.toOverview
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.sync.KeptRecordReplay
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The synthetic workout and track ([SyntheticRun]) through the real decoders. */
class SyntheticRunDecodeTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val session = ActivityRecordParser().parse(SyntheticRun.training, berlin)
    private val track = GpsRecordParser().parse(SyntheticRun.gps, berlin)

    @Test
    fun `the training answer decodes into the session summary the bytes carry, with nothing left undecoded`() {
        assertEquals("session-1447609989", session.id)
        assertEquals(LocalDateTime.of(2015, 11, 15, 18, 53, 9), session.startLocal)
        assertEquals(3600, session.utcOffsetSeconds)
        // The end stamp is the watch's wall clock: 19:02:47 local, one second after start plus duration.
        assertEquals(session.startEpochSecond + 578, session.endEpochSecond)
        assertEquals(0x30, session.sport.idoCode)
        assertEquals(SportKind.OUTDOOR_RUNNING, session.sport.kind, "IDO's code 48 is outdoor running")
        assertEquals(2, session.startType)
        assertEquals(false, session.connectedToApp)
        assertEquals(
            SessionSummary(
                durationSeconds = 577,
                distanceMeters = 812,
                steps = 1094,
                calories = 38,
                heartRate = HeartRateStats(avg = 121, max = 133, min = 82),
                heartRateIntervalRaw = 5,
                stepFrequency = AvgMax(114, 121),
                strideLengthCm = AvgMax(0, 0),
                speedRaw = AvgMax(0, 0),
                kmPaceSeconds = AvgFastest(711, 632),
                paceSpeedRaw = AvgFastest(0, 0),
                zoneTimes = HeartRateZoneTimes(341, 236, 0, 0, 0),
                trainingEffectRaw = 0,
                vo2Max = 0,
            ),
            session.summary,
        )
        assertEquals(RecordFormat(0x04, 0x20), session.recordFormat)
        assertEquals(emptyList(), session.decodeGaps)
    }

    @Test
    fun `the detail holds 116 heart-rate and 116 pace readings, and no series the bytes do not carry`() {
        val series = session.series
        assertEquals(116, series.heartRate.values.size)
        assertEquals(listOf(82, 86, 90, 92), series.heartRate.values.take(4))
        assertEquals(131, series.heartRate.values.last())
        assertTrue(series.heartRate.values.all { it in 82..133 }, "every reading inside the head's min and max")
        assertEquals(116, series.pace.values.size)
        assertEquals(listOf(690, 698, 705, 729), series.pace.values.take(4))
        assertEquals(742, series.pace.values.last())
        assertEquals(632, series.pace.values.min(), "the fastest reading is the head's fastest pace")
        // 116 readings 5 s apart span the 577 s session: the last one is taken 575 s in.
        assertEquals(575, series.heartRate.offsetOf(115))
        assertTrue(series.heartRate.offsetOf(115) <= session.summary.durationSeconds)
        listOf(series.cadence.values, series.speed.values, series.minuteActivity, series.kmSplitSeconds, series.mileSplitSeconds, series.intervals)
            .forEach { assertTrue(it.isEmpty()) }
    }

    @Test
    fun `the gps answer decodes into a closed loop as long as the watch's distance`() {
        assertEquals(session.startEpochSecond, track.startEpochSecond)
        assertEquals(2, track.intervalSeconds)
        assertEquals(290, track.points.size, "290 points 2 s apart: the 580 s of the session")
        // 47° 00.4321' N, 9° 00.8765' E, in ten-thousandths of an arc minute.
        assertEquals(GpsPoint(28_204_321 / 600_000.0, 5_408_765 / 600_000.0, 1), track.points.first())
        assertTrue(track.points.drop(1).all { it.itemType == 2 }, "one absolute point, then offsets")
        val steps = track.points.zipWithNext { a, b -> meters(a, b) }
        assertTrue(steps.all { it < 5.0 }, "walking pace: no jump between points, longest ${steps.max()} m")
        val length = steps.sum()
        assertTrue(length in 780.0..840.0, "track length $length m against the watch's 812 m")
        assertTrue(meters(track.points.first(), track.points.last()) < 10.0, "the loop ends where it began")
    }

    @Test
    fun `workout and track join into one listable session with its map`() {
        val run = SessionAssembler.attach(listOf(session), listOf(track)).sessions.single()
        assertEquals(track, run.gpsTrack)
        val row = run.toOverview()
        assertEquals("session-1447609989", row.id)
        assertEquals(LocalDateTime.of(2015, 11, 15, 18, 53, 9), row.startLocal)
        assertEquals(577, row.durationSeconds)
        assertEquals(812, row.distanceMeters)
        assertTrue(row.hasGps)
    }

    @Test
    fun `the kept records restore the session under its own id, whatever zone the phone is in now`() {
        val kept = listOf(
            RawWatchRecord(RawRecordKind.ACTIVITY, SyntheticRun.TRAINING_RECEIVED_AT, SyntheticRun.training),
            RawWatchRecord(RawRecordKind.GPS, SyntheticRun.GPS_RECEIVED_AT, SyntheticRun.gps),
        )
        val london = KeptRecordReplay(ZoneId.of("Europe/London"))
        // Read in another zone, the same bytes would stand for another instant.
        assertEquals("session-1447613589", london.replay(kept).sessions.single().session.id)

        val restored = assertNotNull(london.restore("session-1447609989", kept))
        assertEquals("session-1447609989", restored.session.id)
        assertEquals(3600, restored.session.utcOffsetSeconds)
        assertEquals(session.summary, restored.session.summary)
        assertEquals(290, restored.session.gpsTrack?.points?.size)
        assertEquals(kept, restored.raw)
    }

    private fun meters(a: GpsPoint, b: GpsPoint): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * 6_371_000.0 * asin(sqrt(h))
    }
}
