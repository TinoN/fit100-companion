package app.fit100companion.importer

import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.TrainingSession
import java.io.InputStream
import java.time.ZoneId

/** What reading a TCX file for import gave. */
sealed interface TcxReadResult {
    /** One session per recorded activity, in the order of the file. */
    data class Sessions(val sessions: List<TrainingSession>) : TcxReadResult

    /** The file is not TCX, or not readable as XML to its end. */
    data class NotTcx(val reason: String) : TcxReadResult

    /** The file is TCX but holds no recorded activity: only planned courses or workouts. */
    data object NoRecording : TcxReadResult
}

/**
 * Reads a TCX file into sessions ready to save; see [TcxParser] and [ActivitySessionBuilder].
 *
 * Each activity becomes one session. Its laps are the device's own, with the time, distance,
 * calories, heart rate, cadence and speed each one states; the activity's totals follow from them.
 * Each lap's tracks are the stretches the samples are read in, and every track point brings its
 * time, position, altitude, distance, heart rate, cadence and speed where it has them. The sport
 * comes from the activity's `Sport` ("Running", "Biking"; "Other" stays unknown).
 */
object TcxImporter {

    /** [zone] gives the local time for a file that writes its times in UTC, as TCX files do. */
    fun read(input: InputStream, zone: ZoneId): TcxReadResult {
        val file = try {
            TcxParser.parse(input)
        } catch (e: TcxFormatException) {
            return TcxReadResult.NotTcx(e.message ?: "not TCX")
        }
        // Two activities starting in the same second are the same recording written twice.
        val sessions = file.activities.mapNotNull { ActivitySessionBuilder.build(activityOf(file, it), zone) }.distinctBy { it.id }
        return if (sessions.isEmpty()) TcxReadResult.NoRecording else TcxReadResult.Sessions(sessions)
    }

    private fun activityOf(file: TcxFile, activity: TcxActivity): RecordedActivity {
        val sport = SportNames.of(activity.sport, null)
        val segments = activity.laps.flatMap { it.tracks }.map { track -> track.mapNotNull(::sampleOf) }
        val points = activity.laps.flatMap { it.tracks }.flatten()
        return RecordedActivity(
            // The device that recorded the activity says more than the program that wrote the file.
            origin = SessionOrigin.tcx(activity.creator ?: file.author),
            title = null,
            sport = sport,
            segments = segments,
            laps = activity.laps.mapNotNull { lap -> lapOf(lap, sport.isRunLike) },
            utcOffsetSeconds = points.mapNotNull { it.time }.sortedBy { it.instant }.firstNotNullOfOrNull { it.utcOffsetSeconds }
                ?: activity.laps.firstNotNullOfOrNull { it.startTime?.utcOffsetSeconds },
            statedStart = activity.laps.firstNotNullOfOrNull { it.startTime?.instant } ?: activity.id?.instant,
        )
    }

    private fun sampleOf(point: TcxPoint): ActivitySample? {
        val time = point.time?.instant ?: return null
        return ActivitySample(
            time = time,
            latitude = point.latitude,
            longitude = point.longitude,
            altitudeMeters = point.altitudeMeters,
            heartRateBpm = point.heartRateBpm,
            cadence = (point.runCadence ?: point.cadence)?.toDouble(),
            distanceMeters = point.distanceMeters,
            speedMetersPerSecond = point.speed,
        )
    }

    /** The lap as the device stated it; a lap without a start (in the file or from its first point) cannot be placed. */
    private fun lapOf(lap: TcxLap, runLike: Boolean): ActivityLap? {
        val start = lap.startTime?.instant ?: lap.tracks.flatten().firstNotNullOfOrNull { it.time?.instant } ?: return null
        return ActivityLap(
            start = start,
            timerSeconds = lap.totalTimeSeconds,
            distanceMeters = lap.distanceMeters,
            trigger = triggerOf(lap.triggerMethod),
            calories = lap.calories,
            avgHeartRateBpm = lap.averageHeartRateBpm,
            maxHeartRateBpm = lap.maximumHeartRateBpm,
            // On foot the extension's run cadence is the one meant; the plain element is a bike's.
            avgCadence = (if (runLike) lap.avgRunCadence ?: lap.cadence else lap.cadence ?: lap.avgRunCadence)?.toDouble(),
            maxCadence = (if (runLike) lap.maxRunCadence else lap.maxBikeCadence)?.toDouble(),
            maxSpeedMetersPerSecond = lap.maximumSpeed,
        )
    }

    private fun triggerOf(method: String?): LapTrigger = when (method?.trim()?.lowercase()) {
        "manual" -> LapTrigger.MANUAL
        "distance" -> LapTrigger.DISTANCE
        "location" -> LapTrigger.POSITION
        "time" -> LapTrigger.TIME
        "heartrate" -> LapTrigger.HEART_RATE
        else -> LapTrigger.OTHER
    }
}
