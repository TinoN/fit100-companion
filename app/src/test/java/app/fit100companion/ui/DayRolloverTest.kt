package app.fit100companion.ui

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.Today
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SleepSummary
import app.fit100companion.ui.home.HomeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals

/**
 * The dashboard follows the clock: it moves on to the new day at midnight while the user looks at
 * today, stays on a day the user picked, and reaches every day with a workout or a sit.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DayRolloverTest {
    private val day = LocalDate.of(2015, 11, 15)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun data(source: FakeWatchSource) = TrainingData(InMemorySettings(sampleMode = false), source, SampleTrainingSource(TestClock))

    @Test
    fun `at midnight the dashboard moves on to the new today, and a picked day stays picked`() = runTest {
        val today = MutableStateFlow(day)
        val source = FakeWatchSource(
            days = listOf(DailyActivity(day.minusDays(2).toString(), 4000, 200, 3000, 1800, 15), DailyActivity(day.toString(), 900, 50, 700, 300, 15)),
        )
        val vm = HomeViewModel(data(source), TestClock, today = today)
        backgroundScope.launchCollect(vm.state)
        assertEquals(day, vm.state.filterNotNull().first().day)

        today.value = day.plusDays(1)
        val next = vm.state.filterNotNull().first { it.today == day.plusDays(1) }
        assertEquals(day.plusDays(1), next.day, "looking at today, the dashboard moves on with it")
        assertEquals(day.minusDays(5), next.dashboard.week.first().date, "the week of steps ends on the new today")

        vm.showPreviousDay()
        vm.showPreviousDay()
        assertEquals(day.minusDays(1), vm.state.filterNotNull().first { it.day == day.minusDays(1) }.day)
        today.value = day.plusDays(2)
        val picked = vm.state.filterNotNull().first { it.today == day.plusDays(2) }
        assertEquals(day.minusDays(1), picked.day, "a day the user picked stays shown")
        vm.showToday()
        assertEquals(day.plusDays(2), vm.state.filterNotNull().first { it.day == day.plusDays(2) }.day)
    }

    @Test
    fun `a day with only a workout or only a sit can be reached`() = runTest {
        val run = SampleSessions.outdoorRun()
        val runDay = run.startLocal.toLocalDate()
        val source = FakeWatchSource(sessions = listOf(run), healthDays = listOf(DailyHealth(day.toString(), sleep = SleepSummary(1380, 420, 60, 240, 90, 15))))
        val vm = HomeViewModel(data(source), Clock.fixed(day.atTime(12, 0).atZone(ZoneId.of("Europe/Berlin")).toInstant(), ZoneId.of("Europe/Berlin")))
        backgroundScope.launchCollect(vm.state)
        val opened = vm.state.filterNotNull().first()
        assertEquals(minOf(runDay, day), opened.days.first, "the workout's day is the first one held")
        vm.showDay(runDay)
        assertEquals(runDay, vm.state.filterNotNull().first { it.day == runDay }.day)
    }

    @Test
    fun `today follows the system's time tick and a change of time zone`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var zone = ZoneId.of("Europe/Berlin")
        val instant = Instant.parse("2015-11-15T23:30:00Z")
        val clock = object : Clock() {
            override fun getZone(): ZoneId = zone
            override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant, zone)
            override fun instant(): Instant = instant
        }
        val seen = mutableListOf<LocalDate>()
        val listening = backgroundScope.launch { Today.of(context, clock).toList(seen) }
        runCurrent()
        assertEquals(listOf(LocalDate.of(2015, 11, 16)), seen, "00:30 in Berlin")

        zone = ZoneId.of("America/New_York")
        context.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(listOf(LocalDate.of(2015, 11, 16), LocalDate.of(2015, 11, 15)), seen, "18:30 the day before in New York")

        context.sendBroadcast(Intent(Intent.ACTION_TIME_TICK))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(2, seen.size, "a tick that changes nothing emits nothing")
        listening.cancel()
    }
}

private fun <T> kotlinx.coroutines.CoroutineScope.launchCollect(flow: kotlinx.coroutines.flow.Flow<T>) = launch { flow.collect {} }
