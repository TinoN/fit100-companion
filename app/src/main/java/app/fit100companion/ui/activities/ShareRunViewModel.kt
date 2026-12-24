package app.fit100companion.ui.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.export.BatchExport
import app.fit100companion.export.ShareRun
import app.fit100companion.export.ShareRunStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class ShareRunUiState(
    val run: ShareRun,
    /** A file of the run is no longer there, such as after the phone cleared the app's cache. */
    val gone: Boolean = false,
    /** The files are being written again. */
    val preparing: Boolean = false,
    /** The user asked for another app: the share sheet comes up for the next file. */
    val willAsk: Boolean = false,
    /** The file to open now, after the user's tap. Never restored: a new app start opens nothing. */
    val open: Int? = null,
)

/** The open [ShareRun], if any: where it stands and what the user does next. */
class ShareRunViewModel(
    val store: ShareRunStore,
    private val data: TrainingData,
    private val batch: BatchExport,
    /** The private folder for the files of a run, emptied. */
    private val runFolder: () -> File,
) : ViewModel() {
    private val _state = MutableStateFlow(store.run?.let { ShareRunUiState(it, gone = isGone(it)) })
    val state: StateFlow<ShareRunUiState?> = _state.asStateFlow()
    private var exporting: Job? = null

    /** Begins a run over files just written, and opens the first: the user has just asked for it. */
    fun start(run: ShareRun) {
        store.end()
        store.run = run
        _state.value = ShareRunUiState(run, open = 0)
    }

    /** Opens the next file. */
    fun next() = request { it.next }

    /** Opens the last opened file once more. */
    fun again() = request { it.last }

    private fun request(index: (ShareRun) -> Int?) = _state.update { state ->
        val wanted = state?.run?.let(index)
        when {
            state == null || wanted == null || wanted !in state.run.items.indices -> state
            isGone(state.run) -> state.copy(gone = true)
            else -> state.copy(open = wanted)
        }
    }

    /** The file at [index] was handed to the share sheet or the chosen app. */
    fun opened(index: Int) = change(willAsk = false) {
        it.copy(next = if (index == it.next) index + 1 else it.next, last = index)
    }

    /** Passes over the next file. */
    fun skip() = change(willAsk = _state.value?.willAsk == true) { it.copy(next = (it.next + 1).coerceAtMost(it.items.size)) }

    /** Forgets the chosen app, so the share sheet asks again. */
    fun useAnotherApp() {
        store.app = null
        _state.update { it?.copy(willAsk = true) }
    }

    /** Ends the run, whether every file was opened or not. */
    fun stop() {
        exporting?.cancel()
        store.end()
        _state.value = null
    }

    /** Writes the run's files again, for those activities still there, and starts over from the first. */
    fun startAgain() {
        val old = _state.value?.run ?: return
        if (exporting?.isActive == true) return
        _state.value = ShareRunUiState(old, gone = true, preparing = true)
        exporting = viewModelScope.launch {
            try {
                val byId = data.sessions().first().associateBy { it.id }
                val sessions = old.items.mapNotNull { byId[it.sessionId] }
                val result = batch.export(sessions, old.format, runFolder())
                val missing = result.unavailable.mapTo(HashSet()) { it.session.id }
                if (result.files.isEmpty()) {
                    stop()
                } else {
                    start(ShareRun.of(old.format, sessions.filter { it.id !in missing }, result.files))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = ShareRunUiState(old, gone = true)
            }
        }
    }

    private fun change(willAsk: Boolean, change: (ShareRun) -> ShareRun) {
        val run = change(_state.value?.run ?: return)
        store.run = run
        _state.value = ShareRunUiState(run, willAsk = willAsk)
    }

    private fun isGone(run: ShareRun) = run.items.any { !store.file(it).isFile }
}
