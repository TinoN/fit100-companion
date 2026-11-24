package app.fit100companion.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.fit100companion.insights.DailyGoals
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalRules
import app.fit100companion.insights.with
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's daily goals: the app's own targets for the rings, bars and calendar. They are kept
 * on the phone only and are never sent to the watch.
 */
interface GoalSettings {
    val goals: StateFlow<DailyGoals>

    /** Stores [goals], which must lie within [GoalRules]. */
    fun setGoals(goals: DailyGoals)

    /** Goes back to the app's default goals, also when a later version changes them. */
    fun resetGoals()
}

/** [GoalSettings] in the app's private shared preferences. A stored value out of range reads as the default. */
class PreferenceGoalSettings(context: Context) : GoalSettings {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    override val goals: StateFlow<DailyGoals> = state.asStateFlow()

    private fun read(): DailyGoals = GoalKind.entries.fold(GoalRules.Defaults) { goals, kind ->
        val stored = prefs.getLong(key(kind), UNSET)
        if (stored in GoalRules.range(kind)) goals.with(kind, stored) else goals
    }

    override fun setGoals(goals: DailyGoals) {
        require(GoalRules.isValid(goals)) { "goals out of range: $goals" }
        prefs.edit { GoalKind.entries.forEach { putLong(key(it), goals.target(it)) } }
        state.value = goals
    }

    override fun resetGoals() {
        prefs.edit { clear() }
        state.value = GoalRules.Defaults
    }

    private companion object {
        const val FILE = "goals"
        const val UNSET = -1L

        fun key(kind: GoalKind): String = when (kind) {
            GoalKind.STEPS -> "steps"
            GoalKind.CALORIES -> "calories_kcal"
            GoalKind.DISTANCE -> "distance_meters"
            GoalKind.ACTIVE_TIME -> "active_minutes"
            GoalKind.SLEEP -> "sleep_minutes"
        }
    }
}

/** In-memory goals for tests and previews. */
class InMemoryGoalSettings(initial: DailyGoals = GoalRules.Defaults) : GoalSettings {
    private val state = MutableStateFlow(initial)

    override val goals: StateFlow<DailyGoals> = state.asStateFlow()

    override fun setGoals(goals: DailyGoals) {
        require(GoalRules.isValid(goals)) { "goals out of range: $goals" }
        state.value = goals
    }

    override fun resetGoals() {
        state.value = GoalRules.Defaults
    }
}
