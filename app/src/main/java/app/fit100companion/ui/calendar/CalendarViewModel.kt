package app.fit100companion.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.insights.CalendarDay
import app.fit100companion.insights.CalendarMonth
import app.fit100companion.insights.Calendars
import app.fit100companion.insights.DailyGoals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth

data class CalendarUiState(
    val isSample: Boolean,
    val today: LocalDate,
    val month: CalendarMonth,
    /** The day whose workouts are shown below the month, if the user picked one in this month. */
    val selected: LocalDate?,
) {
    val selectedDay: CalendarDay? get() = selected?.let { month.day(it) }

    val isCurrentMonth: Boolean get() = month.month == YearMonth.from(today)

    /** Months after the current one hold nothing yet, so the calendar stops there. */
    val canShowNext: Boolean get() = month.month < YearMonth.from(today)
}

/** The training calendar: a month of history with workouts and daily-goal progress per day. Read only. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModel(private val data: TrainingData, clock: Clock, goals: Flow<DailyGoals>) : ViewModel() {
    private val today = LocalDate.now(clock)
    private val month = MutableStateFlow(YearMonth.from(today))
    private val selected = MutableStateFlow<LocalDate?>(today)

    private val calendar: Flow<CalendarMonth> = month.flatMapLatest { shown ->
        combine(
            data.sessions(),
            data.daily(shown.atDay(1), shown.atEndOfMonth()),
            data.health(shown.atDay(1), shown.atEndOfMonth()),
            goals,
        ) { sessions, daily, health, dailyGoals -> Calendars.month(shown, sessions, daily, health, dailyGoals) }
    }

    val state: StateFlow<CalendarUiState?> = combine(data.isSample, calendar, selected) { sample, shown, day ->
        CalendarUiState(sample, today, shown, day?.takeIf { YearMonth.from(it) == shown.month })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun previousMonth() = show(month.value.minusMonths(1))

    fun nextMonth() = show(month.value.plusMonths(1))

    /** Back to the current month with today picked. */
    fun showToday() {
        month.value = YearMonth.from(today)
        selected.value = today
    }

    /** Picks [date] to show its workouts; days still ahead hold nothing and cannot be picked. */
    fun select(date: LocalDate) {
        if (!date.isAfter(today)) selected.value = date
    }

    private fun show(target: YearMonth) {
        val current = YearMonth.from(today)
        val shown = if (target > current) current else target
        month.value = shown
        // Today stays picked in its own month; another month starts with no day picked.
        selected.value = if (shown == current) today else null
    }
}
