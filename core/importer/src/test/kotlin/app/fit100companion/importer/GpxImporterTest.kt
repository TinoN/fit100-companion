package app.fit100companion.importer

import app.fit100companion.model.HeartRateZoneTimes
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

/** The two committed GPX files are synthetic: made-up coordinates, in the shapes real exports have. */
class GpxImporterTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun readOne(name: String): TrainingSession {
        val result = GpxSamples.open(name).use { GpxImporter.read(it, berlin) }
        return assertIs<GpxReadResult.Sessions>(result).sessions.single()
    }

    private fun readText(xml: String, zone: ZoneId = berlin) = GpxImporter.read(xml.byteInputStream(), zone)

    @Test
    fun `a bare decathlon hub export becomes a run with its route, time and distance`() {
        val run = readOne(GpxSamples.HUB_SHAPE_BARE)
        val start = Instant.parse("2026-03-07T09:15:00Z").epochSecond

        assertEquals(TrainingSession.importedIdFor(start), run.id)
        assertEquals("import-$start", run.id, "the import key: imported, plus the first timed point's UTC second")
        assertEquals(start, run.startEpochSecond)
        assertEquals(3600, run.utcOffsetSeconds, "UTC times are shown in the phone's zone (CET in March)")
        assertEquals(SportKind.OUTDOOR_RUNNING, run.sport.kind, "\"Laufen im Freien\" is a run")
        assertEquals("Laufen im Freien", run.title)
        assertEquals(SessionOrigin.gpx("SportsTrackingData"), run.origin)

        // 300 points two seconds apart, with one gap of four seconds: 600 s.
        assertEquals(600, run.summary.durationSeconds)
        assertEquals(start + 600, run.endEpochSecond)
        // 3 m/s along the made-up loop for 600 s.
        assertEquals(1800.0, run.summary.distanceMeters.toDouble(), 2.0)
        assertEquals(333, run.summary.kmPaceSeconds.avg, "average pace 5:33 /km")

        val track = run.gpsTrack!!
        assertEquals(300, track.points.size)
        assertEquals(2, track.intervalSeconds)
        assertEquals(0, track.offsetOf(0))
        assertEquals(298, track.offsetOf(149))
        assertEquals(302, track.offsetOf(150), "the point after the gap keeps its own time")
        assertEquals(start + 600, track.endEpochSecond)
        assertTrue(track.points.all { it.altitudeMeters != null && it.altitudeMeters!! in 400.0..420.0 }, "elevation is carried")
        assertTrue(run.hasGpsTrack)
    }

    @Test
    fun `the bare export leaves heart rate, cadence, zones and everything else it lacks empty`() {
        val run = readOne(GpxSamples.HUB_SHAPE_BARE)
        val s = run.summary
        assertTrue(run.series.heartRate.isEmpty)
        assertTrue(run.series.cadence.isEmpty)
        assertEquals(0, s.heartRate.avg)
        assertEquals(0, s.heartRate.max)
        assertEquals(0, s.heartRate.min)
        assertEquals(0, s.stepFrequency.avg)
        assertEquals(HeartRateZoneTimes.Zero, s.zoneTimes)
        assertEquals(0, s.calories)
        assertEquals(0, s.steps)
        assertEquals(0, s.strideLengthCm.avg)
        assertEquals(0, s.trainingEffectRaw)
        assertEquals(0, s.vo2Max)
        assertTrue(run.series.kmSplitSeconds.isEmpty(), "the file has no laps, so there are no splits")
        assertTrue(run.series.minuteActivity.isEmpty())
    }

    @Test
    fun `pace and speed are derived every five seconds from the route`() {
        val run = readOne(GpxSamples.HUB_SHAPE_BARE)
        val pace = run.series.pace
        assertEquals(5, pace.intervalSeconds)
        assertEquals(121, pace.values.size, "one value every 5 s from 0 to 600 s")
        // 3 m/s is 333 s/km; GPS chords on the loop are a hair shorter than the arc.
        assertTrue(pace.values.all { it in 330..337 }, "pace ${pace.values}")
        val speeds = run.series.speed.values.map(WatchUnits::speedMetersPerSecond)
        assertTrue(speeds.all { it in 2.97..3.01 }, "speed $speeds")
    }

    @Test
    fun `heart rate and cadence come from the garmin track point extension`() {
        val run = readOne(GpxSamples.WITH_HR_CADENCE)
        val s = run.summary
        assertEquals(SportKind.OUTDOOR_RUNNING, run.sport.kind, "type running")
        assertEquals(SessionOrigin.gpx("Synthetic Test Writer"), run.origin)
        assertEquals(239, s.durationSeconds)
        assertEquals(597.5, s.distanceMeters.toDouble(), 1.5)
        assertEquals(400, s.kmPaceSeconds.avg, "2.5 m/s is 6:40 /km")

        // hr = 120 + second / 5, one point per second.
        assertEquals(120, s.heartRate.min)
        assertEquals(167, s.heartRate.max)
        val hr = run.series.heartRate.values
        assertEquals(48, hr.size)
        assertEquals((0 until 48).map { 120 + it }, hr, "the reading at each 5 s moment")
        assertEquals(144, s.heartRate.avg)

        // gpxtpx:cad 84 counts strides; the model keeps steps per minute, as the watch does.
        assertTrue(run.series.cadence.values.all { it == 168 })
        assertEquals(AvgMaxOf(168, 168), AvgMaxOf(s.stepFrequency.avg, s.stepFrequency.max))

        // Zones depend on the wearer's own limits, which no GPX file carries.
        assertEquals(HeartRateZoneTimes.Zero, s.zoneTimes)
    }

    private data class AvgMaxOf(val avg: Int, val max: Int)

    @Test
    fun `a pause leaves a gap instead of a carried-over reading`() {
        val result = readText(
            gpx(
                segment(0..60 step 5, latStart = 47.0, hr = 130) +
                    // Five minutes later, 600 m further on: a pause, not 2 m/s.
                    segment(360..420 step 5, latStart = 47.0054, hr = 150),
            ),
        )
        val run = assertIs<GpxReadResult.Sessions>(result).sessions.single()
        assertEquals(420, run.summary.durationSeconds)
        val pace = run.series.pace
        assertEquals(0, pace.exactlyAt(200), "no pace while paused")
        assertTrue(pace.exactlyAt(30)!! > 0)
        assertTrue(pace.exactlyAt(390)!! > 0)
        assertEquals(0, run.series.heartRate.exactlyAt(200), "the last reading is not carried into the pause")
        assertEquals(130, run.series.heartRate.exactlyAt(60))
        assertEquals(150, run.series.heartRate.exactlyAt(360))
        // Each stretch moves 0.0005 degrees of latitude (about 56 m); the jump between them is not walked.
        assertEquals(111.0, run.summary.distanceMeters.toDouble(), 2.0)
    }

    @Test
    fun `cycling cadence is kept as revolutions`() {
        val run = assertIs<GpxReadResult.Sessions>(readText(gpx(segment(0..60 step 5, cadence = 88), type = "cycling"))).sessions.single()
        assertEquals(SportKind.OUTDOOR_CYCLING, run.sport.kind)
        assertEquals(88, run.summary.stepFrequency.max)
    }

    @Test
    fun `gpx 1_0, other prefixes, fractional seconds and local offsets are read`() {
        val xml = """
            <?xml version="1.0"?>
            <gpx version="1.0" creator="Old Logger" xmlns="http://www.topografix.com/GPX/1/0" xmlns:ns3="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">
              <name>Morning ride</name>
              <trk><trkseg>
                <trkpt lat="47.0" lon="9.0"><time>2026-06-01T07:00:00.250+02:00</time><extensions><ns3:TrackPointExtension><ns3:hr>101.4</ns3:hr></ns3:TrackPointExtension></extensions></trkpt>
                <trkpt lat="47.0001" lon="9.0"><time>2026-06-01T07:00:10.250+02:00</time></trkpt>
                <trkpt lat="91.0" lon="9.0"><time>2026-06-01T07:00:15+02:00</time></trkpt>
                <trkpt lat="47.0002" lon="9.0"><time>2026-06-01T07:00:20.250+02:00</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val run = assertIs<GpxReadResult.Sessions>(readText(xml, ZoneId.of("UTC"))).sessions.single()
        assertEquals(Instant.parse("2026-06-01T05:00:00Z").epochSecond, run.startEpochSecond)
        assertEquals(7200, run.utcOffsetSeconds, "the file's own offset wins over the phone's zone")
        assertEquals(3, run.gpsTrack!!.points.size, "a point outside the globe is skipped")
        assertEquals(20, run.summary.durationSeconds)
        assertEquals(SportKind.OUTDOOR_CYCLING, run.sport.kind, "named a ride")
        assertEquals("Morning ride", run.title)
        assertEquals(101, run.summary.heartRate.max)
        assertNull(run.gpsTrack!!.points.first().altitudeMeters, "no elevation is invented")
    }

    @Test
    fun `a file without namespaces is read too`() {
        val xml = """<gpx><trk><name>x</name><trkseg>
            <trkpt lat="1.0" lon="2.0"><time>2026-01-01T00:00:00Z</time></trkpt>
            <trkpt lat="1.0001" lon="2.0"><time>2026-01-01T00:00:05Z</time></trkpt>
            </trkseg></trk></gpx>"""
        val run = assertIs<GpxReadResult.Sessions>(readText(xml)).sessions.single()
        assertEquals(SportKind.UNKNOWN, run.sport.kind, "a track that names no sport stays unknown")
        assertNull(run.origin.creator)
    }

    @Test
    fun `each recorded track is its own session, and the same track twice is one`() {
        val one = "<trk><trkseg>${segment(0..30 step 5)}</trkseg></trk>"
        val other = "<trk><trkseg>${segment(0..30 step 5, startTime = "2026-03-09T10:00:00Z")}</trkseg></trk>"
        val xml = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">$one$other$one</gpx>"""
        val sessions = assertIs<GpxReadResult.Sessions>(readText(xml)).sessions
        assertEquals(2, sessions.size)
    }

    @Test
    fun `routes and waypoints without times are not a recording`() {
        val xml = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
            <wpt lat="1" lon="2"><name>Start</name></wpt>
            <rte><rtept lat="1" lon="2"/><rtept lat="1.1" lon="2"/></rte>
            <trk><trkseg><trkpt lat="1" lon="2"/><trkpt lat="1.1" lon="2"/></trkseg></trk>
            </gpx>"""
        assertEquals(GpxReadResult.NoRecording, readText(xml))
    }

    @Test
    fun `other files are not gpx`() {
        assertIs<GpxReadResult.NotGpx>(readText("""<?xml version="1.0"?><TrainingCenterDatabase/>"""))
        assertIs<GpxReadResult.NotGpx>(readText("not xml at all"))
        assertIs<GpxReadResult.NotGpx>(readText(""))
        assertIs<GpxReadResult.NotGpx>(readText("<gpx><trk>"))
    }

    @Test
    fun `external entities are never loaded`() {
        val secret = kotlin.io.path.createTempFile(suffix = ".txt").toFile().apply { writeText("SECRET"); deleteOnExit() }
        val xml = """<?xml version="1.0"?>
            <!DOCTYPE gpx [ <!ENTITY leak SYSTEM "${secret.toURI()}"> ]>
            <gpx><trk><name>&leak;</name><trkseg>
            <trkpt lat="1.0" lon="2.0"><time>2026-01-01T00:00:00Z</time></trkpt>
            <trkpt lat="1.0001" lon="2.0"><time>2026-01-01T00:00:05Z</time></trkpt>
            </trkseg></trk></gpx>"""
        when (val result = readText(xml)) {
            is GpxReadResult.Sessions -> assertTrue(result.sessions.none { it.title?.contains("SECRET") == true })
            else -> assertIs<GpxReadResult.NotGpx>(result)
        }
    }

    @Test
    fun `sports are named from the type or the export's name`() {
        assertEquals(SportKind.OUTDOOR_RUNNING, SportNames.of(null, "Laufen im Freien"))
        assertEquals(SportKind.HIKING, SportNames.of(null, "Wandern"))
        assertEquals(SportKind.OUTDOOR_WALKING, SportNames.of(null, "Nordic Walking"))
        assertEquals(SportKind.OUTDOOR_CYCLING, SportNames.of(null, "Radfahren"))
        assertEquals(SportKind.OUTDOOR_RUNNING, SportNames.of(null, "Course à pied"))
        assertEquals(SportKind.HIKING, SportNames.of("hiking", "Laufen im Freien"), "the type comes first")
        assertEquals(SportKind.OUTDOOR_WALKING, SportNames.of("outdoor_walking", null), "this app's own export type")
        assertEquals(SportKind.UNKNOWN, SportNames.of(null, "Activity"))
        assertEquals(SportKind.UNKNOWN, SportNames.of(null, null))
    }

    /** One track segment: a point every [offsets] step, moving north 0.0005 degrees over the whole of it. */
    private fun segment(
        offsets: IntProgression,
        latStart: Double = 47.0,
        startTime: String = "2026-03-08T08:00:00Z",
        hr: Int? = null,
        cadence: Int? = null,
    ): String {
        val t0 = Instant.parse(startTime)
        val first = offsets.first
        val span = (offsets.last - first).coerceAtLeast(1)
        return offsets.joinToString("") { t ->
            val lat = latStart + 0.0005 * (t - first) / span
            val ext = listOfNotNull(hr?.let { "<gpxtpx:hr>$it</gpxtpx:hr>" }, cadence?.let { "<gpxtpx:cad>$it</gpxtpx:cad>" })
            val extensions = if (ext.isEmpty()) "" else "<extensions><gpxtpx:TrackPointExtension>${ext.joinToString("")}</gpxtpx:TrackPointExtension></extensions>"
            """<trkpt lat="$lat" lon="9.0"><time>${t0.plusSeconds(t.toLong())}</time>$extensions</trkpt>"""
        }
    }

    private fun gpx(points: String, type: String? = null) = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"
        xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1"><trk>${type?.let { "<type>$it</type>" }.orEmpty()}
        <trkseg>$points</trkseg></trk></gpx>"""
}
