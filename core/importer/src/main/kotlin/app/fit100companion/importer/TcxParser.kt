package app.fit100companion.importer

import app.fit100companion.importer.ImportXml.FileTime
import app.fit100companion.importer.ImportXml.nameOf
import app.fit100companion.importer.ImportXml.number
import app.fit100companion.importer.ImportXml.positiveWhole
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream

/** What a TCX file holds that an import uses. */
internal data class TcxFile(
    /** The program that wrote the file (`Author/Name`), for example "Connect Api". */
    val author: String?,
    /** The recorded activities (`Activities/Activity`); planned courses and workouts are not read. */
    val activities: List<TcxActivity>,
)

/** One `Activity`: a recording, in the laps the device split it into. */
internal data class TcxActivity(
    /** The `Sport` attribute: "Running", "Biking" or "Other". */
    val sport: String?,
    /** The `Id`, by convention the activity's start. */
    val id: FileTime?,
    /** The recording device (`Creator/Name`), for example "Forerunner 245". */
    val creator: String?,
    val laps: List<TcxLap>,
)

/** One `Lap` with what the device states for it; null where the file has nothing. */
internal data class TcxLap(
    val startTime: FileTime?,
    val totalTimeSeconds: Double? = null,
    val distanceMeters: Double? = null,
    val maximumSpeed: Double? = null,
    val calories: Int? = null,
    val averageHeartRateBpm: Int? = null,
    val maximumHeartRateBpm: Int? = null,
    /** `Cadence`: a bike's revolutions per minute. */
    val cadence: Int? = null,
    /** `TriggerMethod`: Manual, Distance, Location, Time or HeartRate. */
    val triggerMethod: String? = null,
    /** The Garmin activity extension (`LX`): `AvgRunCadence` and `MaxRunCadence`, strides per minute. */
    val avgRunCadence: Int? = null,
    val maxRunCadence: Int? = null,
    /** `LX/MaxBikeCadence`. */
    val maxBikeCadence: Int? = null,
    /** The lap's `Track`s, each a stretch of points the device recorded without stopping. */
    val tracks: List<List<TcxPoint>> = emptyList(),
)

/** One `Trackpoint`; null where the file has nothing. */
internal data class TcxPoint(
    val time: FileTime?,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeMeters: Double? = null,
    /** Distance from the start as the device measured it. */
    val distanceMeters: Double? = null,
    val heartRateBpm: Int? = null,
    /** `Cadence`: a bike's revolutions (or, from some programs, strides on foot) per minute. */
    val cadence: Int? = null,
    /** The Garmin track point extension (`TPX`): `RunCadence`, strides per minute. */
    val runCadence: Int? = null,
    /** `TPX/Speed` in m/s. */
    val speed: Double? = null,
)

/** The file is not a TCX document that can be read. */
class TcxFormatException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Reads Garmin's Training Center XML (TCX v2) tolerantly: elements are matched by their local name
 * in any namespace, so the Garmin extensions (`TPX`, `LX`) are read under any prefix, unknown
 * elements are passed over, and a point without a valid position keeps its other readings.
 *
 * Activities are read wherever they sit under `Activities`, also inside a multisport session.
 * Courses and workouts are planned, not recorded, and are not read. The parser never loads
 * external entities or DTDs (see [ImportXml]).
 */
internal object TcxParser {

    fun parse(input: InputStream): TcxFile {
        val handler = Handler()
        try {
            ImportXml.parse(input, handler)
        } catch (e: SAXException) {
            throw TcxFormatException("not readable as XML: ${e.message}", e)
        }
        if (!handler.sawRoot) throw TcxFormatException("the file is XML but not TCX")
        return TcxFile(author = handler.author, activities = handler.activities)
    }

    private class Handler : DefaultHandler() {
        var sawRoot = false
        var author: String? = null
        val activities = mutableListOf<TcxActivity>()

        private val path = ArrayDeque<String>()
        private val text = StringBuilder()

