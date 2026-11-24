package app.fit100companion.insights

import app.fit100companion.model.GpsPoint
import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SessionLaps
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import app.fit100companion.model.toOverview
import kotlin.math.abs

/** The curves the analysis can draw. */
enum class ChartKind { HEART_RATE, PACE, CADENCE, SPEED }

/** One plotted value at a session offset. */
data class ChartPoint(val offsetSeconds: Int, val value: Double)

/**
 * A curve ready to draw: only real readings, in display units (bpm, s/km, spm, km/h).
 *
 * Readings the watch marks as missing are left out, and the line breaks wherever two
 * neighbouring points are further apart than [maxGapSeconds].
 */
data class ChartSeries(
    val kind: ChartKind,
    val points: List<ChartPoint>,
    val intervalSeconds: Int,
    val average: Double,
    val min: Double,
    val max: Double,
) {
    /** Pace is better when lower, so its axis runs downward. */
    val invertedAxis: Boolean get() = kind == ChartKind.PACE

    val maxGapSeconds: Int get() = intervalSeconds * 2

    /** The reading nearest to [offsetSeconds], if one lies within one interval of it. */
    fun valueAt(offsetSeconds: Int): ChartPoint? {
        val i = nearestIndex(points.size, offsetSeconds) { points[it].offsetSeconds } ?: return null
        return points[i].takeIf { abs(it.offsetSeconds - offsetSeconds) <= intervalSeconds }
    }

    /** Points split into continuous runs, so a line is never drawn across a gap. */
    fun segments(): List<List<ChartPoint>> {
        val out = mutableListOf<MutableList<ChartPoint>>()
        for (p in points) {
            val current = out.lastOrNull()
            if (current == null || p.offsetSeconds - current.last().offsetSeconds > maxGapSeconds) out += mutableListOf(p)
            else current += p
        }
        return out
    }
}

/** One row of the splits table: a km split of the watch, or a lap an imported file recorded. */
data class SplitRow(
    /** 1-based number of the split, or of the lap as the file counts them. */
    val number: Int,
    val startOffsetSeconds: Int,
    /** The moving time, the basis of the pace. */
    val durationSeconds: Int,
    val distanceMeters: Double,
    val paceSecondsPerKm: Double?,
    val avgHeartRateBpm: Int?,
    /** True for the rest after the last full kilometre. */
    val isPartial: Boolean,
    val isFastest: Boolean,
    /** Speed relative to the fastest full split, 0..1, for a bar. */
    val relativeSpeed: Double,
    /** Where the split or lap ends on the session's time axis, pauses included. */
    val endOffsetSeconds: Int = startOffsetSeconds + durationSeconds,
)

/** The watch's five heart-rate zones, lowest first. */
enum class HeartRateZone { WARM_UP, FAT_BURN, AEROBIC, ANAEROBIC, MAXIMUM }

/** Time in one zone and its share of the time in all zones. */
data class ZoneShare(val zone: HeartRateZone, val seconds: Long, val fraction: Double, val percent: Int)

/** How much a session improved fitness, on the watch's 0 to 5 scale. */
enum class TrainingEffectLevel { NONE, MINOR, MAINTAINING, IMPROVING, HIGHLY_IMPROVING, OVERREACHING }

data class TrainingEffect(val value: Double, val level: TrainingEffectLevel) {
    companion object {
        fun of(value: Double): TrainingEffect = TrainingEffect(
            value,
            when {
                value < 1.0 -> TrainingEffectLevel.NONE
                value < 2.0 -> TrainingEffectLevel.MINOR
                value < 3.0 -> TrainingEffectLevel.MAINTAINING
                value < 4.0 -> TrainingEffectLevel.IMPROVING
                value < 5.0 -> TrainingEffectLevel.HIGHLY_IMPROVING
                else -> TrainingEffectLevel.OVERREACHING
            },
        )
    }
}

/** A point of the GPS track with its offset from the session start. */
data class TrackPoint(val offsetSeconds: Int, val position: GpsPoint)

