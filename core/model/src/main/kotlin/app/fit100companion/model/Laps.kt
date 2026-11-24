package app.fit100companion.model

import kotlinx.serialization.Serializable

/** Why a lap ended. */
@Serializable
enum class LapTrigger {
    /** A set distance was completed (the watch's km splits, or a device's auto lap by distance). */
    DISTANCE,

    /** The session ended. */
    SESSION_END,

    /** The wearer pressed the lap button. */
    MANUAL,

    /** A set time passed. */
    TIME,

    /** A set place was passed. */
    POSITION,

    /** A heart-rate limit was crossed. */
    HEART_RATE,

    /** Something else ended it, for example fitness equipment; also a file that names no reason. */
    OTHER,
}

/**
 * A lap as a recording device marked it, read from an imported file (TCX `Lap`, FIT `lap`). It
 * holds only what the file states: zero means the file gives no value, never an estimate.
 */
@Serializable
data class RecordedLap(
    /** Seconds after the session start at which the lap began. */
    val startOffsetSeconds: Int,
    /** From the lap's start to its end, pauses included. */
    val elapsedSeconds: Int,
    /** The time the timer ran during the lap, pauses left out; the basis of the lap's pace. */
    val timerSeconds: Int,
    val distanceMeters: Double = 0.0,
    val trigger: LapTrigger = LapTrigger.OTHER,
    val avgHeartRateBpm: Int = 0,
    val maxHeartRateBpm: Int = 0,
    /** In the unit of [SessionSeries.cadence]: steps per minute on foot, revolutions per minute on a bike. */
    val avgCadence: Int = 0,
    val maxCadence: Int = 0,
    val calories: Int = 0,
)

/** A lap of a session: one of the watch's km splits, or a lap an imported file recorded. */
data class Lap(
    val index: Int,
    val startOffsetSeconds: Int,
    /** The lap's moving time, the basis of its pace and speed. */
    val durationSeconds: Int,
    val distanceMeters: Double,
    val trigger: LapTrigger,
    val avgHeartRateBpm: Int?,
    val maxHeartRateBpm: Int?,
    val avgCadenceSpm: Int?,
    val maxCadenceSpm: Int?,
    /** From the lap's start to its end, pauses included; the same as [durationSeconds] without pauses. */
    val elapsedSeconds: Int = durationSeconds,
    /** The lap's calories as a file recorded them; null when only the session total is known. */
    val calories: Int? = null,
) {
    val endOffsetSeconds: Int get() = startOffsetSeconds + elapsedSeconds

    /** Average speed in m/s, or null for a lap without time. */
    val avgSpeedMetersPerSecond: Double? get() = if (durationSeconds > 0) distanceMeters / durationSeconds else null
}

/**
 * The laps of a session.
 *
 * A session imported with its own laps ([SessionSeries.laps]) keeps exactly those; heart rate and
 * cadence a lap does not state come from the session's readings within it. Otherwise the laps
 * follow the watch's per-kilometre splits: each completed kilometre becomes one lap, and the rest
 * of the session after the last full kilometre becomes a final lap. A session without splits is
 * one single lap.
 */
object SessionLaps {
    private const val KILOMETRE = 1000.0

    fun of(session: TrainingSession): List<Lap> {
        if (session.series.laps.isNotEmpty()) return session.series.laps.mapIndexed { i, lap -> recorded(session, i, lap) }
        val summary = session.summary
        val totalSeconds = summary.durationSeconds.toInt()
        val totalMeters = summary.distanceMeters.toDouble()
        val laps = mutableListOf<Lap>()
        var start = 0
        for (split in session.series.kmSplitSeconds) {
            laps += lap(session, laps.size, start, split, KILOMETRE, LapTrigger.DISTANCE)
            start += split
        }
        val restSeconds = totalSeconds - start
        val restMeters = totalMeters - laps.size * KILOMETRE
        if (laps.isEmpty() || restSeconds > 0 || restMeters > 0.5) {
            laps += lap(session, laps.size, start, restSeconds.coerceAtLeast(0), restMeters.coerceAtLeast(0.0), LapTrigger.SESSION_END)
        }
        return laps
    }

    private fun recorded(session: TrainingSession, index: Int, lap: RecordedLap): Lap {
        val end = lap.startOffsetSeconds + lap.elapsedSeconds
        val hr = readings(session.series.heartRate, lap.startOffsetSeconds, end)
        val cadence = readings(session.series.cadence, lap.startOffsetSeconds, end)
        return Lap(
            index = index,
            startOffsetSeconds = lap.startOffsetSeconds,
            durationSeconds = lap.timerSeconds,
            distanceMeters = lap.distanceMeters,
            trigger = lap.trigger,
            avgHeartRateBpm = lap.avgHeartRateBpm.takeIf { it > 0 } ?: hr.averageOrNull(),
            maxHeartRateBpm = lap.maxHeartRateBpm.takeIf { it > 0 } ?: hr.maxOrNull(),
            avgCadenceSpm = lap.avgCadence.takeIf { it > 0 } ?: cadence.averageOrNull(),
            maxCadenceSpm = lap.maxCadence.takeIf { it > 0 } ?: cadence.maxOrNull(),
            elapsedSeconds = lap.elapsedSeconds,
            calories = lap.calories.takeIf { it > 0 },
        )
    }

    private fun lap(
        session: TrainingSession,
        index: Int,
        start: Int,
        duration: Int,
        meters: Double,
        trigger: LapTrigger,
    ): Lap {
        val hr = readings(session.series.heartRate, start, start + duration)
        val cadence = readings(session.series.cadence, start, start + duration)
        return Lap(
            index = index,
            startOffsetSeconds = start,
            durationSeconds = duration,
            distanceMeters = meters,
            trigger = trigger,
            avgHeartRateBpm = hr.averageOrNull(),
            maxHeartRateBpm = hr.maxOrNull(),
            avgCadenceSpm = cadence.averageOrNull(),
            maxCadenceSpm = cadence.maxOrNull(),
        )
    }

    /** The real readings (above zero) of [series] from [fromInclusive] to [toExclusive]. */
    private fun readings(series: SampledSeries, fromInclusive: Int, toExclusive: Int): List<Int> =
        series.values.filterIndexed { i, v -> v > 0 && series.offsetOf(i) in fromInclusive until toExclusive }

    private fun List<Int>.averageOrNull(): Int? = if (isEmpty()) null else Math.round(average()).toInt()
}
