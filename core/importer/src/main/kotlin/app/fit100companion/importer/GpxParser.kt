package app.fit100companion.importer

import app.fit100companion.importer.ImportXml.FileTime
import app.fit100companion.importer.ImportXml.nameOf
import app.fit100companion.importer.ImportXml.positiveWhole
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream
import java.time.Instant

/** What a GPX file holds that an import uses. */
data class GpxFile(
    /** The program that wrote the file (the root's `creator`), for example "SportsTrackingData". */
    val creator: String?,
    /** The file's own name for its content (`metadata/name`, or `name` under the root in GPX 1.0). */
    val name: String?,
    val tracks: List<GpxTrack>,
)

/** One `trk`: a recorded activity, in segments the recording device split it into. */
data class GpxTrack(
    val name: String?,
    val type: String?,
    val segments: List<List<GpxPoint>>,
)

/** One `trkpt` with everything the import reads from it; null where the file has nothing. */
data class GpxPoint(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double? = null,
    val time: Instant? = null,
    /** The UTC offset the time was written with, when the file gave one other than UTC. */
    val utcOffsetSeconds: Int? = null,
    val heartRateBpm: Int? = null,
    /** Cadence as the file writes it (`gpxtpx:cad`): revolutions, or strides on foot, per minute. */
    val cadence: Int? = null,
)

/** The file is not a GPX document that can be read. */
class GpxFormatException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Reads GPX 1.1 (and the older 1.0) tolerantly: elements are matched by their local name in any
 * namespace, unknown elements are passed over, and a point without a valid position is skipped.
 *
 * Heart rate and cadence come from any extension element named `hr` or `cad` (the Garmin
 * TrackPointExtension, `gpxtpx:hr` and `gpxtpx:cad`, and its look-alikes), or `heartrate` and
 * `cadence`. Routes (`rte`) and waypoints carry no recording and are not read.
 *
 * The parser never loads external entities or DTDs (see [ImportXml]), so a file cannot make it reach anything else.
 */
object GpxParser {

    fun parse(input: InputStream): GpxFile {
        val handler = Handler()
        try {
            ImportXml.parse(input, handler)
        } catch (e: SAXException) {
            throw GpxFormatException("not readable as XML: ${e.message}", e)
        }
        if (!handler.sawGpxRoot) throw GpxFormatException("the file is XML but not GPX")
        return GpxFile(creator = handler.creator, name = handler.fileName, tracks = handler.tracks)
    }

    private class Handler : DefaultHandler() {
        var sawGpxRoot = false
        var creator: String? = null
        var fileName: String? = null
        val tracks = mutableListOf<GpxTrack>()

        private val path = ArrayDeque<String>()
        private val text = StringBuilder()

        private var trackName: String? = null
        private var trackType: String? = null
        private var segments: MutableList<List<GpxPoint>>? = null
        private var segment: MutableList<GpxPoint>? = null
        private var point: PointBuilder? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = nameOf(localName, qName)
            if (path.isEmpty()) {
                if (name != "gpx") throw SAXException("root element is <$name>, not <gpx>")
                sawGpxRoot = true
                creator = attributes.value("creator")
            }
            path.addLast(name)
            text.setLength(0)
            when {
                name == "trk" && path.size == 2 -> {
                    trackName = null
                    trackType = null
                    segments = mutableListOf()
                }
                name == "trkseg" && segments != null -> segment = mutableListOf()
                name == "trkpt" && segment != null -> {
                    val lat = attributes.value("lat")?.toDoubleOrNull()
                    val lon = attributes.value("lon")?.toDoubleOrNull()
                    point = PointBuilder(lat, lon)
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.appendRange(ch, start, start + length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = path.removeLast()
            val value = text.toString().trim().takeIf { it.isNotEmpty() }
            text.setLength(0)
            val parent = path.lastOrNull()
            val p = point
            when {
                p != null && name == "trkpt" -> {
                    p.build()?.let { segment?.add(it) }
                    point = null
                }
                p != null && parent == "trkpt" && name == "ele" -> p.elevation = value?.toDoubleOrNull()?.takeIf { it.isFinite() }
                p != null && parent == "trkpt" && name == "time" -> p.time = value?.let(ImportXml::parseTime)
                p != null && "extensions" in path && name in HEART_RATE_NAMES -> p.heartRate = positiveWhole(value)
                p != null && "extensions" in path && name in CADENCE_NAMES -> p.cadence = positiveWhole(value)
                name == "trkseg" && segment != null -> {
                    segment?.takeIf { it.isNotEmpty() }?.let { segments?.add(it) }
                    segment = null
                }
                name == "trk" && segments != null && path.size == 1 -> {
                    tracks += GpxTrack(trackName, trackType, segments!!.toList())
                    segments = null
                }
                parent == "trk" && name == "name" -> trackName = value
                parent == "trk" && name == "type" -> trackType = value
                parent == "metadata" && name == "name" && path.size == 2 -> fileName = value
                parent == "gpx" && name == "name" && path.size == 1 -> fileName = fileName ?: value
            }
        }

        override fun error(e: org.xml.sax.SAXParseException) = Unit

        override fun fatalError(e: org.xml.sax.SAXParseException) = throw e

        private fun Attributes.value(name: String): String? =
            (0 until length).firstOrNull { nameOf(getLocalName(it), getQName(it)) == name }?.let { getValue(it)?.trim() }
    }

    private class PointBuilder(val latitude: Double?, val longitude: Double?) {
        var elevation: Double? = null
        var time: FileTime? = null
        var heartRate: Int? = null
        var cadence: Int? = null

        fun build(): GpxPoint? {
            val lat = Readings.latitude(latitude) ?: return null
            val lon = Readings.longitude(longitude) ?: return null
            return GpxPoint(
                latitude = lat,
                longitude = lon,
                elevationMeters = elevation,
                time = time?.instant,
                utcOffsetSeconds = time?.utcOffsetSeconds,
                heartRateBpm = Readings.heartRate(heartRate),
                cadence = Readings.cadence(cadence),
            )
        }
    }

    private val HEART_RATE_NAMES = setOf("hr", "heartrate")
    private val CADENCE_NAMES = setOf("cad", "cadence")
}
