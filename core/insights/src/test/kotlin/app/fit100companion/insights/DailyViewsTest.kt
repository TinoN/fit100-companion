package app.fit100companion.insights

import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SportKind
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The days the dashboard can reach, and the week of nights the Sleep screen shows. */
class DailyViewsTest {
    private val today = LocalDate.of(2015, 11, 18)

    @Test
    fun `a workout or a meditation sit makes its day reachable, though no daily record covers it`() {
        val workout = overview("w", "2015-11-16T15:30:41")
        assertEquals(DashboardDays(LocalDate.of(2015, 11, 16), today), DashboardDays.of(today, emptyList(), emptyList(), listOf(workout)))
        val sit = overview("m", "2015-11-09T07:00:00", sport = SportKind.MEDITATION)
        assertEquals(DashboardDays(LocalDate.of(2015, 11, 9), today), DashboardDays.of(today, emptyList(), listOf(DailyHealth("2015-11-17")), listOf(workout, sit)))
    }

    @Test
    fun `a session is counted for the day it began on the watch's clock`() {
        // 00:30 local time is the evening before in UTC: the local day counts.
        val lateNight = overview("w", "2015-11-12T00:30:00", offsetSeconds = 3600)
        assertEquals(LocalDate.of(2015, 11, 12), DashboardDays.of(today, emptyList(), emptyList(), listOf(lateNight)).first)
    }

    @Test
    fun `the sleep tile names the night it shows, the last one in the week up to the day`() {
        val health = listOf(DailyHealth("2015-11-16", sleep = night(420)), DailyHealth("2015-11-17", sleep = night(480)))
        val state = Dashboards.build(today, emptyList(), health, emptyList())
        assertEquals(LocalDate.of(2015, 11, 17), state.sleep!!.date, "today's morning has no night yet: the night to the 17th")
        assertEquals(450, state.sleep!!.weekAvgAsleepMinutes)
        assertNull(Dashboards.build(today.plusDays(10), emptyList(), health, emptyList(), weekEnd = today.plusDays(10)).sleep, "no night in the week up to that day")
    }

    @Test
    fun `the sleep week is the seven mornings up to the day, with the average of the nights held`() {
        val health = listOf(
            DailyHealth("2015-11-11", sleep = night(300)),
            DailyHealth("2015-11-12", sleep = night(420)),
            DailyHealth("2015-11-14"),
            DailyHealth("2015-11-17", sleep = night(480)),
            DailyHealth("2015-11-19", sleep = night(600)),
        )
        val week = SleepWeek.of(LocalDate.of(2015, 11, 17), health)
        assertEquals((11..17).map { LocalDate.of(2015, 11, it) }, week.week.map { it.date })
        assertEquals(listOf(300, 420, null, null, null, null, 480), week.week.map { it.night?.asleepMinutes })
        assertEquals(night(480), week.night)
        assertEquals(400, week.averageAsleepMinutes)
        assertEquals(480 + 15, week.longestMinutes, "the bars' scale: the longest whole night, awake time included")

        val empty = SleepWeek.of(LocalDate.of(2015, 11, 30), health)
        assertNull(empty.night)
        assertNull(empty.averageAsleepMinutes)
        assertEquals(1, empty.longestMinutes)
    }
}
