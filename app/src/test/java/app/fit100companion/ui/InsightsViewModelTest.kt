package app.fit100companion.ui

import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.insights.GoalEntry
import app.fit100companion.insights.GoalInput
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalRules
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SleepSummary
import app.fit100companion.ui.calendar.CalendarViewModel
import app.fit100companion.ui.goals.GoalsViewModel
import app.fit100companion.ui.home.HomeUiState
import app.fit100companion.ui.home.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The calendar, the goal editor and the goals and VO2max on the dashboard, against sample and watch data. */
@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModelTest {
    private val settings = InMemorySettings(sampleMode = true)
    private val data = TrainingData(settings, FakeWatchSource(), SampleTrainingSource(TestClock))
    private val goals = InMemoryGoalSettings()
    private val today = LocalDate.of(2015, 11, 15)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `home applies edited goals at once`() = runTest {
        val vm = HomeViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        assertEquals(8_000, vm.state.filterNotNull().first().dashboard.goals.first { it.kind == GoalKind.STEPS }.target)
        goals.setGoals(GoalRules.Defaults.copy(steps = 12_000, sleepMinutes = 420))
        val updated = vm.state.filterNotNull().first { it.dashboard.goals.first().target == 12_000L }.dashboard
        assertEquals(420, updated.goals.first { it.kind == GoalKind.SLEEP }.target)
        assertTrue(updated.week.all { it.goalReached == (it.steps >= 12_000) })
    }

    @Test
    fun `home shows the VO2max trend of the sample runs`() = runTest {
        val vm = HomeViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        val trend = assertNotNull(vm.state.filterNotNull().first().dashboard.vo2Max)
        assertEquals(listOf(45, 46, 47, 48), trend.points.map { it.value })
        assertEquals(3, trend.change)
    }

    @Test
    fun `home leaves VO2max out when no workout carries an estimate`() = runTest {
        val watchData = TrainingData(
            InMemorySettings(sampleMode = false),
            FakeWatchSource(listOf(SampleSessions.yoga().copy(id = "yoga"), SampleSessions.treadmillRun().let { it.copy(id = "treadmill", summary = it.summary.copy(vo2Max = 0)) })),
            SampleTrainingSource(TestClock),
        )
        val vm = HomeViewModel(watchData, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        assertNull(vm.state.filterNotNull().first().dashboard.vo2Max)
    }

    @Test
    fun `home opens on today and moves back day by day as far as daily data reaches, and forward to today`() = runTest {
        fun activity(daysAgo: Long, steps: Long) = DailyActivity(today.minusDays(daysAgo).toString(), steps, 300, steps * 7 / 10, 40 * 60, 12)
        val sleep = SleepSummary(1380, 420, deepMinutes = 60, lightMinutes = 210, remMinutes = 90, awakeMinutes = 15)
        val watchData = TrainingData(
            InMemorySettings(sampleMode = false),
            FakeWatchSource(
                days = listOf(activity(0, 6_000), activity(1, 12_000), activity(3, 3_000), activity(-1, 99_999)),
                healthDays = listOf(DailyHealth(today.minusDays(1).toString(), sleep = sleep)),
            ),
            SampleTrainingSource(TestClock),
        )
        val vm = HomeViewModel(watchData, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        suspend fun shown(day: LocalDate) = vm.state.filterNotNull().first { it.day == day }
        fun HomeUiState.value(kind: GoalKind) = dashboard.goals.first { it.kind == kind }.current

        val opened = shown(today)
        assertEquals(6_000, opened.value(GoalKind.STEPS))
        assertFalse(opened.canShowNext, "nothing after today, even with data dated ahead")
        assertTrue(opened.canShowPrevious)
        assertEquals(today, opened.dashboard.week.last().date)

        vm.showNextDay()
        assertEquals(today, vm.state.value!!.day)

        vm.showPreviousDay()
        val yesterday = shown(today.minusDays(1))
        assertEquals(12_000, yesterday.value(GoalKind.STEPS))
        assertEquals(8_400, yesterday.value(GoalKind.DISTANCE))
        assertEquals(sleep.asleepMinutes.toLong(), yesterday.value(GoalKind.SLEEP), "the night that ended on the day")
        assertTrue(yesterday.canShowNext)
        assertEquals(today, yesterday.dashboard.week.last().date, "the week stays in place within it")

        vm.showPreviousDay()
        val empty = shown(today.minusDays(2))
        assertTrue(empty.dashboard.goals.all { it.current == 0L }, "a day without data shows nothing done")
        assertFalse(empty.isEmpty)

        vm.showPreviousDay()
        val first = shown(today.minusDays(3))
        assertEquals(3_000, first.value(GoalKind.STEPS))
        assertFalse(first.canShowPrevious, "nothing held before the first day")
        vm.showPreviousDay()
        assertEquals(today.minusDays(3), vm.state.value!!.day)

        repeat(3) { vm.showNextDay() }
        assertEquals(6_000, shown(today).value(GoalKind.STEPS))
        assertFalse(vm.state.value!!.canShowNext)
    }

    @Test
    fun `the week of steps holds the day shown and turns over a whole week at a time`() = runTest {
        val vm = HomeViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        vm.state.filterNotNull().first()
        repeat(7) { vm.showPreviousDay() }
        val lastWeek = vm.state.filterNotNull().first { it.day == today.minusDays(7) }
        assertEquals(today.minusDays(7), lastWeek.dashboard.week.last().date)
        assertEquals(today.minusDays(13), lastWeek.dashboard.week.first().date)

        vm.showDay(today.minusDays(20))
        val earlier = vm.state.filterNotNull().first { it.day == today.minusDays(20) }
        assertEquals(today.minusDays(14), earlier.dashboard.week.last().date)
        assertTrue(earlier.dashboard.week.any { it.date == earlier.day })

        vm.showDay(today.plusDays(1))
        vm.showDay(earlier.days.first.minusDays(1))
        assertEquals(today.minusDays(20), vm.state.value!!.day, "days outside the data are never shown")

        vm.showToday()
        assertEquals(today, vm.state.filterNotNull().first { it.day == today }.dashboard.week.last().date)
    }

    @Test
    fun `the calendar opens on this month with today picked and marks the days with workouts`() = runTest {
        val vm = CalendarViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        val state = vm.state.filterNotNull().first()
        assertEquals(YearMonth.of(2015, 11), state.month.month)
        assertEquals(today, state.selected)
        assertTrue(state.isCurrentMonth)
        assertFalse(state.canShowNext)
        assertEquals(listOf(1, 3, 4, 6, 7, 9, 10, 11, 12, 13, 14, 15), state.month.days.filter { it.hasWorkout }.map { it.date.dayOfMonth })
        assertEquals(12, state.month.totals.workouts)
        // Sample daily data covers the past six weeks; the days ahead are unknown.
        assertTrue(state.month.days.filter { !it.date.isAfter(today) }.all { it.goals != null })
        assertTrue(state.month.days.filter { it.date.isAfter(today) }.all { it.goals == null && !it.hasWorkout })
        assertEquals("sample-", state.selectedDay!!.sessions.single().id.take(7))
    }

    @Test
    fun `the calendar follows edited goals`() = runTest {
        val vm = CalendarViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        val before = vm.state.filterNotNull().first().month.day(today.minusDays(1))!!
        goals.setGoals(GoalRules.Defaults.copy(steps = GoalRules.range(GoalKind.STEPS).max))
        val after = vm.state.filterNotNull().first { it.month.days.first().goals!!.first().target == 50_000L }.month.day(today.minusDays(1))!!
        assertFalse(after.goals!!.first { it.kind == GoalKind.STEPS }.reached)
        assertTrue(after.goalsReached <= before.goalsReached)
    }

    @Test
    fun `the calendar moves between months, never past this one, and back to today`() = runTest {
        val vm = CalendarViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        vm.nextMonth()
        assertEquals(YearMonth.of(2015, 11), vm.state.filterNotNull().first().month.month)
        vm.previousMonth()
        val october = vm.state.filterNotNull().first { it.month.month == YearMonth.of(2015, 10) }
        assertNull(october.selected)
        assertTrue(october.canShowNext)
        assertFalse(october.isCurrentMonth)
        assertEquals(listOf(7, 10, 13, 17, 21, 24, 26, 28, 30), october.month.days.filter { it.hasWorkout }.map { it.date.dayOfMonth })
        vm.select(LocalDate.of(2015, 10, 30))
        assertEquals(LocalDate.of(2015, 10, 30), vm.state.filterNotNull().first { it.selected != null }.selectedDay!!.date)
        vm.showToday()
        val back = vm.state.filterNotNull().first { it.isCurrentMonth }
        assertEquals(today, back.selected)
    }

    @Test
    fun `days still ahead cannot be picked`() = runTest {
        val vm = CalendarViewModel(data, TestClock, goals.goals)
        backgroundScope.launchCollect(vm.state)
        vm.select(LocalDate.of(2015, 11, 20))
        assertEquals(today, vm.state.filterNotNull().first().selected)
        vm.select(LocalDate.of(2015, 11, 8))
        val picked = vm.state.filterNotNull().first { it.selected == LocalDate.of(2015, 11, 8) }
        assertTrue(picked.selectedDay!!.sessions.isEmpty())
    }

    @Test
    fun `typing a valid goal saves it, an invalid one keeps the goal and says why`() = runTest {
        val vm = GoalsViewModel(goals, GoalInput(Locale.UK))
        vm.edit(GoalKind.STEPS, "10000")
        assertEquals(10_000, goals.goals.value.steps)
        vm.edit(GoalKind.CALORIES, "20")
        assertEquals(400, goals.goals.value.calories)
        assertIs<GoalEntry.OutOfRange>(vm.state.value.field(GoalKind.CALORIES).entry)
        vm.edit(GoalKind.SLEEP, "seven")
        assertEquals(GoalEntry.Unreadable, vm.state.value.field(GoalKind.SLEEP).entry)
        assertEquals(480, goals.goals.value.sleepMinutes)
        vm.edit(GoalKind.SLEEP, "7:30")
        assertEquals(450, goals.goals.value.sleepMinutes)
    }

    @Test
    fun `the minus and plus buttons step within the range`() = runTest {
        val vm = GoalsViewModel(goals, GoalInput(Locale.UK))
        vm.step(GoalKind.DISTANCE, up = true)
        assertEquals(5_500, goals.goals.value.distanceMeters)
        assertEquals("5.5", vm.state.value.field(GoalKind.DISTANCE).text)
        vm.step(GoalKind.SLEEP, up = false)
        assertEquals(465, goals.goals.value.sleepMinutes)
        assertEquals("7:45", vm.state.value.field(GoalKind.SLEEP).text)
        // From a typed value below the range, plus lands on the lowest allowed goal.
        vm.edit(GoalKind.ACTIVE_TIME, "3")
        vm.step(GoalKind.ACTIVE_TIME, up = true)
        assertEquals(10, goals.goals.value.activeMinutes)
        repeat(3) { vm.step(GoalKind.ACTIVE_TIME, up = false) }
        assertEquals(10, goals.goals.value.activeMinutes)
    }

    @Test
    fun `reset brings back the default goals and fields`() = runTest {
        val vm = GoalsViewModel(goals, GoalInput(Locale.UK))
        vm.edit(GoalKind.STEPS, "15000")
        vm.edit(GoalKind.CALORIES, "x")
        assertFalse(vm.state.value.isDefault)
        vm.resetToDefaults()
        assertEquals(GoalRules.Defaults, goals.goals.value)
        assertTrue(vm.state.value.isDefault)
        assertEquals(listOf("8000", "400", "5", "45", "8:00"), vm.state.value.fields.map { it.text })
        assertTrue(vm.state.value.fields.all { it.entry is GoalEntry.Valid })
    }
}

private fun <T> CoroutineScope.launchCollect(flow: Flow<T>) = launch { flow.collect {} }
