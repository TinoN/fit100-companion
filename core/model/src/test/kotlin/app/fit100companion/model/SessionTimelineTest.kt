package app.fit100companion.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionTimelineTest {
    private val run = SampleSessions.outdoorRun(gpsShiftSeconds = 2, gpsIntervalSeconds = 3)
    private val timeline = SessionTimeline.build(run)

    @Test
    fun `timeline is the sorted union of series and gps offsets`() {
        val expected = sortedSetOf<Int>().apply {
            run.series.heartRate.values.indices.forEach { add(it * 5) }
            run.gpsTrack!!.points.indices.forEach { add(2 + it * 3) }
        }.toList()
        assertEquals(expected, timeline.map { it.offsetSeconds })
    }

    @Test
    fun `series values sit exactly on their own interval`() {
        val at25 = timeline.single { it.offsetSeconds == 25 }
        assertEquals(run.series.heartRate.values[5], at25.heartRateBpm)
        assertEquals(run.series.pace.values[5], at25.paceSecondsPerKm)
        assertEquals(run.series.cadence.values[5], at25.cadenceSpm)
        assertEquals(WatchUnits.speedMetersPerSecond(run.series.speed.values[5]), at25.speedMetersPerSecond)
    }

    @Test
    fun `gps points are shifted by the track start and spaced by its interval`() {
        val gpsSamples = timeline.filter { it.position != null }
        assertEquals(run.gpsTrack!!.points.size, gpsSamples.size)
        gpsSamples.forEachIndexed { i, sample ->
            assertEquals(2 + i * 3, sample.offsetSeconds)
            assertEquals(run.gpsTrack.points[i], sample.position)
        }
        // Offset 2 has a GPS point but no 5-second series sample: nothing is invented.
        val at2 = timeline.single { it.offsetSeconds == 2 }
        assertNull(at2.heartRateBpm)
        assertNull(at2.cadenceSpm)
    }

    @Test
    fun `a gps track starting before the session gets negative offsets`() {
        val early = run.copy(gpsTrack = run.gpsTrack!!.copy(startEpochSecond = run.startEpochSecond - 6))
        val samples = SessionTimeline.build(early)
        assertEquals(-6, samples.first().offsetSeconds)
        assertEquals(0.0, samples.first().distanceMeters)
    }

    @Test
    fun `zero heart rate is a dropout and becomes null`() {
        val gap = timeline.single { it.offsetSeconds == SampleSessions.HR_GAP_INDEX * 5 }
        assertNull(gap.heartRateBpm)
        assertEquals(run.series.cadence.values[SampleSessions.HR_GAP_INDEX], gap.cadenceSpm)
    }

    @Test
    fun `distance grows monotonically from zero to the minute total`() {
        val distances = timeline.map { it.distanceMeters!! }
        assertEquals(0.0, distances.first())
        assertTrue(distances.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(SampleSessions.RUN_DISTANCE.toDouble(), DistanceProfile.of(run)!!.total, 1e-9)
        val minute = run.series.minuteActivity[0].distanceMeters
        assertEquals(minute / 2.0, DistanceProfile.of(run)!!.at(30), 1e-9)
    }

    @Test
    fun `without minute data distance is integrated from speed`() {
        val noMinutes = run.copy(series = run.series.copy(minuteActivity = emptyList()))
        val profile = DistanceProfile.of(noMinutes)!!
        val expected = run.series.speed.values.take(2).sumOf { WatchUnits.speedMetersPerSecond(it) * 5 }
        assertEquals(expected, profile.at(10), 1e-9)
    }

    @Test
    fun `heart rate only session has no distance`() {
        val yoga = SessionTimeline.build(SampleSessions.yoga())
        assertEquals(SampleSessions.yoga().series.heartRate.values.size, yoga.size)
        assertTrue(yoga.all { it.distanceMeters == null && it.position == null && it.heartRateBpm != null })
    }
}