        private var activity: ActivityBuilder? = null
        private var lap: LapBuilder? = null
        private var track: MutableList<TcxPoint>? = null
        private var point: PointBuilder? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = nameOf(localName, qName)
            if (path.isEmpty()) {
                if (name != "trainingcenterdatabase") throw SAXException("root element is <$name>, not <TrainingCenterDatabase>")
                sawRoot = true
            }
            path.addLast(name)
            text.setLength(0)
            when {
                name == "activity" && "activities" in path && activity == null -> activity = ActivityBuilder(attributes.value("sport"))
                name == "lap" && activity != null && lap == null -> lap = LapBuilder(attributes.value("starttime")?.let(ImportXml::parseTime))
                name == "track" && lap != null && track == null -> track = mutableListOf()
                name == "trackpoint" && track != null -> point = PointBuilder()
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
            val grandparent = path.elementAtOrNull(path.size - 2)
            val p = point
            val l = lap
            val a = activity
            when {
                p != null -> when {
                    name == "trackpoint" -> {
                        p.build()?.let { track?.add(it) }
                        point = null
                    }
                    parent == "trackpoint" && name == "time" -> p.time = value?.let(ImportXml::parseTime)
                    parent == "position" && name == "latitudedegrees" -> p.latitude = number(value)
                    parent == "position" && name == "longitudedegrees" -> p.longitude = number(value)
                    parent == "trackpoint" && name == "altitudemeters" -> p.altitude = number(value)
                    parent == "trackpoint" && name == "distancemeters" -> p.distance = number(value)?.takeIf { it >= 0 }
                    parent == "heartratebpm" && name == "value" -> p.heartRate = positiveWhole(value)
                    parent == "trackpoint" && name == "cadence" -> p.cadence = positiveWhole(value)
                    "extensions" in path && name == "runcadence" -> p.runCadence = positiveWhole(value)
                    "extensions" in path && name == "speed" -> p.speed = number(value)?.takeIf { it >= 0 }
                }
                l != null -> when {
                    name == "track" -> {
                        track?.takeIf { it.isNotEmpty() }?.let { l.tracks += it.toList() }
                        track = null
                    }
                    name == "lap" -> {
                        a?.laps?.add(l.build())
                        lap = null
                    }
                    parent == "lap" && name == "totaltimeseconds" -> l.totalTime = number(value)?.takeIf { it >= 0 }
                    parent == "lap" && name == "distancemeters" -> l.distance = number(value)?.takeIf { it >= 0 }
                    parent == "lap" && name == "maximumspeed" -> l.maximumSpeed = number(value)?.takeIf { it >= 0 }
                    parent == "lap" && name == "calories" -> l.calories = number(value)?.takeIf { it >= 0 }?.toInt()
                    parent == "averageheartratebpm" && grandparent == "lap" && name == "value" -> l.avgHeartRate = positiveWhole(value)
                    parent == "maximumheartratebpm" && grandparent == "lap" && name == "value" -> l.maxHeartRate = positiveWhole(value)
                    parent == "lap" && name == "cadence" -> l.cadence = positiveWhole(value)
                    parent == "lap" && name == "triggermethod" -> l.trigger = value
                    "extensions" in path && name == "avgruncadence" -> l.avgRunCadence = positiveWhole(value)
                    "extensions" in path && name == "maxruncadence" -> l.maxRunCadence = positiveWhole(value)
                    "extensions" in path && name == "maxbikecadence" -> l.maxBikeCadence = positiveWhole(value)
                }
                a != null -> when {
                    name == "activity" -> {
                        activities += a.build()
                        activity = null
                    }
                    parent == "activity" && name == "id" -> a.id = value?.let(ImportXml::parseTime)
                    parent == "creator" && grandparent == "activity" && name == "name" -> a.creator = value
                }
                parent == "author" && grandparent == "trainingcenterdatabase" && name == "name" -> author = value
            }
        }

        override fun error(e: SAXParseException) = Unit

        override fun fatalError(e: SAXParseException) = throw e

        private fun Attributes.value(name: String): String? =
            (0 until length).firstOrNull { nameOf(getLocalName(it), getQName(it)) == name }?.let { getValue(it)?.trim() }
    }

    private class ActivityBuilder(val sport: String?) {
        var id: FileTime? = null
        var creator: String? = null
        val laps = mutableListOf<TcxLap>()

        fun build() = TcxActivity(sport = sport, id = id, creator = creator, laps = laps.toList())
    }

    private class LapBuilder(val startTime: FileTime?) {
        var totalTime: Double? = null
        var distance: Double? = null
        var maximumSpeed: Double? = null
        var calories: Int? = null
        var avgHeartRate: Int? = null
        var maxHeartRate: Int? = null
        var cadence: Int? = null
        var trigger: String? = null
        var avgRunCadence: Int? = null
        var maxRunCadence: Int? = null
        var maxBikeCadence: Int? = null
        val tracks = mutableListOf<List<TcxPoint>>()

        fun build() = TcxLap(
            startTime = startTime,
            totalTimeSeconds = totalTime,
            distanceMeters = distance,
            maximumSpeed = maximumSpeed,
            calories = calories,
            averageHeartRateBpm = Readings.heartRate(avgHeartRate),
            maximumHeartRateBpm = Readings.heartRate(maxHeartRate),
            cadence = Readings.cadence(cadence),
            triggerMethod = trigger,
            avgRunCadence = Readings.cadence(avgRunCadence),
            maxRunCadence = Readings.cadence(maxRunCadence),
            maxBikeCadence = Readings.cadence(maxBikeCadence),
            tracks = tracks.toList(),
        )
    }

    private class PointBuilder {
        var time: FileTime? = null
        var latitude: Double? = null
        var longitude: Double? = null
        var altitude: Double? = null
        var distance: Double? = null
        var heartRate: Int? = null
        var cadence: Int? = null
        var runCadence: Int? = null
        var speed: Double? = null

        fun build(): TcxPoint? {
            val lat = Readings.latitude(latitude)
            val lon = Readings.longitude(longitude)
            val positioned = lat != null && lon != null
            return TcxPoint(
                time = time,
                latitude = lat.takeIf { positioned },
                longitude = lon.takeIf { positioned },
                altitudeMeters = altitude,
                distanceMeters = distance,
                heartRateBpm = Readings.heartRate(heartRate),
                cadence = Readings.cadence(cadence),
                runCadence = Readings.cadence(runCadence),
                speed = speed,
            )
        }
    }
}
