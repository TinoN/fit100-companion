package app.fit100companion.insights

import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SportKind
import app.fit100companion.model.SportType
import app.fit100companion.model.WatchUnits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionAnalysisTest {
    private val run = SampleSessions.outdoorRun(gpsShiftSeconds = 2, gpsIntervalSeconds = 3)
    private val analysis = SessionAnalysis(run)

    @Test
    fun `a run gets heart rate, pace, cadence and speed curves in display units`() {
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.PACE, ChartKind.CADENCE, ChartKind.SPEED), analysis.charts.map { it.kind })
        val speed = analysis.charts.single { it.kind == ChartKind.SPEED }
        assertEquals(WatchUnits.speedMetersPerSecond(run.series.speed.values[3]) * 3.6, speed.points[3].value, 1e-9)
        assertTrue(analysis.charts.single { it.kind == ChartKind.PACE }.invertedAxis)
    }

    @Test
    fun `missing heart-rate readings are left out and break the line`() {
        val hr = analysis.charts.single { it.kind == ChartKind.HEART_RATE }
        val gapOffset = SampleSessions.HR_GAP_INDEX * 5
        assertTrue(hr.points.none { it.offsetSeconds == gapOffset })
        assertEquals(run.series.heartRate.values.count { it > 0 }, hr.points.size)
        // A single dropped 5 s sample stays within the 10 s gap tolerance, so the line continues.
        assertEquals(1, hr.segments().size)
        val wideGap = SessionAnalysis(run.copy(series = run.series.copy(heartRate = SampledSeries(5, listOf(100, 0, 0, 0, 110, 111)))))
        assertEquals(listOf(1, 2), wideGap.charts.first().segments().map { it.size })
    }

    @Test
    fun `chart statistics ignore missing readings`() {
        val hr = analysis.charts.single { it.kind == ChartKind.HEART_RATE }
        val real = run.series.heartRate.values.filter { it > 0 }
        assertEquals(real.average(), hr.average, 1e-9)
        assertEquals(real.min().toDouble(), hr.min)
        assertEquals(real.max().toDouble(), hr.max)
    }

    @Test
    fun `the pace curve's average is the session's average pace, as in the header`() {
        val pace = analysis.charts.single { it.kind == ChartKind.PACE }
        assertEquals(run.summary.durationSeconds * 1000.0 / run.summary.distanceMeters, pace.average, 1e-9)

        // Without a distance, the readings are averaged over time: 10 s at 300 s/km and 10 s at
        // 600 s/km cover 1/30 + 1/60 km in 20 s, which is 400 s/km, not the plain mean of 450.
        val noDistance = run.copy(
            summary = run.summary.copy(distanceMeters = 0),
            series = run.series.copy(pace = SampledSeries(5, listOf(300, 300, 600, 600))),
        )
        assertEquals(400.0, SessionAnalysis(noDistance).charts.single { it.kind == ChartKind.PACE }.average, 1e-9)
    }

    @Test
    fun `value lookup finds the nearest reading within one interval`() {
        val hr = analysis.charts.single { it.kind == ChartKind.HEART_RATE }
        assertEquals(10, hr.valueAt(12)?.offsetSeconds)
        assertEquals(15, hr.valueAt(13)?.offsetSeconds)
        assertNull(hr.valueAt(100_000))
    }

    @Test
    fun `chart selection maps to the gps point nearest in time`() {
        // GPS starts 2 s after the session at a 3 s interval: offsets 2, 5, 8, 11, ...
        assertEquals(2, analysis.track.first().offsetSeconds)
        assertEquals(run.gpsTrack!!.points[0], analysis.positionAt(0))
        assertEquals(run.gpsTrack!!.points[3], analysis.positionAt(10))
        assertEquals(run.gpsTrack!!.points[1], analysis.positionAt(6))
        assertEquals(run.gpsTrack!!.points.last(), analysis.positionAt(1_000_000))
    }

    @Test
    fun `an indoor session has no track and no position`() {
        val treadmill = SessionAnalysis(SampleSessions.treadmillRun())
        assertTrue(treadmill.track.isEmpty())
        assertNull(treadmill.positionAt(30))
    }

    @Test
    fun `splits come from the watch's km splits with a partial rest`() {
        val rows = analysis.splits
        assertEquals(listOf(1, 2, 3, 4, 5), rows.map { it.number })
        assertEquals(SampleSessions.RUN_KM_SPLITS, rows.take(4).map { it.durationSeconds })
        assertEquals(listOf(360.0, 355.0, 350.0, 345.0), rows.take(4).map { it.paceSecondsPerKm })
        val rest = rows.last()
        assertTrue(rest.isPartial)
        assertEquals(200.0, rest.distanceMeters, 1e-9)
        assertEquals(1530 - 1410, rest.durationSeconds)
        assertEquals(600.0, rest.paceSecondsPerKm!!, 1e-9)
        assertEquals(listOf(4), rows.filter { it.isFastest }.map { it.number })
        assertEquals(1.0, rows[3].relativeSpeed, 1e-9)
        assertEquals(345.0 / 360.0, rows[0].relativeSpeed, 1e-9)
        assertEquals(listOf(0, 360, 715, 1065, 1410), rows.map { it.startOffsetSeconds })
    }

    @Test
    fun `a tiny remainder after the last kilometre gets no row`() {
        val exact = run.copy(summary = run.summary.copy(distanceMeters = 4020, durationSeconds = 1420))
        assertEquals(4, SessionAnalysis(exact).splits.size)
    }

    @Test
    fun `sessions without splits have no split table`() {
        assertTrue(SessionAnalysis(SampleSessions.yoga()).splits.isEmpty())
    }

    @Test
    fun `zone shares add up to one hundred percent`() {
        val zones = analysis.zones
        assertEquals(HeartRateZone.entries, zones.map { it.zone })
        assertEquals(100, zones.sumOf { it.percent })
        assertEquals(listOf(120L, 300, 700, 350, 60), zones.map { it.seconds })
        assertEquals(700.0 / 1530.0, zones[2].fraction, 1e-9)
    }

    @Test
    fun `largest remainder rounding keeps the total at one hundred`() {
        assertEquals(listOf(34, 33, 33), SessionAnalysis.roundedPercents(listOf(1, 1, 1)))
        assertEquals(listOf(0, 0, 100), SessionAnalysis.roundedPercents(listOf(0, 0, 7)))
        assertEquals(listOf(0, 0), SessionAnalysis.roundedPercents(listOf(0, 0)))
        assertEquals(100, SessionAnalysis.roundedPercents(listOf(1, 2, 3, 4, 5)).sum())
    }

    @Test
    fun `no zone time means no zone breakdown`() {
        val noZones = run.copy(summary = run.summary.copy(zoneTimes = HeartRateZoneTimes.Zero))
        assertTrue(SessionAnalysis(noZones).zones.isEmpty())
    }

    @Test
    fun `training effect is read from tenths and classified`() {
        assertEquals(TrainingEffect(3.2, TrainingEffectLevel.IMPROVING), analysis.trainingEffect)
        assertNull(SessionAnalysis(SampleSessions.yoga()).trainingEffect)
        assertEquals(TrainingEffectLevel.NONE, TrainingEffect.of(0.5).level)
        assertEquals(TrainingEffectLevel.MAINTAINING, TrainingEffect.of(2.0).level)
        assertEquals(TrainingEffectLevel.OVERREACHING, TrainingEffect.of(5.0).level)
    }

    @Test
    fun `curves follow the sport`() {
        val ride = SessionAnalysis(run.copy(sport = SportType(9, SportKind.OUTDOOR_CYCLING)))
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.SPEED), ride.charts.map { it.kind })
        assertEquals(listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.AVG_SPEED), ride.keyMetrics)
        val yoga = SessionAnalysis(SampleSessions.yoga())
        assertEquals(listOf(ChartKind.HEART_RATE), yoga.charts.map { it.kind })
        assertEquals(listOf(KeyMetric.DURATION, KeyMetric.CALORIES, KeyMetric.AVG_HEART_RATE), yoga.keyMetrics)
    }

    @Test
    fun `a sport not known yet shows every curve the watch recorded`() {
        val unknownRun = SessionAnalysis(run.copy(sport = SportType(77, SportKind.UNKNOWN)))
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.PACE, ChartKind.CADENCE, ChartKind.SPEED), unknownRun.charts.map { it.kind })
        assertEquals(listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.AVG_PACE), unknownRun.keyMetrics)
        assertTrue(unknownRun.splits.isNotEmpty())
        val unknownIndoor = SessionAnalysis(SampleSessions.yoga().copy(sport = SportType(77, SportKind.UNKNOWN)))
        assertEquals(listOf(ChartKind.HEART_RATE), unknownIndoor.charts.map { it.kind }, "only what was recorded")
        assertEquals(listOf(KeyMetric.DURATION, KeyMetric.CALORIES, KeyMetric.AVG_HEART_RATE), unknownIndoor.keyMetrics)
    }

    @Test
    fun `standing-still pace is not plotted`() {
        val stops = run.copy(series = run.series.copy(pace = SampledSeries(5, listOf(300, 0, 5000, 310))))
        assertEquals(listOf(0, 15), SessionAnalysis(stops).charts.single { it.kind == ChartKind.PACE }.points.map { it.offsetSeconds })
    }

    @Test
    fun `split highlight returns the track of that kilometre`() {
        val second = analysis.splits[1]
        val points = analysis.trackBetween(second.startOffsetSeconds, second.startOffsetSeconds + second.durationSeconds)
        assertFalse(points.isEmpty())
        assertEquals(analysis.positionAt(second.startOffsetSeconds + 1), points.first())
    }
}
