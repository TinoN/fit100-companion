package app.fit100companion.importer

import app.fit100companion.model.AvgFastest
import app.fit100companion.model.AvgMax
import app.fit100companion.model.GpsPoint
import app.fit100companion.model.GpsTrack
import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.RecordedLap
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SessionSummary
import app.fit100companion.model.SportType
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import java.time.Instant
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns one [RecordedActivity], read from a GPX, TCX or FIT file, into a [TrainingSession] in the
 * watch's own units, so an imported run is listed, analysed and exported like a synced one.
 *
 * Only what the file carries, or what follows from it exactly, is filled in. What the file states
 * about the whole activity or its laps (a FIT session, TCX laps) comes first; what it does not
 * state is derived from its samples:
 * - the start is the first timed sample, the session's id the import key made of it;
 * - duration is the time the timer ran, or from the first to the last sample;
 * - distance is the device's own, or measured along the route within each stretch (a jump from
 *   one stretch to the next is not walked);
 * - speed and pace every 5 s are the device's readings, or the distance covered over a short window
 *   around each moment;
 * - heart rate and cadence every 5 s are the latest reading at or before each moment;
 * - laps are the device's own, as recorded, when it marked at least two.
 *
 * Everything else (steps, stride, km splits, heart-rate zones, training effect, VO2max) stays
 * empty: zones need the wearer's own limits and km splits the watch's own reckoning, and no file
 * format carries them in a way this app could take over unchanged. A moment with no recording near
 * it has no reading rather than one carried over a pause.
 */
internal object ActivitySessionBuilder {

    /** Spacing of the derived series, the same as the watch's. */
    const val SERIES_INTERVAL_SECONDS = SessionSeries.DEFAULT_FAST_INTERVAL_SECONDS

    /** Samples further apart than this mark a pause: nothing is derived across the gap. */
    const val MAX_GAP_SECONDS = 30

    /** Half the window pace and speed are measured over, so GPS jitter does not swamp them. */
    const val PACE_HALF_WINDOW_SECONDS = 10

    /** A reading stands for the moments up to this long after it. */
    const val READING_HOLD_SECONDS = 10

    /** The sport code an imported session carries: no watch named one. */
    const val NO_WATCH_SPORT_CODE = -1

    /** Slower than this is standing, not moving (the analysis's 30 min/km limit). */
    private const val MIN_MOVING_SPEED = 1000.0 / 1800

    private const val EARTH_RADIUS_METERS = 6_371_008.8