/**
 * Everything the single-session analysis shows, computed on the phone from the session model.
 */
class SessionAnalysis(val session: TrainingSession) {

    val overview = session.toOverview()

    val keyMetrics: List<KeyMetric> = SportProfiles.keyMetrics(session.sport.kind, session.summary.distanceMeters)

    val charts: List<ChartSeries> = buildCharts()

    /** The GPS track on the session's time axis, or empty for indoor sessions. */
    val track: List<TrackPoint> = session.gpsTrack?.let { gps ->
        val shift = (gps.startEpochSecond - session.startEpochSecond).toInt()
        gps.points.mapIndexed { i, p -> TrackPoint(shift + gps.offsetOf(i), p) }
    }.orEmpty()

    /** True when [splits] are the laps an imported file recorded, not the watch's km splits. */
    val splitsAreLaps: Boolean = session.series.laps.isNotEmpty()

    val splits: List<SplitRow> = if (splitsAreLaps) buildLapRows() else buildSplits()

    val zones: List<ZoneShare> = buildZones()

    val trainingEffect: TrainingEffect? =
        session.summary.trainingEffectRaw.takeIf { it > 0 }?.let { TrainingEffect.of(WatchUnits.trainingEffect(it)) }

    /** Index into [track] of the point nearest in time to [offsetSeconds]. */
    fun trackIndexAt(offsetSeconds: Int): Int? = nearestIndex(track.size, offsetSeconds) { track[it].offsetSeconds }

    /** The position nearest in time to [offsetSeconds], or null without a track. */
    fun positionAt(offsetSeconds: Int): GpsPoint? = trackIndexAt(offsetSeconds)?.let { track[it].position }

    /** Track points recorded between the two offsets, for highlighting one split on the map. */
    fun trackBetween(fromOffsetSeconds: Int, toOffsetSeconds: Int): List<GpsPoint> =
        track.filter { it.offsetSeconds in fromOffsetSeconds..toOffsetSeconds }.map { it.position }

    private fun buildCharts(): List<ChartSeries> {
        val kind = session.sport.kind
        val s = session.series
        return listOfNotNull(
            chart(ChartKind.HEART_RATE, s.heartRate) { WatchUnits.heartRateBpm(it)?.toDouble() },
            if (SportProfiles.showsPace(kind)) {
                chart(ChartKind.PACE, s.pace, average = ::averagePace) { raw -> WatchUnits.paceSecondsPerKm(raw)?.takeIf { it <= MAX_PACE }?.toDouble() }
            } else null,
            if (SportProfiles.showsCadence(kind)) chart(ChartKind.CADENCE, s.cadence) { raw -> raw.takeIf { it > 0 }?.toDouble() } else null,
            if (SportProfiles.showsSpeed(kind)) {
                chart(ChartKind.SPEED, s.speed) { raw -> raw.takeIf { it > 0 }?.let { WatchUnits.speedMetersPerSecond(it) * 3.6 } }
            } else null,
        )
    }

    private fun chart(
        kind: ChartKind,
        series: SampledSeries,
        average: (List<Double>) -> Double = { it.average() },
        convert: (Int) -> Double?,
    ): ChartSeries? {
        val points = series.values.mapIndexedNotNull { i, raw -> convert(raw)?.let { ChartPoint(series.offsetOf(i), it) } }
        if (points.isEmpty()) return null
        val values = points.map { it.value }
        return ChartSeries(kind, points, series.intervalSeconds, average(values), values.min(), values.max())
    }

    /**
     * The pace curve's average: the session's own average pace (time over distance, the value the
     * header shows), or without a distance the time-weighted average of the readings. A plain mean
     * of paces would weigh slow stretches too much.
     */
    private fun averagePace(paces: List<Double>): Double =
        SportProfiles.averagePace(session.summary.durationSeconds, session.summary.distanceMeters)
            ?: (paces.size / paces.sumOf { 1.0 / it })

