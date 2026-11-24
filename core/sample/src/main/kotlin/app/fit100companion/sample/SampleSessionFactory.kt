package app.fit100companion.sample

import app.fit100companion.model.AvgFastest
import app.fit100companion.model.AvgMax
import app.fit100companion.model.GpsPoint
import app.fit100companion.model.GpsTrack
import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SessionSummary
import app.fit100companion.model.SportKind
import app.fit100companion.model.SportType
import app.fit100companion.model.TrainingSession
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Builds one complete, internally consistent sample session from a [SamplePlan] entry. */
internal object SampleSessionFactory {
    const val MAX_HEART_RATE = 188
    private const val DT = 5
    private const val GPS_INTERVAL = 3

    /** Sample data has no watch record behind it. */
    private val SAMPLE_FORMAT = RecordFormat(dataType = 0, version = 0)

    fun create(plan: SamplePlan, startLocal: LocalDateTime, zone: ZoneId): TrainingSession {
        val offset = zone.rules.getOffset(startLocal)
        val startEpoch = startLocal.toEpochSecond(offset)
        val rnd = Random(startLocal.toLocalDate().toEpochDay() * 31 + plan.ordinal)
        val duration = plan.minutes * 60 + rnd.nextInt(-40, 41)
        val n = ceil(duration / DT.toDouble()).toInt()
        val cover = IntArray(n) { i -> if (i == n - 1) duration - (n - 1) * DT else DT }

        val hard = BooleanArray(n) { i -> isHard(plan.effort, i * DT, duration) }
        val wobble = SmoothNoise(rnd, scale = 0.05)
        val relSpeed = DoubleArray(n) { i ->
            val t = i * DT
            val ramp = when {
                t < 240 -> 0.86 + 0.14 * t / 240.0
                t > duration - 180 -> 0.88
                else -> 1.0
            }
            val pattern = when (plan.effort) {
                Effort.INTERVALS -> if (hard[i]) 1.22 else 0.8
                else -> 1.0
            }
            ramp * pattern * (1.0 + wobble.next())
        }
        val hasDistance = plan.distanceMeters > 0
        val k = if (hasDistance) plan.distanceMeters / relSpeed.indices.sumOf { relSpeed[it] * cover[it] } else 0.0
        val speed = DoubleArray(n) { relSpeed[it] * k }
        val distance = Cumulative(speed, cover)

        val heartRate = heartRate(plan.effort, hard, relSpeed, rnd)
        val kind = plan.sport
        val onFoot = kind.isRunLike && hasDistance
        val cadence = IntArray(n) { i ->
            if (!onFoot) 0 else {
                val walking = kind != SportKind.OUTDOOR_RUNNING && kind != SportKind.TREADMILL
                val base = if (walking) 90 + 17 * speed[i] else 140 + 10 * speed[i]
                (base + rnd.nextInt(-2, 3)).roundToInt().coerceIn(60, 200)
            }
        }

        val minuteCount = ceil(duration / 60.0).toInt()
        val minutes = List(minuteCount) { m ->
            val from = m * 60
            val to = minOf(duration, from + 60)
            val samples = (from / DT until minOf(n, ceil(to / DT.toDouble()).toInt()))
            val meters = (distance.at(to.toDouble()) - distance.at(from.toDouble())).roundToInt()
            val avgCadence = samples.map { cadence[it] }.average().takeIf { !it.isNaN() } ?: 0.0
            val avgHr = samples.map { heartRate[it] }.average()
            val kcal = max(1.6, (avgHr - 62) * 0.105) * (to - from) / 60.0
            MinuteActivity(steps = (avgCadence * (to - from) / 60.0).roundToInt(), calories = kcal.roundToInt(), distanceMeters = meters)
        }

        val kmSplits = splits(distance, plan.distanceMeters, 1000.0)
        val mileSplits = splits(distance, plan.distanceMeters, 1609.344)
        val steps = minutes.sumOf { it.steps }.toLong()
        val calories = minutes.sumOf { it.calories }.toLong()
        val hrStats = HeartRateStats(heartRate.average().roundToInt(), heartRate.max(), heartRate.min())
        val speedRaw = IntArray(n) { (speed[it] * 360).roundToInt() }
        val avgPace = if (hasDistance) (duration * 1000.0 / plan.distanceMeters).roundToInt() else 0
        val fastestPace = kmSplits.minOrNull() ?: avgPace
        val avgCadence = cadence.filter { it > 0 }.average().takeIf { !it.isNaN() }?.roundToInt() ?: 0
        val stride = if (steps > 0) (plan.distanceMeters * 100.0 / steps).roundToInt() else 0
        val storesRunSeries = onFoot
        val storesSpeed = hasDistance && (kind.isRunLike || kind.isCycling)

        val summary = SessionSummary(
            durationSeconds = duration.toLong(),
            distanceMeters = plan.distanceMeters.toLong(),
            steps = steps,
            calories = calories,
            heartRate = hrStats,
            heartRateIntervalRaw = DT,
            stepFrequency = AvgMax(avgCadence, cadence.maxOrNull() ?: 0),
            strideLengthCm = AvgMax(stride, (stride * 1.18).roundToInt()),
            speedRaw = AvgMax(if (hasDistance) (plan.distanceMeters * 360.0 / duration).roundToInt() else 0, if (storesSpeed) speedRaw.max() else 0),
            kmPaceSeconds = AvgFastest(avgPace, fastestPace),
            paceSpeedRaw = AvgFastest(avgPace, fastestPace),
            zoneTimes = zoneTimes(heartRate, cover),
            trainingEffectRaw = trainingEffectRaw(hrStats.avg, duration),
            vo2Max = plan.vo2Max,
        )
        val series = SessionSeries(
            heartRate = SampledSeries(DT, heartRate.toList()),
            pace = SampledSeries(DT, if (storesRunSeries) speed.map { v -> if (v > 0.3) (1000 / v).roundToInt() else 0 } else emptyList()),
            cadence = SampledSeries(DT, if (storesRunSeries) cadence.toList() else emptyList()),
            speed = SampledSeries(DT, if (storesSpeed) speedRaw.toList() else emptyList()),
            minuteActivity = minutes,
            kmSplitSeconds = kmSplits,
            mileSplitSeconds = mileSplits,
        )
        val track = plan.area?.let { area ->
            val shift = 1 + rnd.nextInt(4)
            SampleRoute.loop(area, plan.distanceMeters.toDouble(), rnd).let { route ->
                val count = (duration - shift) / GPS_INTERVAL + 1
                val jitter = SmoothNoise(rnd, scale = 2.5)
                GpsTrack(
                    startEpochSecond = startEpoch + shift,
                    utcOffsetSeconds = offset.totalSeconds,
                    intervalSeconds = GPS_INTERVAL,
                    points = List(count) { i ->
                        route.at(distance.at((shift + i * GPS_INTERVAL).toDouble()), jitter.next(), jitter.next())
                    },
                    recordFormat = SAMPLE_FORMAT,
                )
            }
        }
        return TrainingSession(
            id = SampleData.ID_PREFIX + startEpoch,
            startEpochSecond = startEpoch,
            utcOffsetSeconds = offset.totalSeconds,
            endEpochSecond = startEpoch + duration,
            sport = SportType(idoCode = -1, kind = kind),
            startType = 0,
            connectedToApp = false,
            summary = summary,
            series = series,
            gpsTrack = track,
            recordFormat = SAMPLE_FORMAT,
            title = plan.title,
        )
    }

