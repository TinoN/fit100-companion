package app.fit100companion.model

import java.time.LocalDateTime
import java.time.ZoneOffset

/** Synthetic, fully populated sessions for tests. Values are realistic but invented. */
object SampleSessions {
    /** 2015-11-14 07:30:00 at UTC+01:00. */
    val START_LOCAL: LocalDateTime = LocalDateTime.of(2015, 11, 14, 7, 30, 0)
    const val UTC_OFFSET_SECONDS = 3600
    val START_EPOCH: Long = START_LOCAL.toEpochSecond(ZoneOffset.ofTotalSeconds(UTC_OFFSET_SECONDS))

    const val RUN_DURATION = 1530
    const val RUN_DISTANCE = 4200
    val RUN_KM_SPLITS = listOf(360, 355, 350, 345)

    /** Index of a deliberate heart-rate dropout (value 0) in [outdoorRun]. */
    const val HR_GAP_INDEX = 7

    /** A 25:30 outdoor run of 4.2 km with all series and a GPS track (starts 2 s late, 3 s interval). */
    fun outdoorRun(
        sport: SportType = SportType(idoCode = 1, kind = SportKind.OUTDOOR_RUNNING),
        gpsShiftSeconds: Int = 2,
        gpsIntervalSeconds: Int = 3,
    ): TrainingSession {
        val fast = RUN_DURATION / 5 + 1
        val hr = List(fast) { i -> if (i == HR_GAP_INDEX) 0 else 120 + (i % 45) }
        val pace = List(fast) { i -> 340 + (i % 30) }
        val cadence = List(fast) { i -> 160 + (i % 11) }
        val speed = List(fast) { i -> 1000 + (i % 80) }
        val minutes = minuteActivity(RUN_DURATION, RUN_DISTANCE, stepsPerMinute = 165, caloriesPerMinute = 12)
        val gpsCount = (RUN_DURATION - gpsShiftSeconds) / gpsIntervalSeconds + 1
        val track = GpsTrack(
            startEpochSecond = START_EPOCH + gpsShiftSeconds,
            utcOffsetSeconds = UTC_OFFSET_SECONDS,
            intervalSeconds = gpsIntervalSeconds,
            points = List(gpsCount) { i ->
                GpsPoint(latitude = 47.0012 + i * 0.000021, longitude = 9.0034 - i * 0.000017, itemType = if (i == 0) 0 else 1)
            },
            recordFormat = RecordFormat(dataType = 0x05, version = 1),
        )
        return TrainingSession(
            id = TrainingSession.idFor(START_EPOCH),
            startEpochSecond = START_EPOCH,
            utcOffsetSeconds = UTC_OFFSET_SECONDS,
            endEpochSecond = START_EPOCH + RUN_DURATION,
            sport = sport,
            startType = 1,
            connectedToApp = true,
            summary = SessionSummary(
                durationSeconds = RUN_DURATION.toLong(),
                distanceMeters = RUN_DISTANCE.toLong(),
                steps = 4207,
                calories = 311,
                heartRate = HeartRateStats(avg = 142, max = 164, min = 96),
                heartRateIntervalRaw = 0,
                stepFrequency = AvgMax(avg = 165, max = 181),
                strideLengthCm = AvgMax(avg = 99, max = 121),
                speedRaw = AvgMax(avg = 988, max = 1240),
                kmPaceSeconds = AvgFastest(avg = 364, fastest = 345),
                paceSpeedRaw = AvgFastest(avg = 364, fastest = 290),
                zoneTimes = HeartRateZoneTimes(warmUp = 120, fatBurning = 300, aerobic = 700, anaerobic = 350, extreme = 60),
                trainingEffectRaw = 32,
                vo2Max = 47,
            ),
            series = SessionSeries(
                heartRate = SampledSeries(5, hr),
                pace = SampledSeries(5, pace),
                cadence = SampledSeries(5, cadence),
                speed = SampledSeries(5, speed),
                minuteActivity = minutes,
                kmSplitSeconds = RUN_KM_SPLITS,
                mileSplitSeconds = listOf(580, 571),
                intervals = listOf(
                    IntervalPhase(stageType = 1, repeatCount = 2, values = listOf(IntervalValue(1, 300), IntervalValue(2, 1000))),
                ),
            ),
            gpsTrack = track,
            recordFormat = RecordFormat(dataType = 0x04, version = 0x20),
        )
    }

    /** A 20-minute treadmill session without GPS. */
    fun treadmillRun(): TrainingSession {
        val run = outdoorRun(sport = SportType(idoCode = 2, kind = SportKind.TREADMILL))
        val duration = 1200
        val fast = duration / 5
        return run.copy(
            id = TrainingSession.idFor(START_EPOCH + 86_400),
            startEpochSecond = START_EPOCH + 86_400,
            endEpochSecond = START_EPOCH + 86_400 + duration,
            summary = run.summary.copy(durationSeconds = duration.toLong(), distanceMeters = 3000, steps = 3300, calories = 240),
            series = run.series.copy(
                heartRate = SampledSeries(5, List(fast) { 130 + it % 20 }),
                pace = SampledSeries(5, List(fast) { 400 }),
                cadence = SampledSeries(5, List(fast) { 165 }),
                speed = SampledSeries(5, List(fast) { 900 }),
                minuteActivity = minuteActivity(duration, 3000, stepsPerMinute = 165, caloriesPerMinute = 12),
                kmSplitSeconds = listOf(400, 400, 400),
                mileSplitSeconds = emptyList(),
                intervals = emptyList(),
            ),
            gpsTrack = null,
        )
    }

    /** A yoga session: heart rate only, no distance, no splits, no GPS. */
    fun yoga(): TrainingSession {
        val run = outdoorRun(sport = SportType(idoCode = 30, kind = SportKind.YOGA))
        val duration = 900
        return run.copy(
            summary = run.summary.copy(
                durationSeconds = duration.toLong(), distanceMeters = 0, steps = 0, calories = 90,
                stepFrequency = AvgMax(0, 0), strideLengthCm = AvgMax(0, 0), speedRaw = AvgMax(0, 0),
                kmPaceSeconds = AvgFastest(0, 0), paceSpeedRaw = AvgFastest(0, 0), vo2Max = 0, trainingEffectRaw = 0,
            ),
            endEpochSecond = START_EPOCH + duration,
            series = SessionSeries(heartRate = SampledSeries(5, List(duration / 5) { 85 + it % 10 })),
            gpsTrack = null,
        )
    }

    private fun minuteActivity(duration: Int, distance: Int, stepsPerMinute: Int, caloriesPerMinute: Int): List<MinuteActivity> {
        val count = (duration + 59) / 60
        val perMinute = distance / count
        return List(count) { i ->
            val meters = if (i == count - 1) distance - perMinute * (count - 1) else perMinute
            MinuteActivity(steps = stepsPerMinute, calories = caloriesPerMinute, distanceMeters = meters)
        }
    }
}
