package app.fit100companion.model

/**
 * One instant on a session's common timeline. Fields are null where no series has a sample.
 *
 * @property offsetSeconds seconds since the session start (negative if GPS started earlier).
 * @property distanceMeters cumulative distance, derived from the per-minute activity series
 *   (or from speed when no minute data exists); null when neither is available.
 */
data class TimelineSample(
    val offsetSeconds: Int,
    val heartRateBpm: Int? = null,
    val paceSecondsPerKm: Int? = null,
    val cadenceSpm: Int? = null,
    val speedMetersPerSecond: Double? = null,
    val position: GpsPoint? = null,
    val distanceMeters: Double? = null,
)

/**
 * Lays all of a session's series onto one timeline.
 *
 * Heart rate, pace, cadence and speed sit on their own interval (5 s by default), GPS points
 * at their own offsets on the track, shifted by the difference between track start and session start.
 * A sample is created at every offset where at least one series has a value; values are never
 * invented by interpolation, except cumulative distance, which is continuous by nature.
 */
object SessionTimeline {

    fun build(session: TrainingSession): List<TimelineSample> {
        val series = session.series
        val offsets = sortedSetOf<Int>()
        series.heartRate.indices().forEach { offsets += series.heartRate.offsetOf(it) }
        series.pace.indices().forEach { offsets += series.pace.offsetOf(it) }
        series.cadence.indices().forEach { offsets += series.cadence.offsetOf(it) }
        series.speed.indices().forEach { offsets += series.speed.offsetOf(it) }

        val gpsByOffset = gpsPointsByOffset(session)
        offsets += gpsByOffset.keys

        val distance = DistanceProfile.of(session)
        return offsets.map { offset ->
            TimelineSample(
                offsetSeconds = offset,
                heartRateBpm = series.heartRate.exactlyAt(offset)?.let(WatchUnits::heartRateBpm),
                paceSecondsPerKm = series.pace.exactlyAt(offset)?.let(WatchUnits::paceSecondsPerKm),
                cadenceSpm = series.cadence.exactlyAt(offset),
                speedMetersPerSecond = series.speed.exactlyAt(offset)?.let(WatchUnits::speedMetersPerSecond),
                position = gpsByOffset[offset],
                distanceMeters = distance?.at(offset),
            )
        }
    }

    /** GPS points keyed by their offset from the session start. */
    fun gpsPointsByOffset(session: TrainingSession): Map<Int, GpsPoint> {
        val track = session.gpsTrack ?: return emptyMap()
        val shift = (track.startEpochSecond - session.startEpochSecond).toInt()
        return track.points.withIndex().associate { (i, point) -> shift + track.offsetOf(i) to point }
    }

    private fun SampledSeries.indices(): IntRange = values.indices
}

/** Cumulative distance over a session, as a continuous function of the offset. */
class DistanceProfile private constructor(
    private val stepSeconds: Int,
    /** cumulative[k] = distance covered after k steps. */
    private val cumulative: DoubleArray,
) {
    fun at(offsetSeconds: Int): Double {
        if (offsetSeconds <= 0) return 0.0
        val k = offsetSeconds / stepSeconds
        if (k >= cumulative.lastIndex) return cumulative.last()
        val fraction = (offsetSeconds - k * stepSeconds).toDouble() / stepSeconds
        return cumulative[k] + fraction * (cumulative[k + 1] - cumulative[k])
    }

    val total: Double get() = cumulative.last()

    companion object {
        fun of(session: TrainingSession): DistanceProfile? {
            val series = session.series
            if (series.minuteActivity.isNotEmpty()) {
                val steps = series.minuteActivity.map { it.distanceMeters.toDouble() }
                return DistanceProfile(series.minuteIntervalSeconds, steps.runningTotal())
            }
            if (!series.speed.isEmpty) {
                val dt = series.speed.intervalSeconds
                val steps = series.speed.values.map { WatchUnits.speedMetersPerSecond(it) * dt }
                return DistanceProfile(dt, steps.runningTotal())
            }
            return null
        }

        private fun List<Double>.runningTotal(): DoubleArray {
            val out = DoubleArray(size + 1)
            for (i in indices) out[i + 1] = out[i] + this[i]
            return out
        }
    }
}