    private fun isHard(effort: Effort, t: Int, duration: Int): Boolean = when (effort) {
        // 10 min warm-up, then 3 min hard / 2 min easy.
        Effort.INTERVALS -> t >= 600 && t < duration - 420 && (t - 600) % 300 < 180
        // 40 s on / 20 s off after a 4 min warm-up.
        Effort.BURSTS -> t >= 240 && (t - 240) % 60 < 40
        else -> false
    }

    private fun heartRate(effort: Effort, hard: BooleanArray, relSpeed: DoubleArray, rnd: Random): IntArray {
        val noise = SmoothNoise(rnd, scale = 1.6)
        var hr = 86.0 + rnd.nextInt(-4, 5)
        return IntArray(hard.size) { i ->
            val base = when (effort) {
                Effort.LOW -> 0.47
                Effort.EASY -> 0.71
                Effort.STEADY -> 0.77
                Effort.TEMPO -> 0.85
                Effort.INTERVALS -> if (hard[i]) 0.91 else 0.69
                Effort.BURSTS -> if (hard[i]) 0.79 else 0.6
            }
            val drift = 4.0 * (i * DT) / 1800.0
            val target = base * MAX_HEART_RATE + (relSpeed[i] - 1.0) * 30 + drift
            hr += (target - hr) * (DT / 35.0)
            (hr + noise.next()).roundToInt().coerceIn(45, MAX_HEART_RATE + 2)
        }
    }

    private fun zoneTimes(heartRate: IntArray, cover: IntArray): HeartRateZoneTimes {
        val zones = LongArray(5)
        heartRate.forEachIndexed { i, hr ->
            val fraction = hr.toDouble() / MAX_HEART_RATE
            val zone = when {
                fraction < 0.5 -> return@forEachIndexed
                fraction < 0.6 -> 0
                fraction < 0.7 -> 1
                fraction < 0.8 -> 2
                fraction < 0.9 -> 3
                else -> 4
            }
            zones[zone] += cover[i].toLong()
        }
        return HeartRateZoneTimes(zones[0], zones[1], zones[2], zones[3], zones[4])
    }

    private fun trainingEffectRaw(avgHr: Int, duration: Int): Int {
        val intensity = avgHr.toDouble() / MAX_HEART_RATE
        val effect = ((intensity - 0.5) * 11.0 * sqrt(duration / 2400.0) + 0.8).coerceIn(0.4, 4.8)
        return (effect * 10).roundToInt()
    }

