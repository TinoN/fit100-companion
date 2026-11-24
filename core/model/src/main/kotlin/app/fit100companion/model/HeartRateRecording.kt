package app.fit100companion.model

import kotlin.math.roundToInt

/** One live heart-rate reading from the watch, with the phone's time it arrived at. */
data class HeartRateSample(val atEpochMillis: Long, val bpm: Int)

/**
 * What a live heart-rate recording comes to: when it ran, its lowest, highest and average
 * reading, and how many readings it holds.
 */
data class HeartRateSummary(
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val minBpm: Int,
    val maxBpm: Int,
    /** The mean of all readings, rounded to a whole beat per minute. */
    val averageBpm: Int,
    val sampleCount: Int,
) {
    /** From the start to the end of the recording, gaps included. */
    val durationMillis: Long get() = endedAtEpochMillis - startedAtEpochMillis

    companion object {
        /**
         * The summary of a recording that ran from [startedAtEpochMillis] to [endedAtEpochMillis]
         * with [samples]; null when it holds no reading, since then there is nothing to sum up.
         * An end before the start is taken as the start, so the duration is never negative.
         */
        fun of(startedAtEpochMillis: Long, endedAtEpochMillis: Long, samples: List<HeartRateSample>): HeartRateSummary? {
            if (samples.isEmpty()) return null
            return HeartRateSummary(
                startedAtEpochMillis = startedAtEpochMillis,
                endedAtEpochMillis = endedAtEpochMillis.coerceAtLeast(startedAtEpochMillis),
                minBpm = samples.minOf { it.bpm },
                maxBpm = samples.maxOf { it.bpm },
                averageBpm = (samples.sumOf { it.bpm.toLong() }.toDouble() / samples.size).roundToInt(),
                sampleCount = samples.size,
            )
        }
    }
}

/** A saved live heart-rate recording, as the list of recordings shows it. */
data class HeartRateRecording(val id: Long, val summary: HeartRateSummary)
