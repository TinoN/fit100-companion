package app.fit100companion.importer

import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SportKind
import java.time.Instant

/**
 * One recorded activity as an import file holds it, in the file's own terms and units, before
 * [ActivitySessionBuilder] makes a session of it. Every format (GPX, TCX, FIT) is read into this
 * one shape, so all of them are turned into sessions by the same rules. Null always means the
 * file states nothing.
 */
internal data class RecordedActivity(
    val origin: SessionOrigin,
    val title: String?,
    val sport: SportKind,
    /**
     * Timed samples in the stretches the file split them into (GPX segments, TCX tracks; one per
     * FIT session). Distance is never walked across from one stretch to the next.
     */
    val segments: List<List<ActivitySample>>,
    /** The laps the recording device marked, in order; empty when the file has none (GPX). */
    val laps: List<ActivityLap> = emptyList(),
    /** The file's own summary of the whole activity (a FIT session); what it lacks follows from the laps. */
    val totals: ActivityTotals = ActivityTotals(),
    /** The UTC offset the file states for its local time (a GPX time offset, the FIT activity's local time). */
    val utcOffsetSeconds: Int? = null,
    /** The start the file states, used only when no sample carries a time (a summary without a track). */
    val statedStart: Instant? = null,
)

/** One timed sample: a GPX or TCX track point, a FIT record. */
internal data class ActivitySample(
    val time: Instant,
    /** Both or neither: a sample without a satellite fix carries no position. */
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeMeters: Double? = null,
    val heartRateBpm: Int? = null,
    /** Per minute, as files write it: revolutions on a bike, strides (one foot's steps) on foot. */
    val cadence: Double? = null,
    /** Distance from the start as the device measured it (wheel, foot pod or its own GPS reckoning). */
    val distanceMeters: Double? = null,
    val speedMetersPerSecond: Double? = null,
) {
    val hasPosition: Boolean get() = latitude != null && longitude != null
}

/** One lap the recording device marked, with the values the file states for it. */
internal data class ActivityLap(
    val start: Instant,
    /** The lap's end, pauses included, when the file states it; otherwise the next lap's start or the activity's end. */
    val end: Instant? = null,
    /** The time the timer ran during the lap. */
    val timerSeconds: Double? = null,
    val distanceMeters: Double? = null,
    val trigger: LapTrigger = LapTrigger.OTHER,
    val calories: Int? = null,
    val avgHeartRateBpm: Int? = null,
    val maxHeartRateBpm: Int? = null,
    /** In the file's own unit, as [ActivitySample.cadence]. */
    val avgCadence: Double? = null,
    val maxCadence: Double? = null,
    val maxSpeedMetersPerSecond: Double? = null,
)

/** The file's own summary of a whole activity. */
internal data class ActivityTotals(
    val timerSeconds: Double? = null,
    val distanceMeters: Double? = null,
    val calories: Int? = null,
    val avgHeartRateBpm: Int? = null,
    val maxHeartRateBpm: Int? = null,
    val minHeartRateBpm: Int? = null,
    /** In the file's own unit, as [ActivitySample.cadence]. */
    val avgCadence: Double? = null,
    val maxCadence: Double? = null,
    val avgSpeedMetersPerSecond: Double? = null,
    val maxSpeedMetersPerSecond: Double? = null,
) {
    /**
     * These totals, with what they lack taken from [laps] where it follows from them exactly:
     * sums of time, distance and calories, the highest maximum, and time-weighted averages. A
     * value is taken from the laps only when every lap states it.
     */
    fun completedFrom(laps: List<ActivityLap>): ActivityTotals {
        if (laps.isEmpty()) return this
        fun <T> all(value: (ActivityLap) -> T?): List<T>? = laps.map(value).takeIf { values -> values.all { it != null } }?.map { it!! }
        val timer = all { it.timerSeconds }?.sum()
        fun weighted(value: (ActivityLap) -> Double?): Double? {
            val pairs = all { lap -> value(lap)?.let { v -> lap.timerSeconds?.let { t -> v to t } } } ?: return null
            val time = pairs.sumOf { it.second }
            return if (time > 0) pairs.sumOf { it.first * it.second } / time else null
        }
        return ActivityTotals(
            timerSeconds = timerSeconds ?: timer,
            distanceMeters = distanceMeters ?: all { it.distanceMeters }?.sum(),
            calories = calories ?: all { it.calories }?.sum(),
            avgHeartRateBpm = avgHeartRateBpm ?: weighted { it.avgHeartRateBpm?.toDouble() }?.let { Math.round(it).toInt() },
            maxHeartRateBpm = maxHeartRateBpm ?: all { it.maxHeartRateBpm }?.max(),
            minHeartRateBpm = minHeartRateBpm,
            avgCadence = avgCadence ?: weighted { it.avgCadence },
            maxCadence = maxCadence ?: all { it.maxCadence }?.max(),
            avgSpeedMetersPerSecond = avgSpeedMetersPerSecond,
            maxSpeedMetersPerSecond = maxSpeedMetersPerSecond ?: all { it.maxSpeedMetersPerSecond }?.max(),
        )
    }
}