    private fun buildSplits(): List<SplitRow> {
        if (session.series.kmSplitSeconds.isEmpty()) return emptyList()
        val laps = SessionLaps.of(session).filter { it.durationSeconds > 0 && it.distanceMeters >= MIN_SPLIT_METERS }
        val paces = laps.map { lap -> lap.durationSeconds * 1000.0 / lap.distanceMeters }
        val fastest = laps.indices.filter { laps[it].trigger == LapTrigger.DISTANCE }.minByOrNull { paces[it] }
        val fastestPace = fastest?.let { paces[it] } ?: paces.minOrNull()
        return laps.mapIndexed { i, lap ->
            SplitRow(
                number = i + 1,
                startOffsetSeconds = lap.startOffsetSeconds,
                durationSeconds = lap.durationSeconds,
                distanceMeters = lap.distanceMeters,
                paceSecondsPerKm = paces[i],
                avgHeartRateBpm = lap.avgHeartRateBpm,
                isPartial = lap.trigger != LapTrigger.DISTANCE,
                isFastest = i == fastest,
                relativeSpeed = fastestPace?.let { (it / paces[i]).coerceIn(0.0, 1.0) } ?: 0.0,
                endOffsetSeconds = lap.endOffsetSeconds,
            )
        }
    }

    /** The laps a file recorded, numbered as the file counts them; a lap without distance has no pace. */
    private fun buildLapRows(): List<SplitRow> {
        val laps = SessionLaps.of(session).filter { it.durationSeconds > 0 }
        val paces = laps.map { lap -> if (lap.distanceMeters >= 1.0) lap.durationSeconds * 1000.0 / lap.distanceMeters else null }
        val fastest = laps.indices.filter { paces[it] != null && laps[it].distanceMeters >= MIN_SPLIT_METERS }.minByOrNull { paces[it]!! }
        val fastestPace = fastest?.let { paces[it] }
        return laps.mapIndexed { i, lap ->
            SplitRow(
                number = lap.index + 1,
                startOffsetSeconds = lap.startOffsetSeconds,
                durationSeconds = lap.durationSeconds,
                distanceMeters = lap.distanceMeters,
                paceSecondsPerKm = paces[i],
                avgHeartRateBpm = lap.avgHeartRateBpm,
                isPartial = false,
                isFastest = i == fastest,
                relativeSpeed = paces[i]?.let { pace -> fastestPace?.let { (it / pace).coerceIn(0.0, 1.0) } } ?: 0.0,
                endOffsetSeconds = lap.endOffsetSeconds,
            )
        }
    }

    private fun buildZones(): List<ZoneShare> {
        val times = session.summary.zoneTimes.asList
        val total = times.sum()
        if (total <= 0) return emptyList()
        val percents = roundedPercents(times)
        return HeartRateZone.entries.mapIndexed { i, zone -> ZoneShare(zone, times[i], times[i].toDouble() / total, percents[i]) }
    }

    companion object {
        /** Paces slower than 30 min/km are standing still, not a pace to plot. */
        const val MAX_PACE = 1800

        /** A remainder after the last full kilometre shorter than this is not worth a row. */
        const val MIN_SPLIT_METERS = 50.0

        /** Whole percentages of [parts] that add up to exactly 100 (largest-remainder rounding). */
        fun roundedPercents(parts: List<Long>): List<Int> {
            val total = parts.sum()
            if (total <= 0) return parts.map { 0 }
            val exact = parts.map { it * 100.0 / total }
            val floors = exact.map { it.toInt() }.toMutableList()
            val missing = 100 - floors.sum()
            exact.indices.sortedByDescending { exact[it] - floors[it] }.take(missing).forEach { floors[it] += 1 }
            return floors
        }
    }
}

/** Binary search for the index whose key is nearest to [target] in an ascending sequence. */
internal inline fun nearestIndex(size: Int, target: Int, key: (Int) -> Int): Int? {
    if (size == 0) return null
    var lo = 0
    var hi = size - 1
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (key(mid) < target) lo = mid + 1 else hi = mid
    }
    if (lo > 0 && abs(key(lo - 1) - target) <= abs(key(lo) - target)) return lo - 1
    return lo
}
