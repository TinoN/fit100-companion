package app.fit100companion.ui.meditation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.MeditationPreferences
import app.fit100companion.data.MeditationSettings
import app.fit100companion.meditation.Gong
import app.fit100companion.meditation.GongPlayer
import app.fit100companion.meditation.GongTone
import app.fit100companion.meditation.MeditationPlan
import app.fit100companion.meditation.MeditationSits
import app.fit100companion.meditation.MeditationStatistics
import app.fit100companion.meditation.MeditationStats
import app.fit100companion.meditation.MeditationStore
import app.fit100companion.meditation.QuietAccess
import app.fit100companion.meditation.SitState
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The meditation tab: sets up the next sit, remembering the last setup, runs it with the app's
 * one timer ([MeditationSits]), and shows what the sits add up to.
 */
class MeditationViewModel(
    private val sits: MeditationSits,
    store: MeditationStore,
    private val settings: MeditationSettings,
    /** Whether the app may switch Do Not Disturb on; null where the phone has no such setting. */
    private val quietAccess: QuietAccess?,
    /** Whether a watch is paired, so its heart rate can be recorded. */
    watchPaired: Flow<Boolean>,
    /** Sounds a tone when the user picks it, apart from the gongs of a sit. */
    private val preview: GongPlayer,
    clock: Clock,
    firstDayOfWeek: DayOfWeek,
) : ViewModel() {
    private val today = LocalDate.now(clock)

    val preferences: StateFlow<MeditationPreferences> = settings.preferences

    val sit: StateFlow<SitState> = sits.state

    /** True from Start until the last gong has rung out; no new sit starts meanwhile. */
    val active: StateFlow<Boolean> = sits.active

    /** The user's sits, newest first; null until they are read. */
    val sessions: StateFlow<List<MeditationSession>?> = store.sessions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val stats: StateFlow<MeditationStats?> = store.sessions()
        .map { MeditationStatistics.of(it, today, firstDayOfWeek) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val watchPaired: StateFlow<Boolean> = watchPaired.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val quietGranted = MutableStateFlow(quietAccess?.granted() ?: false)

    /** Whether the user gave the app Do Not Disturb access; looked at again when the screen comes back. */
    val quietAllowed: StateFlow<Boolean> = quietGranted.asStateFlow()

    fun checkQuietAccess() {
        quietGranted.value = quietAccess?.granted() ?: false
    }

    fun quietSettings() = quietAccess?.settingsIntent()

    fun longer() = edit { it.copy(mainMinutes = MeditationPlan.stepUp(it.mainMinutes, MeditationPlan.MAIN_MINUTES)) }

    fun shorter() = edit { it.copy(mainMinutes = MeditationPlan.stepDown(it.mainMinutes, MeditationPlan.MAIN_MINUTES)) }

    fun setMetta(on: Boolean) = edit { it.copy(metta = on) }

    fun longerMetta() = edit { it.copy(mettaMinutes = MeditationPlan.stepUp(it.mettaMinutes, MeditationPlan.METTA_MINUTES)) }

    fun shorterMetta() = edit { it.copy(mettaMinutes = MeditationPlan.stepDown(it.mettaMinutes, MeditationPlan.METTA_MINUTES)) }

    fun longerSettle() = edit { it.copy(settleSeconds = MeditationPlan.stepUp(it.settleSeconds, MeditationPlan.SETTLE_SECONDS)) }

    fun shorterSettle() = edit { it.copy(settleSeconds = MeditationPlan.stepDown(it.settleSeconds, MeditationPlan.SETTLE_SECONDS)) }

    fun setRecordHeartRate(on: Boolean) = edit { it.copy(recordHeartRate = on) }

    fun setQuiet(on: Boolean) = edit { it.copy(quiet = on) }

    /** Keeps [tone] for the gongs and sounds it once. */
    fun chooseTone(tone: GongTone) {
        edit { it.copy(tone = tone) }
        preview.play(Gong.START)
    }

    /** Lets a tone that is being tried out fade away, as when the user leaves the tab. */
    fun quietPreview() = preview.silence()

    override fun onCleared() = preview.release()

    /** Starts a sit as set up; the heart rate only with a paired watch. */
    fun start() {
        // A tone still being tried out must not ring into the sit.
        preview.release()
        val prefs = preferences.value
        sits.start(prefs.plan, prefs.options.copy(recordHeartRate = prefs.recordHeartRate && watchPaired.value))
    }

    /** Ends the sit and keeps it as ended early. */
    fun end() = sits.stop()

    /** Ends the sit and drops it; only a sit under a minute is dropped, a longer one is kept. */
    fun discard() = sits.stop(discard = true)

    fun dismiss() = sits.dismiss()

    private fun edit(change: (MeditationPreferences) -> MeditationPreferences) = settings.update(change(settings.preferences.value))
}

/** One saved sit with its heart rate. */
class MeditationDetailViewModel(
    private val id: String,
    private val store: MeditationStore,
    /** Renames and deletes, the same way as from the activity list. */
    private val rename: suspend (String, String?) -> Unit,
    private val delete: suspend (String) -> Unit,
) : ViewModel() {
    sealed interface UiState {
        data object Loading : UiState

        /** Not on the phone (any more). */
        data object Missing : UiState

        data class Loaded(val session: MeditationSession, val heartRate: List<HeartRateSample>) : UiState

        data object Deleted : UiState
    }

    private val mutable = MutableStateFlow<UiState>(UiState.Loading)
    val state: StateFlow<UiState> = mutable.asStateFlow()

    private val failure = MutableStateFlow<String?>(null)

    /** Why the last rename or delete did not go through. */
    val editFailure: StateFlow<String?> = failure.asStateFlow()

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val session = store.session(id)
            mutable.value = if (session == null) UiState.Missing else UiState.Loaded(session, store.heartRate(id))
        }
    }

    fun rename(title: String?) = edit {
        rename(id, title)
        load()
    }

    fun delete() = edit {
        delete(id)
        mutable.value = UiState.Deleted
    }

    fun clearEditFailure() {
        failure.value = null
    }

    private fun edit(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failure.value = e.message ?: e.javaClass.simpleName
            }
        }
    }
}
