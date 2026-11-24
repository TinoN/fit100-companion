package app.fit100companion.export

import app.fit100companion.export.fit.FitExporter
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.TrainingSession
import java.time.Clock

/** The export formats, from most to least complete. */
enum class ExportFormat(val extension: String, val mimeType: String) {
    /** Most complete exchange format: session, laps, records, zones, developer fields. */
    FIT("fit", "application/vnd.ant.fit"),

    /** Widely readable: laps and trackpoints with heart rate, cadence, speed, distance. */
    TCX("tcx", "application/vnd.garmin.tcx+xml"),

    /** Route with heart rate and cadence per point; only for sessions with a GPS track. */
    GPX("gpx", "application/gpx+xml"),

    /** Lossless own archive, optionally with the watch's raw bytes. */
    JSON_ARCHIVE("json", "application/json"),
}

/** A finished export, ready to be saved or shared. */
class ExportedFile(val fileName: String, val mimeType: String, val bytes: ByteArray)

/** The single entry point for exporting sessions. */
class SessionExporter(
    private val metadata: ExportMetadata = ExportMetadata(),
    private val clock: Clock = Clock.systemUTC(),
) {
    /** FIT is the default: it carries every stream, unlike route-only GPX. */
    val defaultFormat: ExportFormat = ExportFormat.FIT

    /** The formats that can represent [session]; GPX only when it has a GPS track. */
    fun availableFormats(session: TrainingSession): List<ExportFormat> =
        ExportFormat.entries.filter { it != ExportFormat.GPX || session.hasGpsTrack }

    fun export(
        session: TrainingSession,
        format: ExportFormat = defaultFormat,
        rawRecords: List<RawWatchRecord> = emptyList(),
    ): ExportedFile {
        val bytes = when (format) {
            ExportFormat.FIT -> FitExporter(metadata).export(session)
            ExportFormat.TCX -> TcxExporter(metadata).export(session)
            ExportFormat.GPX -> GpxExporter(metadata).export(session)
            ExportFormat.JSON_ARCHIVE -> SessionArchiveCodec.encode(
                SessionArchive(
                    creator = metadata.creatorName,
                    creatorVersion = metadata.appVersion,
                    exportedAtEpochSecond = clock.instant().epochSecond,
                    session = session,
                    rawRecords = rawRecords,
                ),
            ).toByteArray(Charsets.UTF_8)
        }
        return ExportedFile(SessionNaming.fileName(session, format), format.mimeType, bytes)
    }
}
