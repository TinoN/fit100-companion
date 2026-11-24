package app.fit100companion.insights

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** One day of the training calendar. */
data class CalendarDay(
    val date: LocalDate,
    /** The day's workouts and meditation sits, earliest first. */
    val sessions: List<SessionOverview>,
    /**
     * Progress towards each daily goal, as on the dashboard, or null when the phone holds no daily
     * activity and no sleep for the day: then nothing is known, which is not the same as nothing done.
     */
    val goals: List<GoalProgress>?,
) {
    val hasWorkout: Boolean get() = sessions.isNotEmpty()

    /** The day's workouts, without its meditation sits. */
    val workouts: List<SessionOverview> get() = sessions.filter { it.sportKind != SportKind.MEDITATION }

    /** The day's meditation sits. */
    val meditations: List<SessionOverview> get() = sessions.filter { it.sportKind == SportKind.MEDITATION }

    val goalsReached: Int get() = goals?.count { it.reached } ?: 0

    /** Time spent in the day's workouts; meditation sits count apart. */
    val trainingSeconds: Long get() = workouts.sumOf { it.durationSeconds }
}

/** What a month's workouts add up to, and apart from them its meditation sits. */
data class MonthTotals(
    val workouts: Int,
    val durationSeconds: Long,
    val distanceMeters: Long,
    val meditations: Int = 0,
    val meditationSeconds: Long = 0,
)

/** A month of training history: every day with its workouts and daily-goal progress. */
data class CalendarMonth(
    val month: YearMonth,
    /** Every day of the month, the 1st first. */
    val days: List<CalendarDay>,
) {
    val totals: MonthTotals
        get() = MonthTotals(
            workouts = days.sumOf { it.workouts.size },
            durationSeconds = days.sumOf { it.trainingSeconds },
            distanceMeters = days.sumOf { day -> day.workouts.sumOf { it.distanceMeters } },
            meditations = days.sumOf { it.meditations.size },
            meditationSeconds = days.sumOf { day -> day.meditations.sumOf { it.durationSeconds } },
        )

    fun day(date: LocalDate): CalendarDay? = if (YearMonth.from(date) == month) days[date.dayOfMonth - 1] else null

    /**
     * The month laid out in weeks that start on [firstDayOfWeek], as a calendar shows it; the
     * places before the 1st and after the last day are null.
     */
    fun weeks(firstDayOfWeek: DayOfWeek): List<List<CalendarDay?>> {
        val leading = Math.floorMod(month.atDay(1).dayOfWeek.value - firstDayOfWeek.value, 7)
        val cells = List<CalendarDay?>(leading) { null } + days
        return cells.chunked(7).map { week -> week + List(7 - week.size) { null } }
    }
}

object Calendars {
    /**
     * Builds [month] from the sessions, daily activity and health on the phone. A session belongs
     * to the day it started on, in the local time the watch was running on.
     */
    fun month(
        month: YearMonth,
        sessions: List<SessionOverview>,
        activity: List<DailyActivity>,
        health: List<DailyHealth>,
        goals: DailyGoals,
    ): CalendarMonth {
        val sessionsByDate = sessions
            .filter { YearMonth.from(it.startLocal) == month }
            .sortedBy { it.startEpochSecond }
            .groupBy { it.startLocal.toLocalDate() }
        val activityByDate = activity.associateBy { LocalDate.parse(it.date) }
        val healthByDate = health.associateBy { LocalDate.parse(it.date) }
        val days = (1..month.lengthOfMonth()).map { dayOfMonth ->
            val date = month.atDay(dayOfMonth)
            val dayActivity = activityByDate[date]
            val dayHealth = healthByDate[date]
            val known = dayActivity != null || dayHealth?.sleep != null
            CalendarDay(
                date = date,
                sessions = sessionsByDate[date].orEmpty(),
                goals = if (known) Dashboards.progress(dayActivity, dayHealth, goals) else null,
            )
        }
        return CalendarMonth(month, days)
    }
}
