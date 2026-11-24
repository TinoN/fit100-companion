package app.fit100companion.model

import kotlinx.serialization.Serializable

/**
 * The GPS track of a session.
 *
 * The watch stores no altitude and no per-point timestamp: point i was taken at
 * `startEpochSecond + i * intervalSeconds`. A track imported from a file keeps each point's own
 * time in [pointOffsetsSeconds] instead, because its points need not be equally spaced, and its
 * altitude where the file has one; [intervalSeconds] is then its usual spacing.
 */
@Serializable
data class GpsTrack(
    val startEpochSecond: Long,
    val utcOffsetSeconds: Int,
    val intervalSeconds: Int,
    val points: List<GpsPoint>,
    val recordFormat: RecordFormat,
    /** Seconds after [startEpochSecond] of each point, in order; null when point i lies at `i * intervalSeconds`. */
    val pointOffsetsSeconds: List<Int>? = null,
) {
    init {
        require(intervalSeconds > 0) { "intervalSeconds must be positive, was $intervalSeconds" }
        if (pointOffsetsSeconds != null) {
            require(pointOffsetsSeconds.size == points.size) { "${pointOffsetsSeconds.size} point offsets for ${points.size} points" }
            require(pointOffsetsSeconds.zipWithNext().all { (a, b) -> a <= b }) { "point offsets must not decrease" }
        }
    }

    /** Seconds after [startEpochSecond] at which point [index] was taken. */
    fun offsetOf(index: Int): Int = pointOffsetsSeconds?.get(index) ?: (index * intervalSeconds)

    fun epochSecondOf(index: Int): Long = startEpochSecond + offsetOf(index)

    val endEpochSecond: Long get() = if (points.isEmpty()) startEpochSecond else epochSecondOf(points.lastIndex)
}

/**
 * A position in decimal degrees (WGS84). [itemType] is the watch's raw point type. [altitudeMeters]
 * is the elevation an imported file recorded; the watch records none, so its points leave it null.
 */
@Serializable
data class GpsPoint(
    val latitude: Double,
    val longitude: Double,
    val itemType: Int = 0,
    val altitudeMeters: Double? = null,
) {
    init {
        require(latitude in -90.0..90.0) { "latitude out of range: $latitude" }
        require(longitude in -180.0..180.0) { "longitude out of range: $longitude" }
    }
}
