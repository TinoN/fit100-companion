package app.fit100companion.insights

import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import java.time.LocalDate
import java.time.YearMonth

/** Which days the activity list shows. */
sealed interface DateFilter {
    /** The inclusive range of local dates, or null for no limit. */
    fun resolve(today: LocalDate): ClosedRange<LocalDate>?

    data object AllTime : DateFilter {
        override fun resolve(today: LocalDate): ClosedRange<LocalDate>? = null
    }

    /** Only today. */
    data object Today : DateFilter {
        override fun resolve(today: LocalDate): ClosedRange<LocalDate> = today..today
    }

    /** The last [days] days including today. */
    data class LastDays(val days: Int) : DateFilter {
        init {
            require(days > 0) { "days must be positive, was $days" }
        }

        override fun resolve(today: LocalDate): ClosedRange<LocalDate> = today.minusDays(days - 1L)..today
    }

    data object ThisMonth : DateFilter {
        override fun resolve(today: LocalDate): ClosedRange<LocalDate> = today.withDayOfMonth(1)..today
    }

    data object ThisYear : DateFilter {
        override fun resolve(today: LocalDate): ClosedRange<LocalDate> = today.withDayOfYear(1)..today
    }

    /** A range the user picked; the ends may come in either order. */
    data class Between(val from: LocalDate, val to: LocalDate) : DateFilter {
        override fun resolve(today: LocalDate): ClosedRange<LocalDate> = minOf(from, to)..maxOf(from, to)
    }
}

/** Sport and date filters of the activity list. An empty sport set means every sport. */
data class ActivityFilter(
    val sports: Set<SportKind> = emptySet(),
    val dates: DateFilter = DateFilter.AllTime,
) {
    fun apply(sessions: List<SessionOverview>, today: LocalDate): List<SessionOverview> {
        val range = dates.resolve(today)
        return sessions.filter { s ->
            (sports.isEmpty() || s.sportKind in sports) && (range == null || s.startLocal.toLocalDate() in range)
        }
    }

    fun toggle(sport: SportKind): ActivityFilter = copy(sports = if (sport in sports) sports - sport else sports + sport)
}

/** Totals over a list of sessions. */
data class PeriodSummary(
    val count: Int,
    val durationSeconds: Long,
    val distanceMeters: Long,
    val calories: Long,
) {
    companion object {
        fun of(sessions: List<SessionOverview>) = PeriodSummary(
            count = sessions.size,
            durationSeconds = sessions.sumOf { it.durationSeconds },
            distanceMeters = sessions.sumOf { it.distanceMeters },
            calories = sessions.sumOf { it.calories },
        )
    }
}

/** A month heading in the activity list with the sessions of that month, newest first. */
data class MonthGroup(val month: YearMonth, val sessions: List<SessionOverview>)

object ActivityLists {
    /** Sports that occur in [sessions], most frequent first, ties in the watch's own order. */
    fun sportsIn(sessions: List<SessionOverview>): List<SportKind> =
        sessions.groupingBy { it.sportKind }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<SportKind, Int>> { it.value }.thenBy { it.key.ordinal })
            .map { it.key }

    /** Sessions grouped by month, newest month and newest session first. */
    fun byMonth(sessions: List<SessionOverview>): List<MonthGroup> =
        sessions.sortedByDescending { it.startEpochSecond }
            .groupBy { YearMonth.from(it.startLocal) }
            .map { (month, items) -> MonthGroup(month, items) }
}
