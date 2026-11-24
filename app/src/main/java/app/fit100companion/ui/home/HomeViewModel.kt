package app.fit100companion.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.insights.DailyGoals
import app.fit100companion.insights.DashboardDays
import app.fit100companion.insights.DashboardState
import app.fit100companion.insights.Dashboards
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.SessionOverview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate

data class HomeUiState(
    val isSample: Boolean,
    /** The dashboard of the day shown, [DashboardState.date]. */
    val dashboard: DashboardState,
    /** Workouts from the watch that sample data hides; see [TrainingData.hiddenWatchSessions]. */
    val hiddenWatchSessions: Int = 0,
    /** The days the user can move between; today is the last of them. */
    val days: DashboardDays = DashboardDays(dashboard.date, dashboard.date),
    /** Whether the phone holds any workout, daily activity or health data at all. */
    val hasData: Boolean = true,
) {
    val today: LocalDate get() = days.today

    val day: LocalDate get() = dashboard.date

    val canShowPrevious: Boolean get() = days.previous(day) != null

    val canShowNext: Boolean get() = days.next(day) != null

    /** True when there is nothing at all to show yet, on any day. */
    val isEmpty: Boolean get() = !hasData
}

/**
 * The dashboard. It opens on today; the user can move back day by day as far as the phone holds
 * anything, a day of activity or health, a night, a workout or a sit, and forward again up to
 * today. Moving only reads what is on the phone. Today follows the clock: the dashboard moves on
 * at midnight while the user looks at today, and stays on a day the user picked.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val data: TrainingData,
    clock: Clock,
    /** The user's daily goals, followed live so an edit shows at once. */
    goals: Flow<DailyGoals> = flowOf(DailyGoals()),
    /** Today, following the clock (see [app.fit100companion.Today]); fixed to the clock's day by default. */
    today: Flow<LocalDate> = flowOf(LocalDate.now(clock)),
) : ViewModel() {
    /** The day the user picked; null while they look at today, which moves on with the clock. */
    private val picked = MutableStateFlow<LocalDate?>(null)

    val state: StateFlow<HomeUiState?> = today.flatMapLatest { now ->
        combine(
            data.isSample,
            data.sessions(),
            data.daily(FIRST_DAY, now),
            data.health(FIRST_DAY, now),
            data.hiddenWatchSessions,
        ) { sample, sessions, daily, health, hidden -> Inputs(sample, sessions, daily, health, hidden) }
            .combine(goals) { inputs, dailyGoals -> inputs to dailyGoals }
            .combine(picked) { (it, dailyGoals), chosen ->
                val days = DashboardDays.of(now, it.daily, it.health, it.sessions)
                val day = days.nearest(chosen ?: now)
                HomeUiState(
                    isSample = it.sample,
                    dashboard = Dashboards.build(day, it.daily, it.health, it.sessions, dailyGoals, weekEnd = days.weekEnd(day)),
                    hiddenWatchSessions = it.hidden,
                    days = days,
                    hasData = it.sessions.isNotEmpty() || it.daily.isNotEmpty() || it.health.isNotEmpty(),
                )
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun showWatchData() = data.showWatchData()

    /** Moves to the day before the one shown, while the phone holds data that far back. */
    fun showPreviousDay() {
        val shown = state.value ?: return
        shown.days.previous(shown.day)?.let { pick(it, shown.today) }
    }

    /** Moves to the day after the one shown, never past today. */
    fun showNextDay() {
        val shown = state.value ?: return
        shown.days.next(shown.day)?.let { pick(it, shown.today) }
    }

    /** Shows [date], if it is one of the days the user can move between. */
    fun showDay(date: LocalDate) {
        val shown = state.value ?: return
        if (date in shown.days) pick(date, shown.today)
    }

    fun showToday() {
        picked.value = null
    }

    /** Picks [date]; today is no pick, so the dashboard keeps following the clock from it. */
    private fun pick(date: LocalDate, today: LocalDate) {
        picked.value = date.takeIf { it != today }
    }

    private data class Inputs(
        val sample: Boolean,
        val sessions: List<SessionOverview>,
        val daily: List<DailyActivity>,
        val health: List<DailyHealth>,
        val hidden: Int,
    )

    private companion object {
        /** Earlier than any day the watch or an import can hold, so every stored day is read. */
        val FIRST_DAY: LocalDate = LocalDate.of(2000, 1, 1)
    }
}
