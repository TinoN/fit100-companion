package app.fit100companion.sync

import android.content.Context
import androidx.core.content.edit
import app.fit100companion.protocol.sync.SyncDataType

/**
 * What the paired watch did with each trial type ([SyncDataType.trial]: stress and pool swims),
 * kept between syncs, so a type it does not serve is asked once and never again (freeze-safety
 * rule 2: a new request gets one bounded attempt).
 *
 * A trial type is noted as retired right before its first fetch is written, and only an answer
 * proves it: so a sync cut off on it, by a hung watch or the system ending the app, leaves it
 * retired too. A watch that answered it once keeps being asked; one that later leaves it
 * unanswered or stalls on it retires it after all.
 */
interface TrialTypes {
    fun state(type: SyncDataType): State

    fun set(type: SyncDataType, state: State)

    /** Forgets everything, for a different watch. */
    fun clear()

    enum class State {
        /** Never asked of this watch. */
        UNTRIED,

        /** The watch answered it. */
        ANSWERED,

        /** Never asked again. */
        RETIRED,
    }

    class InMemory : TrialTypes {
        private val states = mutableMapOf<SyncDataType, State>()

        override fun state(type: SyncDataType): State = states[type] ?: State.UNTRIED

        override fun set(type: SyncDataType, state: State) {
            states[type] = state
        }

        override fun clear() = states.clear()
    }
}

/** [TrialTypes] in the app's private shared preferences, written at once (a hang may follow). */
class PreferenceTrialTypes(context: Context) : TrialTypes {
    private val prefs = context.getSharedPreferences("sync_trial_types", Context.MODE_PRIVATE)

    override fun state(type: SyncDataType): TrialTypes.State =
        prefs.getString(type.name, null)?.let { name -> TrialTypes.State.entries.firstOrNull { it.name == name } } ?: TrialTypes.State.UNTRIED

    override fun set(type: SyncDataType, state: TrialTypes.State) = prefs.edit(commit = true) { putString(type.name, state.name) }

    override fun clear() = prefs.edit(commit = true) { clear() }
}
