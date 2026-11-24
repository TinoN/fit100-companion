package app.fit100companion.ui.analysis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.AppSettings
import app.fit100companion.data.TrainingData
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.ExportedFile
import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.SessionAnalysis
import app.fit100companion.sample.SampleData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface AnalysisUiState {
    data object Loading : AnalysisUiState

    data object NotFound : AnalysisUiState

    /**
     * The session, analysed. [title] is the user's name for it (null for its default title); it
     * follows a rename without analysing the session again. [canEdit] says whether the user can
     * rename or delete it, which they can for every session of theirs, never for a sample one.
     */
    data class Ready(
        val analysis: SessionAnalysis,
        val isSample: Boolean,
        val title: String? = analysis.session.title,
        val canEdit: Boolean = !isSample,
    ) : AnalysisUiState

    /** The user deleted the session; the screen closes. */
    data object Deleted : AnalysisUiState
}

/** What the user picked: a moment on the charts, or one split. Only one at a time. */
data class Selection(val offsetSeconds: Int? = null, val splitNumber: Int? = null)

class AnalysisViewModel(
    private val sessionId: String,
    private val data: TrainingData,
    private val exporter: SessionExporter,
    private val settings: AppSettings,
) : ViewModel() {
    private val _state = MutableStateFlow<AnalysisUiState>(AnalysisUiState.Loading)
    val state: StateFlow<AnalysisUiState> = _state.asStateFlow()

    private val _selection = MutableStateFlow(Selection())
    val selection: StateFlow<Selection> = _selection.asStateFlow()

    val mapTiles: StateFlow<Boolean> = settings.mapTiles

    init {
        viewModelScope.launch {
            val session = data.session(sessionId)
            _state.value = if (session == null) {
                AnalysisUiState.NotFound
            } else {
                AnalysisUiState.Ready(
                    withContext(Dispatchers.Default) { SessionAnalysis(session) },
                    isSample = SampleData.isSample(sessionId),
                    canEdit = data.canEdit(sessionId),
                )
            }
        }
    }

    private val _editFailure = MutableStateFlow<String?>(null)

    /** Why the user's last rename or delete did not go through, until [clearEditFailure]. */
    val editFailure: StateFlow<String?> = _editFailure.asStateFlow()

    /** Renames the session; null gives it its default title back. */
    fun rename(title: String?) = edit { ready ->
        data.rename(sessionId, title)
        _state.value = ready.copy(title = TrainingData.normalizedTitle(title))
    }

    /** Deletes the session and its raw records; the state becomes [AnalysisUiState.Deleted]. */
    fun delete() = edit {
        data.delete(sessionId)
        _state.value = AnalysisUiState.Deleted
    }

    fun clearEditFailure() {
        _editFailure.value = null
    }

    private fun edit(block: suspend (AnalysisUiState.Ready) -> Unit) {
        val ready = state.value as? AnalysisUiState.Ready ?: return
        if (!ready.canEdit) return
        viewModelScope.launch {
            try {
                block(ready)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _editFailure.value = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun selectMoment(offsetSeconds: Int) {
        _selection.value = Selection(offsetSeconds = offsetSeconds)
    }

    fun toggleSplit(number: Int) {
        _selection.value = if (_selection.value.splitNumber == number) Selection() else Selection(splitNumber = number)
    }

    fun clearSelection() {
        _selection.value = Selection()
    }

    fun enableMapTiles() = settings.setMapTiles(true)

    fun availableFormats(): List<ExportFormat> =
        (state.value as? AnalysisUiState.Ready)?.let { exporter.availableFormats(it.analysis.session) }.orEmpty()

    /** Builds the export file with the existing export engine, off the main thread, under the session's current title. */
    suspend fun export(format: ExportFormat): ExportedFile {
        val ready = state.value as AnalysisUiState.Ready
        val raw = if (format == ExportFormat.JSON_ARCHIVE) data.rawRecords(sessionId) else emptyList()
        val session = ready.analysis.session.copy(title = ready.title)
        return withContext(Dispatchers.Default) { exporter.export(session, format, raw) }
    }
}
