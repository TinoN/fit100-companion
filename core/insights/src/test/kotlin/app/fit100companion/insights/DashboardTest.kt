package app.fit100companion.insights

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.toOverview
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardTest {
    private val today = LocalDate.of(2015, 11, 15)
    private fun day(daysAgo: Long, steps: Long) =
        DailyActivity(today.minusDays(daysAgo).toString(), steps, 350, steps * 7 / 10, 50 * 60, 15)

    private fun sleep(asleep: Int) = SleepSummary(1380, 420, deepMinutes = 60, lightMinutes = asleep - 150, remMinutes = 90, awakeMinutes = 15)

    @Test
    fun `goal progress is computed from today's activity and last night's sleep`() {
        val state = Dashboards.build(
            today,
            activity = listOf(day(0, 6000), day(1, 12000)),
            health = listOf(DailyHealth(today.toString(), sleep = sleep(420))),
            sessions = emptyList(),
            goals = DailyGoals(steps = 8000, calories = 400, distanceMeters = 5000, activeMinutes = 45, sleepMinutes = 480),
        )
        val byKind = state.goals.associateBy { it.kind }
        assertEquals(GoalKind.entries, state.goals.map { it.kind })
        assertEquals(0.75f, byKind.getValue(GoalKind.STEPS).fraction)
        assertEquals(4200, byKind.getValue(GoalKind.DISTANCE).current)
        assertEquals(50, byKind.getValue(GoalKind.ACTIVE_TIME).current)
        assertTrue(byKind.getValue(GoalKind.ACTIVE_TIME).reached)
        assertEquals(1f, byKind.getValue(GoalKind.ACTIVE_TIME).fraction)
        assertEquals(420, byKind.getValue(GoalKind.SLEEP).current)
        assertFalse(byKind.getValue(GoalKind.SLEEP).reached)
    }

    @Test
    fun `an empty day shows zero progress and no health cards`() {
        val state = Dashboards.build(today, emptyList(), emptyList(), emptyList())
        assertTrue(state.goals.all { it.current == 0L && it.fraction == 0f })
        assertNull(state.heartRate)
        assertNull(state.sleep)
        assertNull(state.stress)
        assertNull(state.spo2)
        assertEquals(7, state.week.size)
        assertEquals(today, state.week.last().date)
    }

    @Test
    fun `the week strip runs from six days ago to today`() {
        val state = Dashboards.build(today, listOf(day(6, 9000), day(3, 100)), emptyList(), emptyList())
        assertEquals(today.minusDays(6), state.week.first().date)
        assertEquals(listOf(9000L, 0, 0, 100, 0, 0, 0), state.week.map { it.steps })
        assertEquals(listOf(true, false, false, false, false, false, false), state.week.map { it.goalReached })
    }

    @Test
    fun `health cards average the last seven days`() {
        val health = (0L..8L).map { ago ->
            DailyHealth(
                today.minusDays(ago).toString(),
                sleep = sleep(400 + ago.toInt()),
                heartRate = DailyHeartRate(restingBpm = 50 + ago.toInt(), minBpm = 48, maxBpm = 150),
                stress = DailyStress(average = 30 + ago.toInt(), min = 5, max = 80),
                spo2 = if (ago == 2L) DailySpo2(96, 92, 99) else null,
            )
        }
        val state = Dashboards.build(today, emptyList(), health, emptyList())
        assertEquals(HeartRateCard(restingBpm = 50, maxBpm = 150, weekRestingAvgBpm = 53), state.heartRate)
        assertEquals(400, state.sleep!!.lastNight.asleepMinutes)
        assertEquals(403, state.sleep.weekAvgAsleepMinutes)
        assertEquals(33, state.stress!!.weekAvg)
        assertEquals(Spo2Card(DailySpo2(96, 92, 99), today.minusDays(2)), state.spo2)
    }

    @Test
    fun `an earlier day shows that day's goals and health, with the week up to it`() {
        val health = (0L..12L).map { ago ->
            DailyHealth(
                today.minusDays(ago).toString(),
                sleep = sleep(400 + ago.toInt()),
                heartRate = DailyHeartRate(restingBpm = 50 + ago.toInt(), minBpm = 48, maxBpm = 140 + ago.toInt()),
                stress = DailyStress(average = 30 + ago.toInt(), min = 5, max = 80),
                spo2 = if (ago == 6L) DailySpo2(95, 91, 98) else null,
            )
        }
        val threeDaysAgo = today.minusDays(3)
        val state = Dashboards.build(threeDaysAgo, listOf(day(0, 6000), day(3, 12000)), health, emptyList(), weekEnd = today)
        val byKind = state.goals.associateBy { it.kind }
        assertEquals(threeDaysAgo, state.date)
        assertEquals(12000, byKind.getValue(GoalKind.STEPS).current)
        assertTrue(byKind.getValue(GoalKind.STEPS).reached)
        assertEquals(403, byKind.getValue(GoalKind.SLEEP).current, "sleep of the night that ended on the day")
        assertEquals(HeartRateCard(restingBpm = 53, maxBpm = 143, weekRestingAvgBpm = 56), state.heartRate, "the day's own values, averaged over its own week")
        assertEquals(403, state.sleep!!.lastNight.asleepMinutes)
        assertEquals(33, state.stress!!.day.average)
        assertEquals(Spo2Card(DailySpo2(95, 91, 98), today.minusDays(6)), state.spo2)
        assertEquals(today.minusDays(6), state.week.first().date, "the week of steps still ends today")
        assertEquals(today, state.week.last().date)
        assertEquals(listOf(0L, 0, 0, 12000, 0, 0, 6000), state.week.map { it.steps })
    }

    @Test
    fun `a day outside the week of steps is refused`() {
        assertFailsWith<IllegalArgumentException> { Dashboards.build(today.minusDays(7), emptyList(), emptyList(), emptyList(), weekEnd = today) }
        assertFailsWith<IllegalArgumentException> { Dashboards.build(today.plusDays(1), emptyList(), emptyList(), emptyList(), weekEnd = today) }
    }

    @Test
    fun `the days reach from the first day with daily data to today`() {
        val days = DashboardDays.of(today, listOf(day(3, 100), day(0, 100)), listOf(DailyHealth(today.minusDays(9).toString())))
        assertEquals(DashboardDays(today.minusDays(9), today), days)
        assertEquals(today.minusDays(1), days.previous(today))
        assertNull(days.next(today), "never past today")
        assertEquals(today, days.next(today.minusDays(1)))
        assertNull(days.previous(today.minusDays(9)), "nothing before the first day")
        assertTrue(today.minusDays(9) in days)
        assertFalse(today.minusDays(10) in days)
        assertFalse(today.plusDays(1) in days)
        assertEquals(today, days.nearest(today.plusDays(3)))
        assertEquals(today.minusDays(9), days.nearest(today.minusDays(30)))
    }

    @Test
    fun `without daily data only today can be shown`() {
        val days = DashboardDays.of(today, emptyList(), emptyList())
        assertEquals(DashboardDays(today, today), days)
        assertNull(days.previous(today))
        assertNull(days.next(today))
        val ahead = DashboardDays.of(today, listOf(day(-2, 100)), emptyList())
        assertEquals(DashboardDays(today, today), ahead, "data dated ahead of today never opens a day ahead")
    }

    @Test
    fun `weeks of steps are counted back from today and hold the day`() {
        val days = DashboardDays(today.minusDays(40), today)
        assertEquals(today, days.weekEnd(today))
        assertEquals(today, days.weekEnd(today.minusDays(6)))
        assertEquals(today.minusDays(7), days.weekEnd(today.minusDays(7)))
        assertEquals(today.minusDays(7), days.weekEnd(today.minusDays(13)))
        assertEquals(today.minusDays(14), days.weekEnd(today.minusDays(14)))
        for (ago in 0L..40L) {
            val day = today.minusDays(ago)
            val week = Dashboards.build(day, emptyList(), emptyList(), emptyList(), weekEnd = days.weekEnd(day)).week
            assertTrue(week.any { it.date == day }, "the week shown for $day holds it")
        }
    }

    @Test
    fun `recent activities are the newest sessions`() {
        val run = SampleSessions.outdoorRun().toOverview()
        val older = SampleSessions.yoga().toOverview().copy(id = "older", startEpochSecond = run.startEpochSecond - 86_400)
        val newer = SampleSessions.treadmillRun().toOverview()
        val state = Dashboards.build(today, emptyList(), emptyList(), listOf(older, run, newer))
        assertEquals(listOf(newer.id, run.id, older.id), state.recent.map { it.id })
    }
}
