package app.fit100companion.export

import app.fit100companion.export.xml.XmlWriter
import app.fit100companion.export.xml.XmlWriter.Companion.decimal
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import java.time.Instant
import java.util.Locale

/**
 * Exports a session's GPS track as GPX 1.1 for map tools, with heart rate and cadence per
 * point in the Garmin TrackPointExtension. Only possible for sessions with a GPS track.
 *
 * Point times follow from the track start and its fixed interval (the watch stores no
 * per-point time), or from each point's own time in an imported track; heart rate and cadence
 * come from the sample covering each point's time. Elevation is written only where the track
 * has one (an imported file's), never invented.
 */
class GpxExporter(private val metadata: ExportMetadata = ExportMetadata()) {

    fun export(session: TrainingSession): ByteArray {
        val track = session.gpsTrack?.takeIf { it.points.isNotEmpty() }
            ?: throw ExportUnavailableException("GPX needs a GPS track; session ${session.id} has none")
        val runLike = session.sport.kind.isRunLike
        val shift = (track.startEpochSecond - session.startEpochSecond).toInt()

        val xml = XmlWriter()
        xml.element(
            "gpx",
            "version" to "1.1",
            "creator" to metadata.creatorName,
            "xmlns" to NS_GPX,
            "xmlns:gpxtpx" to NS_TPX,
            "xmlns:xsi" to "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:schemaLocation" to "$NS_GPX http://www.topografix.com/GPX/1/1/gpx.xsd " +
                "$NS_TPX https://www8.garmin.com/xmlschemas/TrackPointExtensionv1.xsd",
        ) {
            element("metadata") {
                text("name", SessionNaming.title(session))
                text("time", Instant.ofEpochSecond(session.startEpochSecond).toString())
            }
            element("trk") {
                text("name", SessionNaming.title(session))
                text("type", session.sport.kind.name.lowercase(Locale.ROOT))
                element("trkseg") {
                    track.points.forEachIndexed { i, point ->
                        val offset = shift + track.offsetOf(i)
                        val hr = session.series.heartRate.covering(offset)?.let(WatchUnits::heartRateBpm)
                        val cadence = session.series.cadence.covering(offset)?.let { if (runLike) it / 2 else it }
                        element("trkpt", "lat" to decimal(point.latitude, 7), "lon" to decimal(point.longitude, 7)) {
                            text("ele", point.altitudeMeters?.let { decimal(it, 1) })
                            text("time", Instant.ofEpochSecond(track.epochSecondOf(i)).toString())
                            if (hr != null || cadence != null) {
                                element("extensions") {
                                    element("gpxtpx:TrackPointExtension") {
                                        text("gpxtpx:hr", hr?.toString())
                                        text("gpxtpx:cad", cadence?.coerceAtMost(254)?.toString())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return xml.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        const val NS_GPX = "http://www.topografix.com/GPX/1/1"
        const val NS_TPX = "http://www.garmin.com/xmlschemas/TrackPointExtension/v1"
    }
}

/** Thrown when a format cannot represent a session (for example GPX without a GPS track). */
class ExportUnavailableException(message: String) : IllegalArgumentException(message)