    /**
     * The session for [activity], or null when it is no recording: fewer than two timed samples
     * and no stated time either (a planned route). [zone] gives the local time for a file that
     * states no UTC offset.
     */
    fun build(activity: RecordedActivity, zone: ZoneId): TrainingSession? {
        val segments = activity.segments
            .map { merged(it.sortedBy(ActivitySample::time)) }
            .filter { it.isNotEmpty() }
            .sortedBy { it.first().time }
        // Stretches may overlap in a hand-edited file; the samples themselves are always in time order.
        val samples = merged(segments.flatten().sortedBy(ActivitySample::time))
        val totals = activity.totals.completedFrom(activity.laps)
        val recorded = samples.size >= 2
        val statedTime = totals.timerSeconds?.takeIf { it > 0 }
        if (!recorded && statedTime == null) return null
        val startInstant = samples.firstOrNull()?.time ?: activity.statedStart ?: activity.laps.firstOrNull()?.start ?: return null

        val start = startInstant.epochSecond
        val offsetOf = { t: Instant -> ((t.toEpochMilli() - start * 1000 + 500) / 1000).toInt() }
        val utcOffset = activity.utcOffsetSeconds ?: zone.rules.getOffset(startInstant).totalSeconds
        val runLike = activity.sport.isRunLike
        // Files count strides on foot; the model counts steps, as the watch does.
        val cadenceUnit = { perMinute: Double -> (if (runLike) perMinute * 2 else perMinute).roundToInt() }

        // The time axis runs from the first sample to the last; a session without samples spans its stated time.
        val elapsed = if (recorded) offsetOf(samples.last().time) else statedTime!!.roundToInt()
        val duration = statedTime?.roundToInt() ?: elapsed
        val timed = samples.map { Timed(offsetOf(it.time), it) }
        val timedSegments = segments.map { seg -> seg.map { Timed(offsetOf(it.time), it) } }

        // The device's own distance where it gives one, else measured along the route.
        val deviceDistance = timedSegments.any { seg -> seg.count { it.sample.distanceMeters != null } >= 2 }
        val runs = if (deviceDistance) deviceRuns(timedSegments) else routeRuns(timedSegments)
        val distance = totals.distanceMeters
            ?: if (deviceDistance) deviceTotal(samples) else runs.sumOf { it.distances.last() }

        val sampleCount = if (recorded) elapsed / SERIES_INTERVAL_SECONDS + 1 else 0
        val deviceSpeed = samples.any { it.speedMetersPerSecond != null }
        val speeds = if (deviceSpeed) {
            readingsAt(timed, sampleCount) { s -> s.speedMetersPerSecond?.let(::speedRaw) }
        } else {
            IntArray(sampleCount) { k -> speedAt(runs, k * SERIES_INTERVAL_SECONDS) }
        }
        val paces = IntArray(sampleCount) { k ->
            val metersPerSecond = WatchUnits.speedMetersPerSecond(speeds[k])
            if (speeds[k] > 0 && metersPerSecond >= MIN_MOVING_SPEED) (1000.0 / metersPerSecond).roundToInt() else 0
        }
        val heartRates = readingsAt(timed, sampleCount) { it.heartRateBpm }
        val cadences = readingsAt(timed, sampleCount) { s -> s.cadence?.let(cadenceUnit) }
        val sampleHeartRates = samples.mapNotNull { it.heartRateBpm }
        val sampleCadences = samples.mapNotNull { s -> s.cadence?.let(cadenceUnit) }

        val avgSpeedRaw = totals.avgSpeedMetersPerSecond?.let(::speedRaw)
            ?: if (duration > 0 && distance > 0) speedRaw(distance / duration) else 0
        val summary = SessionSummary(
            durationSeconds = duration.toLong(),
            distanceMeters = distance.roundToLong(),
            steps = 0,
            calories = (totals.calories ?: 0).toLong(),
            heartRate = HeartRateStats(
                avg = totals.avgHeartRateBpm ?: heartRates.averageOfReadings(),
                max = totals.maxHeartRateBpm ?: sampleHeartRates.maxOrNull() ?: 0,
                min = totals.minHeartRateBpm ?: sampleHeartRates.minOrNull() ?: 0,
            ),
            heartRateIntervalRaw = 0,
            stepFrequency = AvgMax(
                totals.avgCadence?.let(cadenceUnit) ?: cadences.averageOfReadings(),
                totals.maxCadence?.let(cadenceUnit) ?: sampleCadences.maxOrNull() ?: 0,
            ),
            strideLengthCm = AvgMax(0, 0),
            speedRaw = AvgMax(avgSpeedRaw, totals.maxSpeedMetersPerSecond?.let(::speedRaw) ?: speeds.maxOrNull() ?: 0),
            kmPaceSeconds = AvgFastest(if (distance > 0) (duration * 1000.0 / distance).roundToInt() else 0, 0),
            paceSpeedRaw = AvgFastest(0, 0),
            zoneTimes = HeartRateZoneTimes.Zero,
            trainingEffectRaw = 0,
            vo2Max = 0,
        )
        val series = SessionSeries(
            heartRate = sampled(heartRates),
            pace = sampled(paces, speeds.any { it > 0 }),
            cadence = sampled(cadences),
            speed = sampled(speeds),
            // One lap is the whole activity and adds nothing to its totals; laps are kept when the device marked two or more.
            laps = if (activity.laps.size >= 2) laps(activity.laps, offsetOf, elapsed, cadenceUnit) else emptyList(),
        )
        return TrainingSession(
            id = TrainingSession.importedIdFor(start),
            startEpochSecond = start,
            utcOffsetSeconds = utcOffset,
            endEpochSecond = start + elapsed,
            sport = SportType(idoCode = NO_WATCH_SPORT_CODE, kind = activity.sport),
            startType = 0,
            connectedToApp = false,
            summary = summary,
            series = series,
            gpsTrack = track(timed, start, utcOffset),
            recordFormat = RecordFormat.NONE,
            title = activity.title,
            origin = activity.origin,
        )
    }

