package app.fit100companion.importer

import app.fit100companion.model.SessionOrigin
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ActivityFileImporterTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun read(bytes: ByteArray) = ActivityFileImporter.read(bytes.inputStream(), berlin)

    @Test
    fun `each format is told by its content, whatever the file is called`() {
        val gpx = assertIs<ActivityReadResult.Sessions>(read(GpxSamples.bytes(GpxSamples.WITH_HR_CADENCE)))
        assertEquals(ImportFormat.GPX, gpx.format)
        assertEquals(SessionOrigin.Kind.GPX_IMPORT, gpx.sessions.single().origin.kind)

        val tcx = assertIs<ActivityReadResult.Sessions>(read(TcxSamples.bytes(TcxSamples.WITH_HR_CADENCE_LAPS)))
        assertEquals(ImportFormat.TCX, tcx.format)
        assertEquals(SessionOrigin.Kind.TCX_IMPORT, tcx.sessions.single().origin.kind)

        val fit = assertIs<ActivityReadResult.Sessions>(read(FitSamples.withHrCadenceLaps()))
        assertEquals(ImportFormat.FIT, fit.format)
        assertEquals(SessionOrigin.Kind.FIT_IMPORT, fit.sessions.single().origin.kind)
    }

    @Test
    fun `gzip-compressed files, as bulk exports hold them, are unpacked on the way`() {
        listOf(
            ImportFormat.GPX to GpxSamples.bytes(GpxSamples.HUB_SHAPE_BARE),
            ImportFormat.TCX to TcxSamples.bytes(TcxSamples.BARE),
            ImportFormat.FIT to FitSamples.bare(),
        ).forEach { (format, bytes) ->
            val plain = assertIs<ActivityReadResult.Sessions>(read(bytes))
            val packed = assertIs<ActivityReadResult.Sessions>(read(gzip(bytes)))
            assertEquals(format, packed.format)
            assertEquals(plain.sessions, packed.sessions)
        }
    }

    @Test
    fun `a file with a byte order mark and a long preamble is still told apart`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val comment = "<!-- ${"x".repeat(5000)} -->\n".encodeToByteArray()
        val tcx = TcxSamples.bytes(TcxSamples.BARE).decodeToString().replaceFirst("?>", "?>\n${comment.decodeToString()}").encodeToByteArray()
        assertEquals(ImportFormat.TCX, assertIs<ActivityReadResult.Sessions>(read(bom + tcx)).format)
    }

    @Test
    fun `what is not an activity file, or not a recording, or damaged, says which`() {
        assertIs<ActivityReadResult.Unsupported>(read("shopping list".encodeToByteArray()))
        assertIs<ActivityReadResult.Unsupported>(read(ByteArray(0)))
        assertIs<ActivityReadResult.Unsupported>(read("""<?xml version="1.0"?><kml><Document/></kml>""".encodeToByteArray()))
        assertIs<ActivityReadResult.Unsupported>(read(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)))

        val route = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"><rte><rtept lat="1" lon="2"/></rte></gpx>"""
        assertEquals(ActivityReadResult.NoRecording(ImportFormat.GPX), read(route.encodeToByteArray()))
        val course = """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Courses/></TrainingCenterDatabase>"""
        assertEquals(ActivityReadResult.NoRecording(ImportFormat.TCX), read(course.encodeToByteArray()))

        val cutGpx = GpxSamples.bytes(GpxSamples.HUB_SHAPE_BARE).let { it.copyOf(it.size / 2) }
        assertEquals(ImportFormat.GPX, assertIs<ActivityReadResult.Damaged>(read(cutGpx)).format)
        val cutTcx = TcxSamples.bytes(TcxSamples.WITH_HR_CADENCE_LAPS).let { it.copyOf(it.size / 2) }
        assertEquals(ImportFormat.TCX, assertIs<ActivityReadResult.Damaged>(read(cutTcx)).format)
        val cutFit = FitSamples.withHrCadenceLaps().let { it.copyOf(it.size / 2) }
        assertEquals(ImportFormat.FIT, assertIs<ActivityReadResult.Damaged>(read(cutFit)).format)
    }

    @Test
    fun `a file that cannot be read to its end is an error, not a result`() {
        val failing = object : InputStream() {
            private var left = 100
            override fun read(): Int = if (left-- > 0) '<'.code else throw IOException("gone")
        }
        assertFailsWith<IOException> { ActivityFileImporter.read(failing, berlin) }
        val corruptGzip = gzip(FitSamples.bare()).let { it.copyOf(it.size - 20) }
        assertFailsWith<IOException> { read(corruptGzip) }
    }

    @Test
    fun `the same run from a gpx and a tcx export is one key`() {
        fun time(s: Int) = java.time.Instant.parse("2026-03-01T10:00:00Z").plusSeconds(s.toLong()).toString()
        val gpx = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"><trk><trkseg>${
            (0..60 step 5).joinToString("") { s -> """<trkpt lat="${47.0 + s * 1e-5}" lon="9.0"><time>${time(s)}</time></trkpt>""" }
        }</trkseg></trk></gpx>"""
        val tcx = """<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Activities><Activity Sport="Running">
            <Id>${time(0)}</Id><Lap StartTime="${time(0)}"><TotalTimeSeconds>60</TotalTimeSeconds><DistanceMeters>66</DistanceMeters><Track>${
            (0..60 step 5).joinToString("") { s -> """<Trackpoint><Time>${time(s)}</Time><Position><LatitudeDegrees>${47.0 + s * 1e-5}</LatitudeDegrees><LongitudeDegrees>9.0</LongitudeDegrees></Position></Trackpoint>""" }
        }</Track></Lap></Activity></Activities></TrainingCenterDatabase>"""
        val fromGpx = assertIs<ActivityReadResult.Sessions>(read(gpx.encodeToByteArray())).sessions.single()
        val fromTcx = assertIs<ActivityReadResult.Sessions>(read(tcx.encodeToByteArray())).sessions.single()
        assertEquals(fromGpx.id, fromTcx.id)
    }

    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
}
