package app.fit100companion.insights

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SportKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarTest {
    private val november = YearMonth.of(2015, 11)
    private val goals = DailyGoals(steps = 8000, calories = 400, distanceMeters = 5000, activeMinutes = 45, sleepMinutes = 480)

    private fun activity(date: String, steps: Long, calories: Long = 300, meters: Long = 3000, activeMinutes: Long = 20) =
        DailyActivity(date, steps, calories, meters, activeMinutes * 60, 15)

    @Test
    fun `days with workouts are marked and hold their workouts in order`() {
        val month = Calendars.month(
            november,
            sessions = listOf(
                overview("evening", "2015-11-14T18:30", SportKind.STRENGTH_TRAINING, minutes = 40, km = 0.0),
                overview("morning", "2015-11-14T07:05", minutes = 32, km = 5.64),
                overview("tuesday", "2015-11-03T12:00", SportKind.OUTDOOR_WALKING, minutes = 36, km = 3.15),
                overview("october", "2015-10-31T09:00"),
                overview("december", "2015-12-01T09:00"),
            ),
            activity = emptyList(),
            health = emptyList(),
            goals = goals,
        )
        assertEquals(30, month.days.size)
        assertEquals(listOf(3, 14), month.days.filter { it.hasWorkout }.map { it.date.dayOfMonth })
        val saturday = month.day(LocalDate.of(2015, 11, 14))!!
        assertEquals(listOf("morning", "evening"), saturday.sessions.map { it.id })
        assertEquals(72 * 60L, saturday.trainingSeconds)
        assertEquals(MonthTotals(workouts = 3, durationSeconds = (40 + 32 + 36) * 60L, distanceMeters = 5640 + 3150), month.totals)
        assertNull(month.day(LocalDate.of(2015, 10, 31)))
    }

    @Test
    fun `meditation sits sit with the workouts on their day and count apart in the month`() {
        val sit = MeditationSession(
            id = "meditation-1",
            startEpochMillis = LocalDateTime.parse("2015-11-14T06:30").toEpochSecond(ZoneOffset.ofHours(1)) * 1_000,
            utcOffsetSeconds = 3_600,
            endEpochMillis = 0,
            settleSeconds = 8,
            plannedMainSeconds = 2_700,
            plannedMettaSeconds = 600,
            mainSeconds = 2_700,
            mettaSeconds = 600,
            completed = true,
        ).toOverview()
        val month = Calendars.month(
            november,
            sessions = listOf(overview("morning", "2015-11-14T07:05", minutes = 32, km = 5.64), sit),
            activity = emptyList(),
            health = emptyList(),
            goals = goals,
        )
        val saturday = month.day(LocalDate.of(2015, 11, 14))!!
        assertEquals(listOf("meditation-1", "morning"), saturday.sessions.map { it.id }, "listed together, earliest first")
        assertEquals(listOf("morning"), saturday.workouts.map { it.id })
        assertEquals(listOf("meditation-1"), saturday.meditations.map { it.id })
        assertEquals(32 * 60L, saturday.trainingSeconds, "sitting is not training time")
        assertEquals(MonthTotals(workouts = 1, durationSeconds = 32 * 60L, distanceMeters = 5640, meditations = 1, meditationSeconds = 55 * 60L), month.totals)
    }

    @Test
    fun `a meditation sit shows its length and its split on cards`() {
        val withMetta = MeditationSession("m", 0, 0, 0, 8, 2_700, 600, 2_700, 600, true, heartRate = MeditationHeartRate(60, 55, 70, 9)).toOverview()
        assertEquals(listOf(KeyMetric.DURATION, KeyMetric.VIPASSANA, KeyMetric.METTA), SportProfiles.keyMetrics(withMetta))
        val formatter = MetricFormatter(java.util.Locale.UK)
        assertEquals("45 min", SportProfiles.format(KeyMetric.VIPASSANA, withMetta, formatter).toString())
        assertEquals("10 min", SportProfiles.format(KeyMetric.METTA, withMetta, formatter).toString())
        val plainWithPulse = MeditationSession("p", 0, 0, 0, 8, 1_200, null, 1_200, 0, true, heartRate = MeditationHeartRate(60, 55, 70, 9)).toOverview()
        assertEquals(listOf(KeyMetric.DURATION, KeyMetric.AVG_HEART_RATE), SportProfiles.keyMetrics(plainWithPulse))
        val plain = MeditationSession("q", 0, 0, 0, 8, 1_200, null, 1_200, 0, true).toOverview()
        assertEquals(listOf(KeyMetric.DURATION), SportProfiles.keyMetrics(plain))
        assertEquals(SportProfiles.keyMetrics(SportKind.OUTDOOR_RUNNING, 5000), SportProfiles.keyMetrics(overview("run", "2015-11-14T07:05")), "workouts as before")
    }

    @Test
    fun `a workout belongs to the day it started on in the watch's local time`() {
        // 00:30 local on the 15th is still the 14th in UTC; the calendar follows the watch's day.
        val month = Calendars.month(november, listOf(overview("late", "2015-11-15T00:30", offsetSeconds = 3600)), emptyList(), emptyList(), goals)
        assertEquals(listOf(15), month.days.filter { it.hasWorkout }.map { it.date.dayOfMonth })
    }

    @Test
    fun `daily goal fulfilment counts reached goals and leaves days without data unknown`() {
        val month = Calendars.month(
            november,
            sessions = emptyList(),
            activity = listOf(
                activity("2015-11-10", steps = 9000, calories = 450, meters = 6000, activeMinutes = 50),
                activity("2015-11-11", steps = 2000),
            ),
            health = listOf(
                DailyHealth("2015-11-10", sleep = night(500)),
                DailyHealth("2015-11-12", sleep = night(420)),
                DailyHealth("2015-11-13"),
            ),
            goals = goals,
        )
        val allReached = month.day(LocalDate.of(2015, 11, 10))!!
        assertEquals(GoalKind.entries, allReached.goals!!.map { it.kind })
        assertEquals(5, allReached.goalsReached)
        assertEquals(0, month.day(LocalDate.of(2015, 11, 11))!!.goalsReached)
        // Only a night of sleep is known: the day has goals, none reached (420 of 480 minutes).
        val sleepOnly = month.day(LocalDate.of(2015, 11, 12))!!
        assertEquals(420, sleepOnly.goals!!.single { it.kind == GoalKind.SLEEP }.current)
        assertEquals(0, sleepOnly.goalsReached)
        // Health without sleep and days with nothing at all are unknown, not "0 of 5".
        assertNull(month.day(LocalDate.of(2015, 11, 13))!!.goals)
        assertNull(month.day(LocalDate.of(2015, 11, 20))!!.goals)
    }

    @Test
    fun `the same goals give the same progress on the calendar as on the dashboard`() {
        val day = activity("2015-11-15", steps = 6000)
        val health = DailyHealth("2015-11-15", sleep = night(420))
        val calendar = Calendars.month(november, emptyList(), listOf(day), listOf(health), goals).day(LocalDate.of(2015, 11, 15))!!
        val dashboard = Dashboards.build(LocalDate.of(2015, 11, 15), listOf(day), listOf(health), emptyList(), goals)
        assertEquals(dashboard.goals, calendar.goals)
    }

    @Test
    fun `weeks start on the locale's first day and pad outside the month`() {
        val month = Calendars.month(november, emptyList(), emptyList(), emptyList(), goals)
        // 1 November 2015 is a Sunday.
        val mondayFirst = month.weeks(DayOfWeek.MONDAY)
        assertTrue(mondayFirst.all { it.size == 7 })
        assertEquals(6, mondayFirst.size)
        assertEquals(List(6) { null }, mondayFirst.first().take(6))
        assertEquals(1, mondayFirst.first()[6]!!.date.dayOfMonth)
        assertEquals(30, mondayFirst.last()[0]!!.date.dayOfMonth)
        assertEquals(30, mondayFirst.flatten().count { it != null })

        val sundayFirst = month.weeks(DayOfWeek.SUNDAY)
        assertEquals(5, sundayFirst.size)
        assertEquals(1, sundayFirst.first()[0]!!.date.dayOfMonth)
        assertEquals(listOf(29, 30), sundayFirst.last().filterNotNull().map { it.date.dayOfMonth })
    }

    @Test
    fun `february of a leap year has 29 days`() {
        assertEquals(29, Calendars.month(YearMonth.of(2028, 2), emptyList(), emptyList(), emptyList(), goals).days.size)
    }
}
