package app.fit100companion.export

import app.fit100companion.export.fit.GarminFitReader
import app.fit100companion.model.SampleSessions
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionExporterTest {
    private val exporter = SessionExporter(clock = Clock.fixed(Instant.parse("2015-11-15T10:00:00Z"), ZoneOffset.UTC))

    @Test
    fun `default format is the complete FIT, never route only gpx`() {
        assertEquals(ExportFormat.FIT, exporter.defaultFormat)
        val file = exporter.export(SampleSessions.outdoorRun())
        assertEquals("application/vnd.ant.fit", file.mimeType)
        assertTrue(GarminFitReader(file.bytes).isIntact())
    }

    @Test
    fun `gpx is offered only for sessions with a gps track`() {
        assertEquals(ExportFormat.entries.toList(), exporter.availableFormats(SampleSessions.outdoorRun()))
        assertEquals(
            listOf(ExportFormat.FIT, ExportFormat.TCX, ExportFormat.JSON_ARCHIVE),
            exporter.availableFormats(SampleSessions.treadmillRun()),
        )
    }

    @Test
    fun `every available format exports every sample session`() {
        listOf(SampleSessions.outdoorRun(), SampleSessions.treadmillRun(), SampleSessions.yoga()).forEach { session ->
            exporter.availableFormats(session).forEach { format ->
                val file = exporter.export(session, format)
                assertTrue(file.bytes.isNotEmpty(), "$format for ${session.id}")
                assertTrue(file.fileName.endsWith(".${format.extension}"))
                assertEquals(format.mimeType, file.mimeType)
            }
        }
    }

    @Test
    fun `file names use local start time and sport`() {
        val file = exporter.export(SampleSessions.outdoorRun(), ExportFormat.TCX)
        assertEquals("fit100-2015-11-14-0730-outdoor-running.tcx", file.fileName)
    }

    @Test
    fun `json archive records the export time`() {
        val file = exporter.export(SampleSessions.yoga(), ExportFormat.JSON_ARCHIVE)
        val archive = SessionArchiveCodec.decode(file.bytes.toString(Charsets.UTF_8))
        assertEquals(Instant.parse("2015-11-15T10:00:00Z").epochSecond, archive.exportedAtEpochSecond)
        assertEquals(SampleSessions.yoga(), archive.session)
    }
}
