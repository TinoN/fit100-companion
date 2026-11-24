package app.fit100companion.importer

import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionLaps
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The two committed TCX files are synthetic: made-up coordinates, in the shapes Garmin exports have. */
class TcxImporterTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun readOne(name: String): TrainingSession {
        val result = TcxSamples.open(name).use { TcxImporter.read(it, berlin) }
        return assertIs<TcxReadResult.Sessions>(result).sessions.single()
    }

    private fun readText(xml: String) = TcxImporter.read(xml.byteInputStream(), berlin)

    @Test
    fun `a tcx with heart rate, cadence and laps carries all three and the summary its laps state`() {
        val run = readOne(TcxSamples.WITH_HR_CADENCE_LAPS)
        val start = Instant.parse("2026-04-12T07:30:00Z").epochSecond
        val s = run.summary

        assertEquals(TrainingSession.importedIdFor(start), run.id)
        assertEquals(start, run.startEpochSecond)
        assertEquals(7200, run.utcOffsetSeconds, "UTC times are shown in the phone's zone (CEST in April)")
        assertEquals(SportKind.OUTDOOR_RUNNING, run.sport.kind)
        assertEquals(SessionOrigin.tcx("Synthetic Watch"), run.origin, "the recording device names the origin")
        assertNull(run.title, "TCX has no activity name")

        // The laps' own totals: 3 x 400 s of timer time, 3 x 1000 m, 3 x 70 kcal; the pause is not moving time.
        assertEquals(1200, s.durationSeconds)
        assertEquals(start + 1260, run.endEpochSecond, "the session spans the pause")
        assertEquals(3000, s.distanceMeters, "the device's distance, not the GPS track's 2 % shorter one")
        assertEquals(210, s.calories)
        assertEquals(400, s.kmPaceSeconds.avg, "6:40 /km")
        assertEquals(2.5, WatchUnits.speedMetersPerSecond(s.speedRaw.avg), 0.01)
        assertEquals(2.8, WatchUnits.speedMetersPerSecond(s.speedRaw.max), 0.01)

        // Heart rate: averages of the laps weighted by their time, the highest lap maximum, the lowest reading.
        assertEquals(160, s.heartRate.avg)
        assertEquals(190, s.heartRate.max)
        assertEquals(130, s.heartRate.min)
        // RunCadence counts strides; the model keeps steps per minute, as the watch does.
        assertEquals(172, s.stepFrequency.avg)
        assertEquals(188, s.stepFrequency.max)
        assertEquals(HeartRateZoneTimes.Zero, s.zoneTimes, "zones need the wearer's limits, which TCX lacks")
        assertEquals(0, s.steps)
        assertTrue(run.series.kmSplitSeconds.isEmpty(), "the device's laps are kept as they are, not turned into km splits")
    }

    @Test
    fun `the device's laps are kept with what each states, the second spanning the pause`() {
        val laps = readOne(TcxSamples.WITH_HR_CADENCE_LAPS).series.laps
        assertEquals(listOf(0, 400, 860), laps.map { it.startOffsetSeconds })
        assertEquals(listOf(400, 460, 400), laps.map { it.elapsedSeconds })
        assertEquals(listOf(400, 400, 400), laps.map { it.timerSeconds })
        assertEquals(listOf(1000.0, 1000.0, 1000.0), laps.map { it.distanceMeters })
        assertEquals(listOf(LapTrigger.DISTANCE, LapTrigger.DISTANCE, LapTrigger.MANUAL), laps.map { it.trigger })
        assertEquals(listOf(140, 160, 180), laps.map { it.avgHeartRateBpm })
        assertEquals(listOf(149, 169, 190), laps.map { it.maxHeartRateBpm })
        assertEquals(listOf(168, 172, 176), laps.map { it.avgCadence })
        assertEquals(listOf(180, 184, 188), laps.map { it.maxCadence })
        assertEquals(listOf(70, 70, 70), laps.map { it.calories })
    }

    @Test
    fun `track points give the route, heart rate, cadence and the device's speed every five seconds`() {
        val run = readOne(TcxSamples.WITH_HR_CADENCE_LAPS)
        val track = run.gpsTrack!!
        assertEquals(602, track.points.size, "every track point of all three laps and both tracks of the second")
        assertEquals(2, track.intervalSeconds)
        assertEquals(600, track.offsetOf(300))
        assertEquals(660, track.offsetOf(301), "the first point after the pause keeps its own time")
        assertTrue(track.points.all { it.altitudeMeters != null }, "altitude is carried")

        val hr = run.series.heartRate
        assertEquals(5, hr.intervalSeconds)
        assertEquals(253, hr.values.size, "one value every 5 s from 0 to 1260 s")
        assertEquals(130, hr.exactlyAt(0))
        assertEquals(160, hr.exactlyAt(600))
        assertEquals(0, hr.exactlyAt(630), "no reading carried into the pause")
        assertEquals(190, hr.exactlyAt(1260))
        assertEquals(168, run.series.cadence.exactlyAt(100))
        assertEquals(176, run.series.cadence.exactlyAt(1000))
        assertEquals(400, run.series.pace.exactlyAt(100), "the device's 2.5 m/s")
        assertEquals(0, run.series.pace.exactlyAt(630), "standing still in the pause")
    }

    @Test
    fun `a bare tcx derives its time, distance and pace from the route and leaves the rest empty`() {
        val ride = readOne(TcxSamples.BARE)
        val start = Instant.parse("2026-04-18T16:00:00Z").epochSecond
        val s = ride.summary
        assertEquals(TrainingSession.importedIdFor(start), ride.id)
        assertEquals(SportKind.OUTDOOR_CYCLING, ride.sport.kind, "Sport=\"Biking\"")
        assertEquals(SessionOrigin.tcx(null), ride.origin)
        assertEquals(600, s.durationSeconds)
        assertEquals(3600.0, s.distanceMeters.toDouble(), 2.0)
        assertEquals(121, ride.gpsTrack!!.points.size)
        assertTrue(ride.series.speed.values.all { WatchUnits.speedMetersPerSecond(it) in 5.95..6.05 })
        assertTrue(ride.series.heartRate.isEmpty)
        assertTrue(ride.series.cadence.isEmpty)
        assertEquals(0, s.heartRate.avg)
        assertEquals(0, s.heartRate.max)
        assertEquals(0, s.stepFrequency.avg)
        assertEquals(0, s.calories)
        assertTrue(ride.series.laps.isEmpty(), "one lap stating nothing is the whole ride, not a lap")
        assertEquals(1, SessionLaps.of(ride).size)
    }

    @Test
    fun `a lap without track points still gives a session from what the lap states`() {
        val result = readText(
            """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Activities>
            <Activity Sport="Running"><Id>2026-02-01T10:00:00Z</Id>
              <Lap StartTime="2026-02-01T10:00:00Z"><TotalTimeSeconds>1800</TotalTimeSeconds><DistanceMeters>5000</DistanceMeters>
                <Calories>350</Calories><AverageHeartRateBpm><Value>150</Value></AverageHeartRateBpm><TriggerMethod>Manual</TriggerMethod></Lap>
            </Activity></Activities></TrainingCenterDatabase>""",
        )
        val run = assertIs<TcxReadResult.Sessions>(result).sessions.single()
        assertEquals(Instant.parse("2026-02-01T10:00:00Z").epochSecond, run.startEpochSecond)
        assertEquals(1800, run.summary.durationSeconds)
        assertEquals(5000, run.summary.distanceMeters)
        assertEquals(350, run.summary.calories)
        assertEquals(150, run.summary.heartRate.avg)
        assertNull(run.gpsTrack)
        assertTrue(run.series.heartRate.isEmpty)
    }

    @Test
    fun `each activity is a session, and points without a fix keep their readings`() {
        fun activity(start: String) = """<Activity Sport="Other"><Id>$start</Id><Lap StartTime="$start"><Track>
            <Trackpoint><Time>$start</Time><HeartRateBpm><Value>100</Value></HeartRateBpm><DistanceMeters>0</DistanceMeters></Trackpoint>
            <Trackpoint><Time>${Instant.parse(start).plusSeconds(10)}</Time><HeartRateBpm><Value>110</Value></HeartRateBpm><DistanceMeters>30</DistanceMeters></Trackpoint>
            </Track></Lap></Activity>"""
        val result = readText(
            """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Activities>
            ${activity("2026-02-02T10:00:00Z")}${activity("2026-02-03T10:00:00Z")}${activity("2026-02-02T10:00:00Z")}
            </Activities></TrainingCenterDatabase>""",
        )
        val sessions = assertIs<TcxReadResult.Sessions>(result).sessions
        assertEquals(2, sessions.size, "the same activity twice is one")
        val first = sessions.first()
        assertEquals(SportKind.UNKNOWN, first.sport.kind, "Sport=\"Other\"")
        assertNull(first.gpsTrack, "no positions, no route")
        assertEquals(30, first.summary.distanceMeters, "the device's distance without any GPS")
        assertEquals(110, first.summary.heartRate.max)
    }

    @Test
    fun `courses and workouts are not a recording, and other files are not tcx`() {
        val course = """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Courses><Course><Name>Loop</Name>
            <Track><Trackpoint><Time>2026-01-01T00:00:00Z</Time><Position><LatitudeDegrees>1</LatitudeDegrees><LongitudeDegrees>2</LongitudeDegrees></Position></Trackpoint></Track>
            </Course></Courses></TrainingCenterDatabase>"""
        assertEquals(TcxReadResult.NoRecording, readText(course))
        assertIs<TcxReadResult.NotTcx>(readText("""<gpx/>"""))
        assertIs<TcxReadResult.NotTcx>(readText("not xml"))
        assertIs<TcxReadResult.NotTcx>(readText("""<TrainingCenterDatabase><Activities><Activity>"""))
    }
}
