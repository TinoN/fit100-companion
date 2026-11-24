package app.fit100companion.export

import app.fit100companion.export.xml.XmlWriter
import app.fit100companion.export.xml.XmlWriter.Companion.decimal
import app.fit100companion.model.Lap
import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionLaps
import app.fit100companion.model.SessionTimeline
import app.fit100companion.model.TimelineSample
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import java.time.Instant
import kotlin.math.roundToLong

/**
 * Exports a session as Garmin Training Center XML (TCX v2): widely readable.
 *
 * Laps follow the watch's km splits, or are the laps an imported file recorded; every timeline
 * sample becomes a trackpoint with heart rate, distance, speed, cadence and (when present)
 * position, so indoor sessions keep all their data too. Summary values TCX has no element for go into the activity notes.
 */
class TcxExporter(private val metadata: ExportMetadata = ExportMetadata()) {

    fun export(session: TrainingSession): ByteArray {
        val timeline = SessionTimeline.build(session)
        val laps = SessionLaps.of(session)
        val lapCalories = distributeCalories(session, laps)
        val samplesByLap = assignSamples(timeline, laps)
        val sport = when {
            session.sport.kind.isRunLike -> "Running"
            session.sport.kind.isCycling -> "Biking"
            else -> "Other"
        }

        val xml = XmlWriter()
        xml.element(
            "TrainingCenterDatabase",
            "xmlns" to NS_TCX,
            "xmlns:ns3" to NS_ACTIVITY_EXT,
            "xmlns:xsi" to "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:schemaLocation" to "$NS_TCX https://www8.garmin.com/xmlschemas/TrainingCenterDatabasev2.xsd",
        ) {
            element("Activities") {
                element("Activity", "Sport" to sport) {
                    text("Id", isoTime(session.startEpochSecond))
                    laps.forEachIndexed { i, lap -> lap(session, lap, lapCalories[i], samplesByLap[i]) }
                    text("Notes", notes(session))
                }
            }
        }
        return xml.toString().toByteArray(Charsets.UTF_8)
    }

    private fun XmlWriter.lap(session: TrainingSession, lap: Lap, calories: Long, samples: List<TimelineSample>) {
        val runLike = session.sport.kind.isRunLike
        val maxSpeed = samples.mapNotNull { it.speedMetersPerSecond }.maxOrNull()
        element("Lap", "StartTime" to isoTime(session.startEpochSecond + lap.startOffsetSeconds)) {
            text("TotalTimeSeconds", lap.durationSeconds.toString())
            text("DistanceMeters", decimal(lap.distanceMeters, 2))
            text("MaximumSpeed", maxSpeed?.let { decimal(it, 3) })
            text("Calories", calories.coerceIn(0, 65535).toString())
            lap.avgHeartRateBpm?.let { hr -> element("AverageHeartRateBpm") { text("Value", hr.toString()) } }
            lap.maxHeartRateBpm?.let { hr -> element("MaximumHeartRateBpm") { text("Value", hr.toString()) } }
            text("Intensity", "Active")
            if (session.sport.kind.isCycling) text("Cadence", lap.avgCadenceSpm?.coerceAtMost(254)?.toString())
            text("TriggerMethod", triggerMethod(lap.trigger))
            if (samples.isNotEmpty()) {
                element("Track") { samples.forEach { trackpoint(session, it, runLike) } }
            }
            element("Extensions") {
                element("ns3:LX") {
                    text("ns3:AvgSpeed", lap.avgSpeedMetersPerSecond?.let { decimal(it, 3) })
                    if (runLike) {
                        text("ns3:AvgRunCadence", lap.avgCadenceSpm?.let { (it / 2).coerceAtMost(254).toString() })
                        text("ns3:MaxRunCadence", lap.maxCadenceSpm?.let { (it / 2).coerceAtMost(254).toString() })
                    }
                    text("ns3:Steps", lapSteps(session, lap)?.toString())
                }
            }
        }
    }

