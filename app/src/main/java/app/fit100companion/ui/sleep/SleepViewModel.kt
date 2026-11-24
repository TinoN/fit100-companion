package app.fit100companion.ui.sleep

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.insights.SleepWeek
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

/** What the Sleep screen shows: the week of nights up to the morning shown, and how far it can move. */
data class SleepUiState(
    val week: SleepWeek,
    val today: LocalDate,
    /** The morning of the first night the phone holds; null without any. */
    val firstNight: LocalDate?,
) {
    val date: LocalDate get() = week.date

    /** An earlier night is held, so the screen can move back to it. */
    val canShowPrevious: Boolean get() = firstNight != null && date.isAfter(firstNight)

    val canShowNext: Boolean get() = date.isBefore(today)
}

/**
 * The Sleep screen, opened on the night that ended on the morning [start] (the dashboard's day).
 * The user can move night by night, back to the first night the phone holds and forward to
 * today's. Moving only reads what is on the phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepViewModel(
    data: TrainingData,
    start: LocalDate,
    clock: Clock,
    /** Today, following the clock (see [app.fit100companion.Today]); fixed to the clock's day by default. */
    today: Flow<LocalDate> = flowOf(LocalDate.now(clock)),
) : ViewModel() {
    private val selected = MutableStateFlow(start)

    val state: StateFlow<SleepUiState?> = today.flatMapLatest { now ->
        data.health(FIRST_DAY, now).combine(selected) { health, date ->
            val firstNight = health.firstOrNull { it.sleep != null }?.date?.let(LocalDate::parse)
            SleepUiState(SleepWeek.of(minOf(date, now), health), now, firstNight)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun showPrevious() {
        val shown = state.value ?: return
        if (shown.canShowPrevious) selected.value = shown.date.minusDays(1)
    }

    fun showNext() {
        val shown = state.value ?: return
        if (shown.canShowNext) selected.value = shown.date.plusDays(1)
    }

    /** Shows the night that ended on [date], one of the week's mornings. */
    fun show(date: LocalDate) {
        val shown = state.value ?: return
        if (!date.isAfter(shown.today)) selected.value = date
    }

    private companion object {
        /** Earlier than any day the watch or an import can hold, so every stored night is read. */
        val FIRST_DAY: LocalDate = LocalDate.of(2000, 1, 1)
    }
}