    /** The positions among [timed] as the session's route, each at its own time; null without any. */
    private fun track(timed: List<Timed>, start: Long, utcOffset: Int): GpsTrack? {
        val positioned = timed.filter { it.sample.hasPosition }
        if (positioned.isEmpty()) return null
        val offsets = positioned.map { it.offset }
        return GpsTrack(
            startEpochSecond = start,
            utcOffsetSeconds = utcOffset,
            intervalSeconds = usualSpacing(offsets),
            points = positioned.map { GpsPoint(it.sample.latitude!!, it.sample.longitude!!, altitudeMeters = it.sample.altitudeMeters) },
            recordFormat = RecordFormat.NONE,
            pointOffsetsSeconds = offsets,
        )
    }

    /** The device's laps on the session's time axis; a lap without a stated end runs to the next one, the last to the end. */
    private fun laps(laps: List<ActivityLap>, offsetOf: (Instant) -> Int, elapsed: Int, cadenceUnit: (Double) -> Int): List<RecordedLap> =
        laps.sortedBy { it.start }.let { sorted ->
            sorted.mapIndexed { i, lap ->
                val from = offsetOf(lap.start).coerceAtLeast(0)
                val to = (lap.end?.let(offsetOf) ?: sorted.getOrNull(i + 1)?.start?.let(offsetOf) ?: elapsed).coerceAtLeast(from)
                RecordedLap(
                    startOffsetSeconds = from,
                    elapsedSeconds = to - from,
                    timerSeconds = lap.timerSeconds?.roundToInt() ?: (to - from),
                    distanceMeters = lap.distanceMeters ?: 0.0,
                    trigger = lap.trigger,
                    avgHeartRateBpm = lap.avgHeartRateBpm ?: 0,
                    maxHeartRateBpm = lap.maxHeartRateBpm ?: 0,
                    avgCadence = lap.avgCadence?.let(cadenceUnit) ?: 0,
                    maxCadence = lap.maxCadence?.let(cadenceUnit) ?: 0,
                    calories = lap.calories ?: 0,
                )
            }
        }