    private fun XmlWriter.trackpoint(session: TrainingSession, sample: TimelineSample, runLike: Boolean) {
        element("Trackpoint") {
            text("Time", isoTime(session.startEpochSecond + sample.offsetSeconds))
            sample.position?.let { pos ->
                element("Position") {
                    text("LatitudeDegrees", decimal(pos.latitude, 7))
                    text("LongitudeDegrees", decimal(pos.longitude, 7))
                }
                text("AltitudeMeters", pos.altitudeMeters?.let { decimal(it, 1) })
            }
            text("DistanceMeters", sample.distanceMeters?.let { decimal(it, 2) })
            sample.heartRateBpm?.let { hr -> element("HeartRateBpm") { text("Value", hr.toString()) } }
            if (!runLike) text("Cadence", sample.cadenceSpm?.coerceAtMost(254)?.toString())
            val runCadence = if (runLike) sample.cadenceSpm?.let { (it / 2).coerceAtMost(254) } else null
            if (sample.speedMetersPerSecond != null || runCadence != null) {
                element("Extensions") {
                    element("ns3:TPX") {
                        text("ns3:Speed", sample.speedMetersPerSecond?.let { decimal(it, 3) })
                        text("ns3:RunCadence", runCadence?.toString())
                    }
                }
            }
        }
    }

    /** TCX names fewer reasons for a lap than the model; the end of a session is a press of the button. */
    private fun triggerMethod(trigger: LapTrigger): String = when (trigger) {
        LapTrigger.DISTANCE -> "Distance"
        LapTrigger.TIME -> "Time"
        LapTrigger.POSITION -> "Location"
        LapTrigger.HEART_RATE -> "HeartRate"
        LapTrigger.MANUAL, LapTrigger.SESSION_END, LapTrigger.OTHER -> "Manual"
    }

    /**
     * The calories each lap recorded, when an imported file gave them for every lap; otherwise the
     * session's calories in proportion to lap time, the last lap taking the rounding remainder.
     */
    private fun distributeCalories(session: TrainingSession, laps: List<Lap>): List<Long> {
        laps.map { it.calories }.takeIf { all -> all.none { it == null } }?.let { recorded -> return recorded.map { it!!.toLong() } }
        val total = session.summary.calories
        val duration = session.summary.durationSeconds
        if (laps.size == 1 || duration <= 0) return laps.mapIndexed { i, _ -> if (i == laps.lastIndex) total else 0L }
        val shares = laps.dropLast(1).map { (total * it.durationSeconds.toDouble() / duration).roundToLong() }
        return shares + (total - shares.sum()).coerceAtLeast(0)
    }

    /** Steps within the lap from the per-minute series, or null without minute data. */
    private fun lapSteps(session: TrainingSession, lap: Lap): Long? {
        val minutes = session.series.minuteActivity
        if (minutes.isEmpty()) return null
        val step = session.series.minuteIntervalSeconds
        return minutes.withIndex()
            .filter { (i, _) -> i * step >= lap.startOffsetSeconds && i * step < lap.endOffsetSeconds }
            .sumOf { it.value.steps.toLong() }
    }

    private fun assignSamples(timeline: List<TimelineSample>, laps: List<Lap>): List<List<TimelineSample>> {
        val buckets = List(laps.size) { mutableListOf<TimelineSample>() }
        for (sample in timeline) {
            val index = laps.indexOfFirst { sample.offsetSeconds < it.endOffsetSeconds }.let { if (it < 0) laps.lastIndex else it }
            buckets[index] += sample
        }
        return buckets
    }

    private fun notes(session: TrainingSession): String {
        val s = session.summary
        val zones = s.zoneTimes
        return buildList {
            add("${SessionNaming.title(session)} - exported by ${metadata.creatorName} ${metadata.appVersion}")
            add("Steps: ${s.steps}")
            if (s.vo2Max > 0) add("VO2max: ${s.vo2Max}")
            if (s.trainingEffectRaw > 0) add("Training effect: ${decimal(WatchUnits.trainingEffect(s.trainingEffectRaw), 1)}")
            if (s.heartRate.min > 0) add("Min heart rate: ${s.heartRate.min} bpm")
            add(
                "Time in heart-rate zones (s): warm-up ${zones.warmUp}, fat burning ${zones.fatBurning}, " +
                    "aerobic ${zones.aerobic}, anaerobic ${zones.anaerobic}, extreme ${zones.extreme}",
            )
        }.joinToString("\n")
    }

    private fun isoTime(epochSecond: Long): String = Instant.ofEpochSecond(epochSecond).toString()

    companion object {
        const val NS_TCX = "http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"
        const val NS_ACTIVITY_EXT = "http://www.garmin.com/xmlschemas/ActivityExtension/v2"
    }
}