    /** Seconds for each completed [unitMeters], from the cumulative distance. */
    private fun splits(distance: Cumulative, totalMeters: Int, unitMeters: Double): List<Int> {
        val count = (totalMeters / unitMeters).toInt()
        var previous = 0L
        return (1..count).map { k ->
            val t = distance.timeAt(k * unitMeters).roundToLong()
            (t - previous).toInt().also { previous = t }
        }
    }
}

/** Cumulative distance of a piecewise constant speed. */
internal class Cumulative(private val speed: DoubleArray, private val cover: IntArray) {
    private val starts = IntArray(speed.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + cover[i - 1] }
    private val totals = DoubleArray(speed.size + 1).also { for (i in speed.indices) it[i + 1] = it[i] + speed[i] * cover[i] }

    fun at(seconds: Double): Double {
        if (seconds <= 0 || speed.isEmpty()) return 0.0
        val found = starts.binarySearch(seconds.toInt())
        val i = if (found >= 0) found else -found - 2
        val within = (seconds - starts[i]).coerceAtMost(cover[i].toDouble())
        return totals[i] + speed[i] * within
    }

    /**
     * First time the distance reaches [meters]; a distance at the very end is reached at the end.
     * The speeds of a session exactly 5 km long can add up to a rounding error short of 5000 m, and
     * its last whole kilometre still ends with the session.
     */
    fun timeAt(meters: Double): Double {
        if (speed.isEmpty()) return 0.0
        val target = meters.coerceAtMost(totals.last())
        val i = (0 until speed.size).first { totals[it + 1] >= target }
        return starts[i] + if (speed[i] > 0) (target - totals[i]) / speed[i] else 0.0
    }
}

/** Gently wandering noise around zero (a damped random walk). */
internal class SmoothNoise(private val rnd: Random, private val scale: Double) {
    private var value = 0.0

    fun next(): Double {
        value = value * 0.9 + (rnd.nextDouble() * 2 - 1) * 0.45
        return value * scale
    }
}

/** A closed loop through a [SampleArea], walked by distance along it. */
internal class SampleRoute private constructor(
    private val area: SampleArea,
    private val xs: DoubleArray,
    private val ys: DoubleArray,
    private val lengths: DoubleArray,
) {
    private val perimeter = lengths.last()

    /** Position after [meters] along the loop (repeating), offset by [dx]/[dy] metres of GPS jitter. */
    fun at(meters: Double, dx: Double, dy: Double): GpsPoint {
        val d = ((meters % perimeter) + perimeter) % perimeter
        var i = lengths.indexOfFirst { it > d }.coerceAtLeast(1)
        val f = (d - lengths[i - 1]) / (lengths[i] - lengths[i - 1])
        if (i >= xs.size) i = xs.size - 1
        val x = xs[i - 1] + (xs[i] - xs[i - 1]) * f + dx
        val y = ys[i - 1] + (ys[i] - ys[i - 1]) * f + dy
        val lat = area.latitude + y / METERS_PER_DEGREE
        val lon = area.longitude + x / (METERS_PER_DEGREE * cos(area.latitude * PI / 180))
        return GpsPoint(lat, lon, itemType = 1)
    }

    companion object {
        private const val METERS_PER_DEGREE = 111_320.0
        private const val VERTICES = 720

        fun loop(area: SampleArea, distanceMeters: Double, rnd: Random): SampleRoute {
            val p2 = rnd.nextDouble(2 * PI)
            val p3 = rnd.nextDouble(2 * PI)
            val p5 = rnd.nextDouble(2 * PI)
            val rotation = rnd.nextDouble(PI)
            val squash = 0.62 + rnd.nextDouble(0.2)
            val unitX = DoubleArray(VERTICES + 1)
            val unitY = DoubleArray(VERTICES + 1)
            for (v in 0..VERTICES) {
                val theta = 2 * PI * v / VERTICES
                val r = 1 + 0.16 * sin(2 * theta + p2) + 0.09 * sin(3 * theta + p3) + 0.04 * sin(5 * theta + p5)
                val x = r * cos(theta)
                val y = r * sin(theta) * squash
                unitX[v] = x * cos(rotation) - y * sin(rotation)
                unitY[v] = x * sin(rotation) + y * cos(rotation)
            }
            var unitLength = 0.0
            for (v in 1..VERTICES) unitLength += hypot(unitX[v] - unitX[v - 1], unitY[v] - unitY[v - 1])
            val extent = (0..VERTICES).maxOf { hypot(unitX[it], unitY[it]) }
            var laps = 1
            while (distanceMeters / laps / unitLength * extent > area.maxRadiusMeters) laps++
            val scale = distanceMeters / laps / unitLength
            val xs = DoubleArray(VERTICES + 1) { unitX[it] * scale }
            val ys = DoubleArray(VERTICES + 1) { unitY[it] * scale }
            val lengths = DoubleArray(VERTICES + 1)
            for (v in 1..VERTICES) lengths[v] = lengths[v - 1] + hypot(xs[v] - xs[v - 1], ys[v] - ys[v - 1])
            return SampleRoute(area, xs, ys, lengths)
        }

        private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)
    }
}