    /** Samples at the same moment as one: each value from the first sample that has it. */
    private fun merged(sorted: List<ActivitySample>): List<ActivitySample> {
        val out = ArrayList<ActivitySample>(sorted.size)
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last == null || last.time != s.time) {
                out += s
                continue
            }
            val position = if (last.hasPosition) last else s
            out[out.lastIndex] = last.copy(
                latitude = position.latitude,
                longitude = position.longitude,
                altitudeMeters = last.altitudeMeters ?: s.altitudeMeters,
                heartRateBpm = last.heartRateBpm ?: s.heartRateBpm,
                cadence = last.cadence ?: s.cadence,
                distanceMeters = last.distanceMeters ?: s.distanceMeters,
                speedMetersPerSecond = last.speedMetersPerSecond ?: s.speedMetersPerSecond,
            )
        }
        return out
    }

    private class Timed(val offset: Int, val sample: ActivitySample)

    /** A stretch of recording without a pause: offsets ascending, [distances] cumulative from its start. */
    private class Run(val offsets: IntArray, val distances: DoubleArray) {
        val start: Int get() = offsets.first()
        val end: Int get() = offsets.last()

        /** Distance covered by [offset], interpolated between the neighbouring samples. */
        fun distanceAt(offset: Int): Double {
            val i = lastAtOrBefore(offset)
            if (i == offsets.lastIndex) return distances[i]
            val a = offsets[i]
            val b = offsets[i + 1]
            val fraction = if (b > a) (offset - a).toDouble() / (b - a) else 0.0
            return distances[i] + fraction * (distances[i + 1] - distances[i])
        }

        /** Index of the last sample at or before [offset] (0 when all are later). */
        private fun lastAtOrBefore(offset: Int): Int {
            var lo = 0
            var hi = offsets.lastIndex
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (offsets[mid] <= offset) lo = mid else hi = mid - 1
            }
            return lo
        }
    }

    /** Stretches of each segment's positions without a pause, with the distance walked along them. */
    private fun routeRuns(segments: List<List<Timed>>): List<Run> =
        segments.flatMap { seg -> splitAtPauses(seg.filter { it.sample.hasPosition }) }.map { run ->
            val distances = DoubleArray(run.size)
            for (i in 1 until run.size) distances[i] = distances[i - 1] + metersBetween(run[i - 1].sample, run[i].sample)
            Run(IntArray(run.size) { run[it].offset }, distances)
        }

    /** Stretches of each segment's device distances without a pause, measured from each stretch's start. */
    private fun deviceRuns(segments: List<List<Timed>>): List<Run> =
        segments.flatMap { seg -> splitAtPauses(seg.filter { it.sample.distanceMeters != null }) }.map { run ->
            val first = run.first().sample.distanceMeters!!
            val distances = DoubleArray(run.size)
            // A device's distance never goes back; a value that does is held at the furthest so far.
            for (i in run.indices) distances[i] = maxOf(run[i].sample.distanceMeters!! - first, if (i > 0) distances[i - 1] else 0.0)
            Run(IntArray(run.size) { run[it].offset }, distances)
        }

    /** The device's distance over the whole activity: from its first value to its furthest. */
    private fun deviceTotal(samples: List<ActivitySample>): Double {
        val distances = samples.mapNotNull { it.distanceMeters }
        return (distances.max() - distances.first()).coerceAtLeast(0.0)
    }

    private fun splitAtPauses(points: List<Timed>): List<List<Timed>> {
        val runs = mutableListOf<MutableList<Timed>>()
        for (p in points) {
            val current = runs.lastOrNull()
            if (current == null || p.offset - current.last().offset > MAX_GAP_SECONDS) runs += mutableListOf(p) else current += p
        }
        return runs
    }

    /** Speed in raw watch units at [offset]: distance over the window around it within its run, or 0 outside every run. */
    private fun speedAt(runs: List<Run>, offset: Int): Int {
        val run = runs.firstOrNull { offset in it.start..it.end } ?: return 0
        val from = maxOf(run.start, offset - PACE_HALF_WINDOW_SECONDS)
        val to = minOf(run.end, offset + PACE_HALF_WINDOW_SECONDS)
        if (to - from < PACE_HALF_WINDOW_SECONDS / 2) return 0
        return speedRaw((run.distanceAt(to) - run.distanceAt(from)) / (to - from))
    }

    /** For each 5 s moment, the latest reading at or before it within [READING_HOLD_SECONDS], or 0. */
    private fun readingsAt(timed: List<Timed>, count: Int, reading: (ActivitySample) -> Int?): IntArray {
        val readings = timed.mapNotNull { t -> reading(t.sample)?.let { t.offset to it } }
        val out = IntArray(count)
        var i = 0
        for (k in 0 until count) {
            val offset = k * SERIES_INTERVAL_SECONDS
            while (i + 1 < readings.size && readings[i + 1].first <= offset) i++
            val (at, value) = readings.getOrNull(i) ?: break
            if (at <= offset && offset - at <= READING_HOLD_SECONDS) out[k] = value
        }
        return out
    }

    private fun sampled(values: IntArray, any: Boolean = values.any { it > 0 }): SampledSeries =
        if (any) SampledSeries(SERIES_INTERVAL_SECONDS, values.toList()) else SampledSeries.empty(SERIES_INTERVAL_SECONDS)

    private fun IntArray.averageOfReadings(): Int = filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.roundToInt() ?: 0

    /** m/s to the watch's speed unit (hundredths of km/h). */
    private fun speedRaw(metersPerSecond: Double): Int = (metersPerSecond * 3.6 * 100).roundToInt()

    /** The most common spacing between points, at least one second. */
    private fun usualSpacing(offsets: List<Int>): Int =
        offsets.zipWithNext { a, b -> b - a }.filter { it > 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 1

    /** Great-circle distance in metres between two positioned samples (haversine, mean Earth radius). */
    private fun metersBetween(a: ActivitySample, b: ActivitySample): Double {
        val lat1 = Math.toRadians(a.latitude!!)
        val lat2 = Math.toRadians(b.latitude!!)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude!! - a.longitude!!)
        val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
