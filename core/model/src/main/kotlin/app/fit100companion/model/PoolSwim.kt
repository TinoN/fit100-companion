package app.fit100companion.model

import kotlinx.serialization.Serializable

/**
 * What the watch's own pool-swim record (data type `0x06`) holds beyond a session's summary, as
 * Decathlon's Hub reads it:
 * the pool, the lengths and strokes, and one entry per lap.
 *
 * Values are kept as the watch reports them. Distances are in metres and times in seconds; the
 * pace and stroke-frequency fields are kept raw, since no real swim has shown their unit yet.
 */
@Serializable
data class PoolSwim(
    /** The watch's swimming type (pool or open water), raw. */
    val swimType: Int,
    /** The pool's length in metres, as set on the watch. */
    val poolLengthMeters: Int,
    /** The hundredths of a metre of [poolLengthMeters], for a pool of an odd length; 0 when the record has none. */
    val poolLengthHundredths: Int = 0,
    /** Lengths swum. */
    val lengths: Int,
    /** The distance the user confirmed on the watch, in metres. */
    val confirmedDistanceMeters: Int,
    val totalStrokes: Int,
    /** The main stroke style, raw. */
    val strokeStyle: Int,
    /** Average SWOLF (seconds plus strokes per length). */
    val averageSwolf: Int,
    /** Average pace, raw. */
    val averagePaceRaw: Int,
    /** Average stroke frequency, raw. */
    val averageStrokeFrequencyRaw: Int,
    /** The whole swim, rests included, in seconds; null for a record without rests. */
    val totalSeconds: Int? = null,
    /** The time rested between laps, in seconds; null for a record without rests. */
    val restSeconds: Int? = null,
    val laps: List<SwimLap> = emptyList(),
) {
    companion object {
        /** The data type of the watch's pool-swim record. */
        const val DATA_TYPE = 0x06
    }
}

/** One lap of a pool swim, as the watch recorded it. */
@Serializable
data class SwimLap(
    val swolf: Int,
    /** Stroke style, raw. */
    val strokeStyle: Int,
    val strokes: Int,
    val durationSeconds: Int,
    val distanceMeters: Int,
    /** Stroke frequency, raw. */
    val strokeFrequencyRaw: Int,
    /** Pace, raw. */
    val paceRaw: Int,
    /** Time stopped, in seconds. */
    val stopSeconds: Int,
    /** The watch's "difference time", raw. */
    val differenceRaw: Int,
)
