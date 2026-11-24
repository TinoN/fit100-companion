package app.fit100companion.export

import app.fit100companion.export.GpxExporter.Companion.NS_GPX
import app.fit100companion.export.fit.FitExporter
import app.fit100companion.export.fit.GarminFitReader
import app.fit100companion.importer.FitImporter
import app.fit100companion.importer.FitReadResult
import app.fit100companion.importer.GpxImporter
import app.fit100companion.importer.GpxReadResult
import app.fit100companion.importer.TcxImporter
import app.fit100companion.importer.TcxReadResult
import app.fit100companion.importer.TcxSamples
import app.fit100companion.model.LapTrigger
import app.fit100companion.model.TrainingSession
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A session imported from a file exports in every format, with its own point times, elevation and laps. */
class ImportedSessionExportTest {
    private val tcxNs = "http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"

    // Made-up points, unevenly spaced (1 s, 3 s, 2 s, 4 s), with heart rate on some of them.
    private val gpx = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1" creator="Test"
        xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1"><trk><name>Laufen im Freien</name><trkseg>
        <trkpt lat="47.00000" lon="9.0"><ele>500.0</ele><time>2026-03-08T08:00:00Z</time><extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>130</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions></trkpt>
        <trkpt lat="47.00003" lon="9.0"><ele>500.5</ele><time>2026-03-08T08:00:01Z</time></trkpt>
        <trkpt lat="47.00010" lon="9.0"><ele>501.0</ele><time>2026-03-08T08:00:04Z</time></trkpt>
        <trkpt lat="47.00015" lon="9.0"><ele>501.5</ele><time>2026-03-08T08:00:06Z</time><extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>140</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions></trkpt>
        <trkpt lat="47.00025" lon="9.0"><ele>502.0</ele><time>2026-03-08T08:00:10Z</time></trkpt>
        </trkseg></trk></gpx>"""

    private val session: TrainingSession = assertIs<GpxReadResult.Sessions>(GpxImporter.read(gpx.byteInputStream(), ZoneOffset.UTC)).sessions.single()

    @Test
    fun `gpx export keeps each point's own time and elevation and imports back the same`() {
        val bytes = GpxExporter().export(session)
        val points = parseXml(bytes).documentElement.descendants(NS_GPX, "trkpt")
        val times = points.map { Instant.parse(it.childText(NS_GPX, "time")).epochSecond - session.startEpochSecond }
        assertEquals(listOf(0L, 1, 4, 6, 10), times)
        assertEquals(listOf(500.0, 500.5, 501.0, 501.5, 502.0), points.map { it.childText(NS_GPX, "ele")!!.toDouble() })

        val again = assertIs<GpxReadResult.Sessions>(GpxImporter.read(bytes.inputStream(), ZoneOffset.UTC)).sessions.single()
        assertEquals(session.id, again.id, "re-importing an exported run finds the same run")
        assertEquals(session.gpsTrack, again.gpsTrack)
        assertEquals(session.summary.distanceMeters, again.summary.distanceMeters)
        assertEquals(session.sport, again.sport)
    }

    @Test
    fun `tcx and fit exports of an imported run import back as the same run`() {
        val tcx = assertIs<TcxReadResult.Sessions>(TcxImporter.read(TcxExporter().export(session).inputStream(), ZoneOffset.UTC)).sessions.single()
        assertEquals(session.id, tcx.id, "one key for every format")
        assertEquals(session.summary.durationSeconds, tcx.summary.durationSeconds)

        // The FIT export carries developer fields, which the import passes over.
        val fit = assertIs<FitReadResult.Sessions>(FitImporter.read(FitExporter().export(session), ZoneOffset.UTC)).sessions.single()
        assertEquals(session.id, fit.id, "one key for every format")
        assertEquals(session.summary.distanceMeters, fit.summary.distanceMeters)
        session.gpsTrack!!.points.zip(fit.gpsTrack!!.points).forEach { (a, b) -> assertEquals(a.latitude, b.latitude, 1e-6, "FIT keeps positions to a centimetre") }
    }

    @Test
    fun `laps a file recorded export as they were and come back the same`() {
        val run = assertIs<TcxReadResult.Sessions>(TcxImporter.read(TcxSamples.open(TcxSamples.WITH_HR_CADENCE_LAPS), ZoneOffset.UTC)).sessions.single()

        val fitBytes = FitExporter().export(run)
        val fit = GarminFitReader(fitBytes)
        assertTrue(fit.isIntact())
        assertEquals(listOf(400f, 460f, 400f), fit.laps.map { it.totalElapsedTime })
        assertEquals(listOf(400f, 400f, 400f), fit.laps.map { it.totalTimerTime })
        assertEquals(listOf(70, 70, 70), fit.laps.map { it.totalCalories })
        assertEquals(listOf(com.garmin.fit.LapTrigger.DISTANCE, com.garmin.fit.LapTrigger.DISTANCE, com.garmin.fit.LapTrigger.MANUAL), fit.laps.map { it.lapTrigger })
        assertEquals(1260f, fit.sessions.single().totalElapsedTime, "elapsed time includes the pause")
        assertEquals(1200f, fit.sessions.single().totalTimerTime)

        val back = assertIs<FitReadResult.Sessions>(FitImporter.read(fitBytes, ZoneOffset.UTC)).sessions.single()
        assertEquals(run.id, back.id)
        assertEquals(run.series.laps.map { listOf(it.startOffsetSeconds, it.elapsedSeconds, it.timerSeconds, it.calories) }, back.series.laps.map { listOf(it.startOffsetSeconds, it.elapsedSeconds, it.timerSeconds, it.calories) })
        assertEquals(listOf(LapTrigger.DISTANCE, LapTrigger.DISTANCE, LapTrigger.MANUAL), back.series.laps.map { it.trigger })

        val tcx = parseXml(TcxExporter().export(run)).documentElement
        val laps = tcx.descendants(tcxNs, "Lap")
        assertEquals(listOf("Distance", "Distance", "Manual"), laps.map { it.childText(tcxNs, "TriggerMethod") })
        assertEquals(listOf("70", "70", "70"), laps.map { it.childText(tcxNs, "Calories") })
    }

    @Test
    fun `tcx export carries the elevation of each position`() {
        val doc = parseXml(TcxExporter().export(session)).documentElement
        val altitudes = doc.descendants(tcxNs, "Trackpoint").mapNotNull { it.childText(tcxNs, "AltitudeMeters")?.toDouble() }
        assertEquals(listOf(500.0, 500.5, 501.0, 501.5, 502.0), altitudes)
    }

    @Test
    fun `fit export is intact, has the elevation and claims no watch sport code or steps`() {
        val fit = GarminFitReader(FitExporter().export(session))
        assertTrue(fit.isIntact())
        val positioned = fit.records.filter { it.positionLat != null }
        assertEquals(5, positioned.size)
        assertEquals(500.0, positioned.first().altitude!!.toDouble(), 0.2)
        assertEquals(502.0, positioned.last().altitude!!.toDouble(), 0.2)
        val developer = fit.developerValues(fit.sessions.single())
        assertNull(developer["watch_sport_code"])
        assertNull(developer["total_steps"])
        assertNotNull(fit.sessions.single().totalDistance)
    }
}
