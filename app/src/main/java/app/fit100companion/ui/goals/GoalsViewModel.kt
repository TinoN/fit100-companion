package app.fit100companion.ui.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.GoalSettings
import app.fit100companion.insights.DailyGoals
import app.fit100companion.insights.GoalEntry
import app.fit100companion.insights.GoalInput
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalRules
import app.fit100companion.insights.with
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** One goal's field: what the user typed and what it reads as. */
data class GoalField(val kind: GoalKind, val text: String, val entry: GoalEntry)

data class GoalsUiState(
    /** One field per goal, in [GoalKind] order. */
    val fields: List<GoalField>,
    /** The goals stored now; a field that cannot be read leaves its goal as it was. */
    val saved: DailyGoals,
) {
    val isDefault: Boolean get() = saved == GoalRules.Defaults

    fun field(kind: GoalKind): GoalField = fields.first { it.kind == kind }
}

/**
 * Edits the daily goals. Every value that reads well and lies in its range is saved at once; a
 * field that does not keeps the goal as it was and says why. Nothing here reaches the watch.
 */
class GoalsViewModel(private val settings: GoalSettings, private val input: GoalInput) : ViewModel() {
    private val texts = MutableStateFlow(textsFor(settings.goals.value))

    val state: StateFlow<GoalsUiState> = combine(texts, settings.goals, ::uiState)
        .stateIn(viewModelScope, SharingStarted.Eagerly, uiState(texts.value, settings.goals.value))

    fun edit(kind: GoalKind, text: String) {
        texts.update { it + (kind to text) }
        val entry = input.read(kind, text)
        if (entry is GoalEntry.Valid) settings.setGoals(settings.goals.value.with(kind, entry.value))
    }

    /** One step down (or up with [up]) from what the field holds, kept within the goal's range. */
    fun step(kind: GoalKind, up: Boolean) {
        val from = when (val entry = input.read(kind, texts.value.getValue(kind))) {
            is GoalEntry.Valid -> entry.value
            is GoalEntry.OutOfRange -> entry.value
            GoalEntry.Unreadable -> settings.goals.value.target(kind)
        }
        val next = if (up) GoalRules.stepUp(kind, from) else GoalRules.stepDown(kind, from)
        edit(kind, input.format(kind, next))
    }

    fun resetToDefaults() {
        settings.resetGoals()
        texts.value = textsFor(GoalRules.Defaults)
    }

    private fun textsFor(goals: DailyGoals): Map<GoalKind, String> = GoalKind.entries.associateWith { input.format(it, goals.target(it)) }

    private fun uiState(texts: Map<GoalKind, String>, saved: DailyGoals) = GoalsUiState(
        fields = GoalKind.entries.map { kind -> texts.getValue(kind).let { GoalField(kind, it, input.read(kind, it)) } },
        saved = saved,
    )
}
