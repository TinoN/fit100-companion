package app.fit100companion.model

import kotlinx.serialization.Serializable

/** All time series the watch records for one session. */
@Serializable
data class SessionSeries(
    /** Heart rate in bpm; 0 means no reading. */
    val heartRate: SampledSeries = SampledSeries.empty(DEFAULT_FAST_INTERVAL_SECONDS),
    /** Pace in seconds per kilometre; 0 means no pace. */
    val pace: SampledSeries = SampledSeries.empty(DEFAULT_FAST_INTERVAL_SECONDS),
    /** Step frequency (cadence) in steps per minute. */
    val cadence: SampledSeries = SampledSeries.empty(DEFAULT_FAST_INTERVAL_SECONDS),
    /** Speed in raw watch units, see [WatchUnits.speedMetersPerSecond]. */
    val speed: SampledSeries = SampledSeries.empty(DEFAULT_FAST_INTERVAL_SECONDS),
    /** Steps, calories and distance for each minute. */
    val minuteActivity: List<MinuteActivity> = emptyList(),
    val minuteIntervalSeconds: Int = DEFAULT_MINUTE_INTERVAL_SECONDS,
    /** Seconds needed for each completed kilometre, in order. */
    val kmSplitSeconds: List<Int> = emptyList(),
    /** Seconds needed for each completed mile, in order. */
    val mileSplitSeconds: List<Int> = emptyList(),
    val paddleStrokes: List<Int> = emptyList(),
    val paddleFrequency: List<Int> = emptyList(),
    val treadmillFrequency: List<Int> = emptyList(),
    val intervals: List<IntervalPhase> = emptyList(),
    /**
     * Laps as the recording device marked them, in order: an imported TCX or FIT file's own laps.
     * Empty for the watch, whose laps follow from [kmSplitSeconds] (see [SessionLaps]).
     */
    val laps: List<RecordedLap> = emptyList(),
) {
    companion object {
        /** Spacing of the heart-rate, pace, cadence and speed series. */
        const val DEFAULT_FAST_INTERVAL_SECONDS = 5

        /** Spacing of the per-minute activity series. */
        const val DEFAULT_MINUTE_INTERVAL_SECONDS = 60
    }
}

/** A series of equally spaced samples; sample i lies at offset `i * intervalSeconds`. */
@Serializable
data class SampledSeries(
    val intervalSeconds: Int,
    val values: List<Int>,
) {
    init {
        require(intervalSeconds > 0) { "intervalSeconds must be positive, was $intervalSeconds" }
    }

    val isEmpty: Boolean get() = values.isEmpty()

    fun offsetOf(index: Int): Int = index * intervalSeconds

    /** The sample at exactly [offsetSeconds], or null when no sample lies there. */
    fun exactlyAt(offsetSeconds: Int): Int? {
        if (offsetSeconds < 0 || offsetSeconds % intervalSeconds != 0) return null
        return values.getOrNull(offsetSeconds / intervalSeconds)
    }

    /** The sample covering [offsetSeconds]: the latest one at or before it, held for one interval. */
    fun covering(offsetSeconds: Int): Int? {
        if (offsetSeconds < 0) return null
        return values.getOrNull(offsetSeconds / intervalSeconds)
    }

    companion object {
        fun empty(intervalSeconds: Int) = SampledSeries(intervalSeconds, emptyList())
    }
}

/** Activity counted in one minute of a session. */
@Serializable
data class MinuteActivity(
    val steps: Int,
    val calories: Int,
    val distanceMeters: Int,
)

/** One phase of an interval workout, with the values the watch recorded for it. */
@Serializable
data class IntervalPhase(
    val stageType: Int,
    val repeatCount: Int,
    val values: List<IntervalValue>,
)

@Serializable
data class IntervalValue(
    val type: Int,
    val value: Long,
)
