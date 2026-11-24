package app.fit100companion.sample

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TrainingSession
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/** Daily totals and health readings for sample mode, consistent with the sample sessions. */
internal object SampleDaily {
    private const val ITEM_MINUTES = 15
    private const val ITEMS_PER_DAY = 24 * 60 / ITEM_MINUTES

    /**
     * Activity of [date]. For today, pass the current time as [until]: only the part of the
     * day already passed is counted.
     */
    fun activity(date: LocalDate, until: LocalTime?, sessions: List<TrainingSession>): DailyActivity {
        val rnd = Random(date.toEpochDay() * 7 + 1)
        val ofDay = sessions.filter { it.startLocal.toLocalDate() == date }
        val everydaySteps = 4_800 + rnd.nextInt(5_200)
        val dayShare = until?.let { ((it.toSecondOfDay() - 6 * 3600) / (16.0 * 3600)).coerceIn(0.12, 1.0) } ?: 1.0
        val baseSteps = (everydaySteps * dayShare).roundToLong()
        val sessionSteps = ofDay.sumOf { it.summary.steps }
        val steps = baseSteps + sessionSteps
        val sessionMeters = ofDay.sumOf { it.summary.distanceMeters.takeIf { _ -> it.sport.kind.isRunLike } ?: 0L }
        val distance = (baseSteps * 0.74).roundToLong() + sessionMeters
        val calories = ((160 + rnd.nextInt(140)) * dayShare).roundToLong() + (baseSteps * 0.032).roundToLong() + ofDay.sumOf { it.summary.calories }
        val active = ((22 + rnd.nextInt(38)) * 60 * dayShare).roundToLong() + ofDay.sumOf { it.summary.durationSeconds }
        return DailyActivity(
            date = date.toString(),
            steps = steps,
            calories = calories,
            distanceMeters = distance,
            activeSeconds = active,
            itemIntervalMinutes = ITEM_MINUTES,
            items = items(baseSteps, ofDay, until, rnd),
        )
    }

    /** Spreads everyday steps over waking hours and adds each session at its own time. */
    private fun items(baseSteps: Long, sessions: List<TrainingSession>, until: LocalTime?, rnd: Random): List<MinuteActivity> {
        val lastItem = until?.let { it.toSecondOfDay() / (ITEM_MINUTES * 60) } ?: (ITEMS_PER_DAY - 1)
        val weights = DoubleArray(ITEMS_PER_DAY) { i ->
            val hour = i * ITEM_MINUTES / 60.0
            if (i > lastItem || hour < 6.5 || hour > 22.5) 0.0
            else 0.4 + bump(hour, 8.2) + bump(hour, 12.6) + bump(hour, 17.8) + rnd.nextDouble(0.3)
        }
        val total = weights.sum().takeIf { it > 0 } ?: 1.0
        val steps = LongArray(ITEMS_PER_DAY) { (baseSteps * weights[it] / total).roundToLong() }
        val distance = LongArray(ITEMS_PER_DAY) { (steps[it] * 0.74).roundToLong() }
        val calories = LongArray(ITEMS_PER_DAY) { (steps[it] * 0.032).roundToLong() }
        for (session in sessions) {
            val startItem = session.startLocal.toLocalTime().toSecondOfDay() / (ITEM_MINUTES * 60)
            session.series.minuteActivity.forEachIndexed { m, minute ->
                val item = (startItem + m / ITEM_MINUTES).coerceAtMost(ITEMS_PER_DAY - 1)
                steps[item] += minute.steps.toLong()
                distance[item] += minute.distanceMeters.toLong()
                calories[item] += minute.calories.toLong()
            }
        }
        return List(ITEMS_PER_DAY) { MinuteActivity(steps[it].toInt(), calories[it].toInt(), distance[it].toInt()) }
    }

    private fun bump(hour: Double, center: Double): Double = 1.4 * exp(-(hour - center) * (hour - center) / 0.8)

    fun health(date: LocalDate, isToday: Boolean, sessions: List<TrainingSession>): DailyHealth {
        val rnd = Random(date.toEpochDay() * 13 + 5)
        val fallAsleep = 1_380 + rnd.nextInt(-55, 50)
        val wakeUp = 405 + rnd.nextInt(-35, 50)
        val inBed = 1_440 - fallAsleep + wakeUp
        val awake = 8 + rnd.nextInt(26)
        val asleep = inBed - awake
        val deep = (asleep * (0.15 + rnd.nextDouble(0.07))).roundToInt()
        val rem = (asleep * (0.19 + rnd.nextDouble(0.07))).roundToInt()
        val resting = 51 + rnd.nextInt(7)
        val sessionMax = sessions.filter { it.startLocal.toLocalDate() == date }.maxOfOrNull { it.summary.heartRate.max }
        val everydayMax = 104 + rnd.nextInt(if (isToday) 8 else 22)
        val hasSpo2 = rnd.nextInt(100) < 86
        return DailyHealth(
            date = date.toString(),
            sleep = SleepSummary(
                fallAsleepMinuteOfDay = fallAsleep,
                wakeUpMinuteOfDay = wakeUp,
                deepMinutes = deep,
                lightMinutes = asleep - deep - rem,
                remMinutes = rem,
                awakeMinutes = awake,
            ),
            heartRate = DailyHeartRate(restingBpm = resting, minBpm = resting - 3 - rnd.nextInt(3), maxBpm = maxOf(everydayMax, sessionMax ?: 0)),
            stress = DailyStress(average = 23 + rnd.nextInt(20), min = 4 + rnd.nextInt(9), max = 58 + rnd.nextInt(29)),
            spo2 = if (hasSpo2) DailySpo2(latestPercent = 95 + rnd.nextInt(5), minPercent = 92 + rnd.nextInt(3), maxPercent = 99) else null,
        )
    }
}
