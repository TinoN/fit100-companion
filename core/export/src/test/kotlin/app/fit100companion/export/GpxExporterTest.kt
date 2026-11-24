package app.fit100companion.export

import app.fit100companion.export.GpxExporter.Companion.NS_GPX
import app.fit100companion.export.GpxExporter.Companion.NS_TPX
import app.fit100companion.model.SampleSessions
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GpxExporterTest {
    private val run = SampleSessions.outdoorRun()
    private val doc = parseXml(GpxExporter().export(run)).documentElement

    @Test
    fun `root is gpx 1_1 with the garmin track point extension namespace`() {
        assertEquals(NS_GPX, doc.namespaceURI)
        assertEquals("gpx", doc.localName)
        assertEquals("1.1", doc.getAttribute("version"))
        assertEquals("Fit100 Companion", doc.getAttribute("creator"))
        assertEquals(NS_TPX, doc.getAttribute("xmlns:gpxtpx"))
    }

    @Test
    fun `one track point per gps point at start plus index times interval`() {
        val track = run.gpsTrack!!
        val points = doc.descendants(NS_GPX, "trkpt")
        assertEquals(track.points.size, points.size)
        points.forEachIndexed { i, pt ->
            assertEquals(track.points[i].latitude, pt.getAttribute("lat").toDouble(), 1e-7)
            assertEquals(track.points[i].longitude, pt.getAttribute("lon").toDouble(), 1e-7)
            assertEquals(Instant.ofEpochSecond(track.epochSecondOf(i)).toString(), pt.childText(NS_GPX, "time"))
        }
    }

    @Test
    fun `heart rate and cadence come from the sample covering each point`() {
        val track = run.gpsTrack!!
        val shift = (track.startEpochSecond - run.startEpochSecond).toInt()
        doc.descendants(NS_GPX, "trkpt").forEachIndexed { i, pt ->
            val offset = shift + i * track.intervalSeconds
            val hrValue = run.series.heartRate.values[offset / 5]
            val hr = pt.descendants(NS_TPX, "hr").singleOrNull()?.textContent
            assertEquals(if (hrValue == 0) null else hrValue.toString(), hr, "hr at point $i")
            val cad = pt.descendants(NS_TPX, "cad").single().textContent
            assertEquals((run.series.cadence.values[offset / 5] / 2).toString(), cad)
        }
    }

    @Test
    fun `no altitude is invented`() {
        assertTrue(doc.descendants(NS_GPX, "ele").isEmpty())
    }

    @Test
    fun `sessions without gps cannot be exported as gpx`() {
        assertFailsWith<ExportUnavailableException> { GpxExporter().export(SampleSessions.treadmillRun()) }
        val emptyTrack = run.copy(gpsTrack = run.gpsTrack!!.copy(points = emptyList()))
        assertFailsWith<ExportUnavailableException> { GpxExporter().export(emptyTrack) }
    }

    @Test
    fun `metadata names the session and its start time`() {
        val metadata = doc.child(NS_GPX, "metadata")!!
        assertEquals("Outdoor run 2015-11-14 07:30", metadata.childText(NS_GPX, "name"))
        assertEquals(Instant.ofEpochSecond(run.startEpochSecond).toString(), metadata.childText(NS_GPX, "time"))
    }
}
