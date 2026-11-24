package app.fit100companion.insights

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TimedReading
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** The daily goals the Fit100 M supports. */
enum class GoalKind { STEPS, CALORIES, DISTANCE, ACTIVE_TIME, SLEEP }

/** Daily targets. Units: steps, kcal, metres, minutes, minutes. */
data class DailyGoals(
    val steps: Long = 8_000,
    val calories: Long = 400,
    val distanceMeters: Long = 5_000,
    val activeMinutes: Long = 45,
    val sleepMinutes: Long = 480,
) {
    fun target(kind: GoalKind): Long = when (kind) {
        GoalKind.STEPS -> steps
        GoalKind.CALORIES -> calories
        GoalKind.DISTANCE -> distanceMeters
        GoalKind.ACTIVE_TIME -> activeMinutes
        GoalKind.SLEEP -> sleepMinutes
    }
}

/** Today's value towards one goal, in the goal's unit. */
data class GoalProgress(val kind: GoalKind, val current: Long, val target: Long) {
    /** Share of the goal reached, 0..1 (capped; [reached] tells whether it was met). */
    val fraction: Float get() = if (target <= 0) 0f else (current.toFloat() / target).coerceIn(0f, 1f)

    val reached: Boolean get() = target > 0 && current >= target
}

/** Steps of one day for the week strip. */
data class DaySteps(val date: LocalDate, val steps: Long, val goalReached: Boolean)

/** The day's heart rate: the watch's own resting value, the day's highest, the week's resting average and the day's timed readings. */
data class HeartRateCard(
    val restingBpm: Int?,
    val maxBpm: Int?,
    val weekRestingAvgBpm: Int?,
    val samples: List<TimedReading> = emptyList(),
)

/** The last night in the week up to the day shown, which ended on the morning of [date], and the week's average. */
data class SleepCard(val lastNight: SleepSummary, val weekAvgAsleepMinutes: Int?, val date: LocalDate)

data class StressCard(val day: DailyStress, val weekAvg: Int?)

data class Spo2Card(val latest: DailySpo2, val date: LocalDate)

/**
 * Everything the home screen shows for one day. A health card is null when the watch has not
 * measured that value in the week up to that day; the screen then leaves it out, or for sleep,
 * says how a night gets there.
 */
data class DashboardState(
    /** The day shown: today, or an earlier day the user moved back to. */
    val date: LocalDate,
    val goals: List<GoalProgress>,
    /** Seven days of steps, oldest first, one of them [date]. */
    val week: List<DaySteps>,
    val recent: List<SessionOverview>,
    val heartRate: HeartRateCard?,
    val sleep: SleepCard?,
    val stress: StressCard?,
    val spo2: Spo2Card?,
    /** VO2max across workouts, or null when the watch gave no estimate with any of them. */
    val vo2Max: Vo2MaxTrend? = null,
)

object Dashboards {
    const val RECENT_COUNT = 6
    private const val WEEK_DAYS = 7L

    /**
     * The dashboard of [day]: its goal progress and health, each health card with the week up to
     * [day]. The week of steps ends on [weekEnd] and must hold [day]; see [DashboardDays.weekEnd].
     * The recent workouts and the VO2max trend do not depend on the day.
     */
    fun build(
        day: LocalDate,
        activity: List<DailyActivity>,
        health: List<DailyHealth>,
        sessions: List<SessionOverview>,
        goals: DailyGoals = DailyGoals(),
        weekEnd: LocalDate = day,
    ): DashboardState {
        require(!day.isAfter(weekEnd) && day.isAfter(weekEnd.minusDays(WEEK_DAYS))) { "the week ending $weekEnd does not hold $day" }
        val activityByDate = activity.associateBy { LocalDate.parse(it.date) }
        val healthByDate = health.associateBy { LocalDate.parse(it.date) }
        val weekDates = sevenDaysTo(weekEnd)
        val weekHealth = sevenDaysTo(day).mapNotNull { healthByDate[it] }
        val dayHealth = healthByDate[day]

        val progress = progress(activityByDate[day], dayHealth, goals)

        val week = weekDates.map { date ->
            val steps = activityByDate[date]?.steps ?: 0
            DaySteps(date, steps, steps >= goals.steps)
        }

        val heartRate = dayHealth?.heartRate.let { hr ->
            val weekResting = weekHealth.mapNotNull { it.heartRate?.restingBpm }.averageOrNull()
            if (hr == null && weekResting == null) null else HeartRateCard(hr?.restingBpm, hr?.maxBpm, weekResting, hr?.samples.orEmpty())
        }

        val sleep = weekHealth.lastOrNull { it.sleep != null }?.let { last ->
            SleepCard(last.sleep!!, weekHealth.mapNotNull { it.sleep?.asleepMinutes }.averageOrNull(), LocalDate.parse(last.date))
        }

        val stress = dayHealth?.stress?.let { stress ->
            StressCard(stress, weekHealth.mapNotNull { it.stress?.average }.averageOrNull())
        }

        val spo2 = weekHealth.lastOrNull { it.spo2 != null }?.let { Spo2Card(it.spo2!!, LocalDate.parse(it.date)) }

        return DashboardState(
            date = day,
            goals = progress,
            week = week,
            recent = sessions.sortedByDescending { it.startEpochSecond }.take(RECENT_COUNT),
            heartRate = heartRate,
            sleep = sleep,
            stress = stress,
            spo2 = spo2,
            vo2Max = Vo2MaxTrends.build(sessions),
        )
    }

