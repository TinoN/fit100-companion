package app.fit100companion.insights

import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SleepSummary
import java.time.LocalDate
import kotlin.math.roundToInt

/** One morning of the sleep week: the night that ended on it, or null when none was synced. */
data class NightOfDay(val date: LocalDate, val night: SleepSummary?)

/**
 * What the Sleep screen shows for one morning: the night that ended on [date] and the seven
 * mornings up to it, the week the dashboard's "7-day average" is taken over.
 */
data class SleepWeek(
    val date: LocalDate,
    /** The night that ended on the morning of [date]; null when none was synced. */
    val night: SleepSummary?,
    /** Seven mornings, oldest first, the last one [date]. */
    val week: List<NightOfDay>,
    /** Average time asleep over the nights of [week] the phone holds; null without any. */
    val averageAsleepMinutes: Int?,
) {
    /** The longest night of the week, for the scale of its bars; at least one minute. */
    val longestMinutes: Int get() = week.maxOf { it.night?.totalMinutes ?: 0 }.coerceAtLeast(1)

    companion object {
        const val DAYS = 7

        /** The sleep week ending on [date], from the [health] days the phone holds (any range). */
        fun of(date: LocalDate, health: List<DailyHealth>): SleepWeek {
            val nights = health.mapNotNull { day -> day.sleep?.let { LocalDate.parse(day.date) to it } }.toMap()
            val week = (DAYS - 1 downTo 0).map { back -> date.minusDays(back.toLong()).let { NightOfDay(it, nights[it]) } }
            val asleep = week.mapNotNull { it.night?.asleepMinutes }
            return SleepWeek(date, nights[date], week, if (asleep.isEmpty()) null else asleep.average().roundToInt())
        }
    }
}
