package app.fit100companion.export

import app.fit100companion.export.TcxExporter.Companion.NS_ACTIVITY_EXT
import app.fit100companion.export.TcxExporter.Companion.NS_TCX
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionTimeline
import app.fit100companion.model.TrainingSession
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TcxExporterTest {
    private val run = SampleSessions.outdoorRun()

    private fun activity(session: TrainingSession) =
        parseXml(TcxExporter().export(session)).documentElement.descendants(NS_TCX, "Activity").single()

    @Test
    fun `activity has sport, id and one lap per km split plus remainder`() {
        val activity = activity(run)
        assertEquals("Running", activity.getAttribute("Sport"))
        assertEquals(Instant.ofEpochSecond(run.startEpochSecond).toString(), activity.childText(NS_TCX, "Id"))
        val laps = activity.children(NS_TCX, "Lap")
        assertEquals(5, laps.size)
        SampleSessions.RUN_KM_SPLITS.forEachIndexed { i, split ->
            assertEquals(split.toString(), laps[i].childText(NS_TCX, "TotalTimeSeconds"))
            assertEquals("1000", laps[i].childText(NS_TCX, "DistanceMeters"))
            assertEquals("Distance", laps[i].childText(NS_TCX, "TriggerMethod"))
            assertNotNull(laps[i].child(NS_TCX, "AverageHeartRateBpm"))
            assertNotNull(laps[i].child(NS_TCX, "MaximumHeartRateBpm"))
        }
        assertEquals("Manual", laps.last().childText(NS_TCX, "TriggerMethod"))
        assertEquals("200", laps.last().childText(NS_TCX, "DistanceMeters"))
    }

    @Test
    fun `lap calories add up to the session total`() {
        val laps = activity(run).children(NS_TCX, "Lap")
        assertEquals(run.summary.calories, laps.sumOf { it.childText(NS_TCX, "Calories")!!.toLong() })
    }

    @Test
    fun `lap extensions carry average speed, run cadence and steps`() {
        val lap = activity(run).children(NS_TCX, "Lap").first()
        val lx = lap.descendants(NS_ACTIVITY_EXT, "LX").single()
        assertNotNull(lx.childText(NS_ACTIVITY_EXT, "AvgSpeed"))
        assertNotNull(lx.childText(NS_ACTIVITY_EXT, "AvgRunCadence"))
        assertNotNull(lx.childText(NS_ACTIVITY_EXT, "MaxRunCadence"))
        assertEquals((6 * 165).toString(), lx.childText(NS_ACTIVITY_EXT, "Steps"), "first 360 s = 6 minutes of 165 steps")
    }

    @Test
    fun `every timeline sample becomes a trackpoint with its streams`() {
        val timeline = SessionTimeline.build(run)
        val points = activity(run).descendants(NS_TCX, "Trackpoint")
        assertEquals(timeline.size, points.size)
        timeline.zip(points).forEach { (sample, point) ->
            assertEquals(Instant.ofEpochSecond(run.startEpochSecond + sample.offsetSeconds).toString(), point.childText(NS_TCX, "Time"))
            val hr = point.child(NS_TCX, "HeartRateBpm")?.childText(NS_TCX, "Value")
            assertEquals(sample.heartRateBpm?.toString(), hr)
            val position = point.child(NS_TCX, "Position")
            if (sample.position == null) {
                assertNull(position)
            } else {
                assertEquals(sample.position!!.latitude, position!!.childText(NS_TCX, "LatitudeDegrees")!!.toDouble(), 1e-7)
                assertEquals(sample.position!!.longitude, position.childText(NS_TCX, "LongitudeDegrees")!!.toDouble(), 1e-7)
            }
            assertEquals(sample.distanceMeters!!, point.childText(NS_TCX, "DistanceMeters")!!.toDouble(), 0.006)
            val tpx = point.descendants(NS_ACTIVITY_EXT, "TPX").singleOrNull()
            assertEquals(sample.cadenceSpm?.let { (it / 2).toString() }, tpx?.childText(NS_ACTIVITY_EXT, "RunCadence"))
            val speed = tpx?.childText(NS_ACTIVITY_EXT, "Speed")?.toDouble()
            if (sample.speedMetersPerSecond == null) assertNull(speed) else assertEquals(sample.speedMetersPerSecond!!, speed!!, 0.0006)
        }
    }

    @Test
    fun `trackpoints are in chronological order and inside their lap`() {
        val laps = activity(run).children(NS_TCX, "Lap")
        var previous = Instant.MIN
        laps.forEach { lap ->
            val lapStart = Instant.parse(lap.getAttribute("StartTime"))
            lap.descendants(NS_TCX, "Trackpoint").forEach {
                val t = Instant.parse(it.childText(NS_TCX, "Time"))
                assertTrue(t > previous)
                assertTrue(t >= lapStart)
                previous = t
            }
        }
    }

    @Test
    fun `notes keep summary values tcx has no element for`() {
        val notes = activity(run).childText(NS_TCX, "Notes")!!
        assertTrue("Steps: 4207" in notes)
        assertTrue("VO2max: 47" in notes)
        assertTrue("Training effect: 3.2" in notes)
        assertTrue("Min heart rate: 96 bpm" in notes)
        assertTrue("aerobic 700" in notes)
    }

    @Test
    fun `indoor session has trackpoints without positions`() {
        val treadmill = SampleSessions.treadmillRun()
        val activity = activity(treadmill)
        val points = activity.descendants(NS_TCX, "Trackpoint")
        assertEquals(treadmill.series.heartRate.values.size, points.size)
        assertTrue(points.none { it.child(NS_TCX, "Position") != null })
        assertTrue(points.all { it.child(NS_TCX, "HeartRateBpm") != null })
    }

    @Test
    fun `non running sports use Other and cycling uses Biking`() {
        assertEquals("Other", activity(SampleSessions.yoga()).getAttribute("Sport"))
        val ride = run.copy(sport = run.sport.copy(kind = app.fit100companion.model.SportKind.OUTDOOR_CYCLING))
        val rideActivity = activity(ride)
        assertEquals("Biking", rideActivity.getAttribute("Sport"))
        val point = rideActivity.descendants(NS_TCX, "Trackpoint").first()
        assertNotNull(point.childText(NS_TCX, "Cadence"), "cycling cadence uses the plain element")
    }

    @Test
    fun `user titles are escaped`() {
        val titled = run.copy(title = "Hills & <intervals> \"fast\"")
        val notes = activity(titled).childText(NS_TCX, "Notes")!!
        assertTrue(notes.startsWith("Hills & <intervals> \"fast\""))
    }
}
