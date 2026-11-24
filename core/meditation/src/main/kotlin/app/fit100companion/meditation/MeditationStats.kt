package app.fit100companion.meditation

import app.fit100companion.model.MeditationSession
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** How many sits, and how long they ran together. */
data class SitTotals(val sits: Int, val seconds: Long) {
    companion object {
        val None = SitTotals(0, 0)

        fun of(sessions: List<MeditationSession>) = SitTotals(sessions.size, sessions.sumOf { it.durationSeconds })
    }
}

/** What the user's sits add up to. */
data class MeditationStats(
    /** The sits of the current week, from its first day up to today. */
    val thisWeek: SitTotals,
    /** Every sit on the phone. */
    val total: SitTotals,
    /**
     * Days in a row with at least one sit, up to today; a day without a sit yet today does not
     * break it until the day is over, so it counts up to yesterday then.
     */
    val streakDays: Int,
    /** Whether the user sat today already. */
    val satToday: Boolean,
) {
    companion object {
        val None = MeditationStats(SitTotals.None, SitTotals.None, streakDays = 0, satToday = false)
    }
}

object MeditationStatistics {
    /**
     * Sums up [sessions] as of [today]. A sit belongs to the day its start gong sounded on, in the
     * local time the phone was running on then, as in the calendar.
     */
    fun of(sessions: List<MeditationSession>, today: LocalDate, firstDayOfWeek: DayOfWeek): MeditationStats {
        val weekStart = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        val byDay = sessions.groupBy { it.startLocal.toLocalDate() }
        val thisWeek = sessions.filter { it.startLocal.toLocalDate() in weekStart..today }
        val satToday = today in byDay
        var day = if (satToday) today else today.minusDays(1)
        var streak = 0
        while (day in byDay) {
            streak++
            day = day.minusDays(1)
        }
        return MeditationStats(SitTotals.of(thisWeek), SitTotals.of(sessions), streak, satToday)
    }
}
