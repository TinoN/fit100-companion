package app.fit100companion.ui.heartrate

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.heartrate.HeartRateLink
import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.heartrate.LiveHeartRateMonitor
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.sync.WatchController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The live heart-rate screen: the watch's heart rate as it arrives, a recording on request, and
 * the recordings kept on the phone. The connection is opened only while the screen is shown,
 * never while a watch sync runs, and closed when the screen is left; see [LiveHeartRateMonitor].
 */
class LiveHeartRateViewModel(
    link: HeartRateLink,
    recordings: HeartRateRecordings,
    watch: WatchController,
    /** Saves recordings; it outlives the screen, so a recording stopped by leaving the screen is still saved. */
    persistScope: CoroutineScope,
    now: () -> Long,
) : ViewModel() {
    private val monitor = LiveHeartRateMonitor(
        link = link,
        recordings = recordings,
        syncRunning = watch.state.map { it.phase.busy },
        scope = viewModelScope,
        persistScope = persistScope,
        now = now,
    )

    val state: StateFlow<LiveHeartRateState> = monitor.state

    /** The saved recordings, newest first; null until they are read. */
    val saved: StateFlow<List<HeartRateRecording>?> =
        recordings.recordings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val watchName: StateFlow<String?> =
        watch.state.map { it.paired?.name }.stateIn(viewModelScope, SharingStarted.Eagerly, watch.state.value.paired?.name)

    fun setShown(shown: Boolean) = monitor.setShown(shown)

    fun retry() = monitor.retry()

    fun startRecording() = monitor.startRecording()

    fun stopRecording() = monitor.stopRecording()

    override fun onCleared() = monitor.close()
}

/** One saved recording with all its readings. */
class HeartRateRecordingViewModel(private val id: Long, private val recordings: HeartRateRecordings) : ViewModel() {
    sealed interface UiState {
        data object Loading : UiState

        /** Not on the phone (any more). */
        data object Missing : UiState
        data class Loaded(val recording: HeartRateRecording, val samples: List<HeartRateSample>) : UiState
        data object Deleted : UiState
    }

    private val mutable = MutableStateFlow<UiState>(UiState.Loading)
    val state: StateFlow<UiState> = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            val recording = recordings.recording(id)
            mutable.value = if (recording == null) UiState.Missing else UiState.Loaded(recording, recordings.samples(id))
        }
    }

    fun delete() {
        viewModelScope.launch {
            try {
                recordings.delete(id)
                mutable.value = UiState.Deleted
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // The recording stays as it is; the screen keeps showing it.
            }
        }
    }
}