    /**
     * One day's progress towards each goal, in [GoalKind] order: activity from the day's totals,
     * sleep from the night that ended on the day. Missing data counts as nothing done.
     */
    fun progress(day: DailyActivity?, health: DailyHealth?, goals: DailyGoals): List<GoalProgress> = listOf(
        GoalProgress(GoalKind.STEPS, day?.steps ?: 0, goals.steps),
        GoalProgress(GoalKind.CALORIES, day?.calories ?: 0, goals.calories),
        GoalProgress(GoalKind.DISTANCE, day?.distanceMeters ?: 0, goals.distanceMeters),
        GoalProgress(GoalKind.ACTIVE_TIME, (day?.activeSeconds ?: 0) / 60, goals.activeMinutes),
        GoalProgress(GoalKind.SLEEP, health?.sleep?.asleepMinutes?.toLong() ?: 0, goals.sleepMinutes),
    )

    private fun sevenDaysTo(last: LocalDate): List<LocalDate> = (WEEK_DAYS - 1 downTo 0).map { last.minusDays(it) }

    private fun List<Int>.averageOrNull(): Int? = if (isEmpty()) null else average().roundToInt()
}

/**
 * The days the dashboard can move between: from the first day the phone holds anything for
 * (daily activity, health, a night, a workout or a meditation sit), up to today. Today is always
 * among them, as the day the dashboard opens on; days still ahead never are. Moving between days
 * only reads what is on the phone.
 */
data class DashboardDays(val first: LocalDate, val today: LocalDate) {
    init {
        require(!first.isAfter(today)) { "the first day $first is after today $today" }
    }

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(first) && !date.isAfter(today)

    /** The day before [day], or null when nothing earlier is held. */
    fun previous(day: LocalDate): LocalDate? = day.minusDays(1).takeIf { it in this }

    /** The day after [day], or null when [day] is today. */
    fun next(day: LocalDate): LocalDate? = day.plusDays(1).takeIf { it in this }

    /** [day] if it can be shown, otherwise the nearest day that can. */
    fun nearest(day: LocalDate): LocalDate = day.coerceIn(first, today)

    /**
     * The last day of the week of steps that holds [day]. Weeks are counted back from today:
     * the current one ends today, the one before it seven days earlier, and so on, so the week
     * stays in place while the user moves within it and turns over as a whole.
     */
    fun weekEnd(day: LocalDate): LocalDate {
        val back = ChronoUnit.DAYS.between(nearest(day), today)
        return today.minusDays(back / 7 * 7)
    }

    companion object {
        /**
         * The days [activity], [health] and [sessions] reach back to, up to [today]: a workout or
         * meditation sit counts for the day it began, so every day with something to show is reachable.
         */
        fun of(today: LocalDate, activity: List<DailyActivity>, health: List<DailyHealth>, sessions: List<SessionOverview> = emptyList()): DashboardDays {
            val first = (activity.map { LocalDate.parse(it.date) } + health.map { LocalDate.parse(it.date) } + sessions.map { it.startLocal.toLocalDate() }).minOrNull()
            return DashboardDays(if (first != null && first.isBefore(today)) first else today, today)
        }
    }
}
