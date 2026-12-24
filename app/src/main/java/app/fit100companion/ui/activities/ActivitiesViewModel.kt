package app.fit100companion.ui.activities

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.export.BatchExport
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.ActivityFilter
import app.fit100companion.insights.ActivityLists
import app.fit100companion.insights.DateFilter
import app.fit100companion.insights.MonthGroup
import app.fit100companion.insights.PeriodSummary
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.SessionImport
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock
import java.time.LocalDate

data class ActivitiesUiState(
    val isSample: Boolean,
    val today: LocalDate,
    /** Sports the user has sessions for, as filter chips. */
    val sports: List<SportKind>,
    val filter: ActivityFilter,
    val summary: PeriodSummary,
    val groups: List<MonthGroup>,
    /** Sessions before filtering, to tell "no data" from "nothing matches". */
    val totalCount: Int,
    /** Workouts from the watch that sample data hides; see [TrainingData.hiddenWatchSessions]. */
    val hiddenWatchSessions: Int = 0,
    val import: ImportState = ImportState.Idle,
    /** The sessions picked for sharing, among those shown; null outside the selection mode. */
    val selection: Set<String>? = null,
) {
    /** The picked sessions, in the list's order. */
    val selected: List<SessionOverview>
        get() = selection?.let { picked -> groups.flatMap { it.sessions }.filter { it.id in picked } }.orEmpty()
}

/** Where sharing the picked sessions stands. */
sealed interface ShareState {
    data object Idle : ShareState

    data class Exporting(val done: Int, val total: Int) : ShareState

    /** Some picked sessions have no [format]; [files] are those of the others, empty when none has one. */
    data class Unavailable(
        val format: ExportFormat,
        val missing: List<app.fit100companion.export.Unavailable>,
        /** What would go out without them. */
        val rest: Ready,
    ) : ShareState

    /** The files to hand on now, those of [sessions] in order; all at once, or [oneByOne]. */
    data class Ready(val format: ExportFormat, val sessions: List<SessionOverview>, val files: List<File>, val oneByOne: Boolean) : ShareState

    data class Failed(val reason: String) : ShareState
}

/** Where importing files stands; the last summary stays until the user dismisses it. */
sealed interface ImportState {
    data object Idle : ImportState

    /** [done] of [total] files are imported; a total of zero means the files are still being looked for. */
    data class Importing(val done: Int = 0, val total: Int = 0) : ImportState

    data class Finished(val summary: ImportSummary) : ImportState
}

class ActivitiesViewModel(
    private val data: TrainingData,
    clock: Clock,
    private val imports: SessionImport,
    private val exporter: SessionExporter,
    /** The private folder the shared files go into, emptied. */
    private val exportFolder: () -> File,
    /** The private folder for files sent one by one, emptied. */
    private val runFolder: () -> File,
    private val batch: BatchExport = BatchExport(data, exporter),
) : ViewModel() {
    private val today = LocalDate.now(clock)
    private val filter = MutableStateFlow(ActivityFilter())
    private val importState = MutableStateFlow<ImportState>(ImportState.Idle)

    private val selection = MutableStateFlow<Set<String>?>(null)

    private val listed = combine(
        data.isSample, data.sessions(), filter, data.hiddenWatchSessions, importState,
    ) { sample, sessions, f, hidden, import ->
        val shown = f.apply(sessions, today)
        ActivitiesUiState(
            isSample = sample,
            today = today,
            sports = ActivityLists.sportsIn(sessions),
            filter = f,
            summary = PeriodSummary.of(shown),
            groups = ActivityLists.byMonth(shown),
            totalCount = sessions.size,
            hiddenWatchSessions = hidden,
            import = import,
        )
    }

    val state: StateFlow<ActivitiesUiState?> = combine(listed, selection) { list, picked ->
        // What the filter hides, or was deleted, is not picked: nothing unseen is ever sent.
        val shown = list.groups.flatMapTo(HashSet()) { group -> group.sessions.map { it.id } }
        list.copy(selection = picked?.intersect(shown))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun toggleSport(sport: SportKind) = refilter { it.toggle(sport) }

    fun clearSports() = refilter { it.copy(sports = emptySet()) }

    fun setDates(dates: DateFilter) = refilter { it.copy(dates = dates) }

    /** Changes the filter; a picked session it hides stays unpicked when it comes back. */
    private fun refilter(change: (ActivityFilter) -> ActivityFilter) {
        state.value?.selection?.let { selection.value = it }
        filter.update(change)
    }

    /** Opens the selection mode, with [id] picked when given. */
    fun select(id: String? = null) {
        selection.value = setOfNotNull(id)
    }

    fun toggleSelected(id: String) {
        val picked = state.value?.selection ?: return
        selection.value = if (id in picked) picked - id else picked + id
    }

    fun clearSelection() {
        if (selection.value != null) selection.value = emptySet()
    }

    fun endSelection() {
        cancelShare()
        selection.value = null
    }

    /** The formats to offer: for one session those it has, as its own screen does; for several, all. */
    suspend fun shareFormats(): List<ExportFormat> {
        val only = state.value?.selected?.singleOrNull() ?: return ExportFormat.entries
        val session = data.session(only.id) ?: return ExportFormat.entries
        return exporter.availableFormats(session)
    }

    private val _share = MutableStateFlow<ShareState>(ShareState.Idle)
    val share: StateFlow<ShareState> = _share.asStateFlow()
    private var exporting: Job? = null

    /** Writes a file for each picked session; [share] then says what to hand on. */
    fun shareSelected(format: ExportFormat, oneByOne: Boolean = false) {
        val sessions = state.value?.selected.orEmpty()
        if (sessions.isEmpty() || exporting?.isActive == true) return
        _share.value = ShareState.Exporting(0, sessions.size)
        exporting = viewModelScope.launch {
            _share.value = try {
                val dir = if (oneByOne) runFolder() else exportFolder()
                val result = batch.export(sessions, format, dir) { done ->
                    _share.update { if (it is ShareState.Exporting) it.copy(done = done) else it }
                }
                val missing = result.unavailable.mapTo(HashSet()) { it.session.id }
                val ready = ShareState.Ready(format, sessions.filter { it.id !in missing }, result.files, oneByOne)
                if (result.unavailable.isEmpty()) ready else ShareState.Unavailable(format, result.unavailable, ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ShareState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** The user sends the sessions that have the format, without the others. */
    fun shareRest() {
        val state = _share.value as? ShareState.Unavailable ?: return
        if (state.rest.files.isNotEmpty()) _share.value = state.rest
    }

    /** Stops an export, or drops its result. */
    fun cancelShare() {
        exporting?.cancel()
        _share.value = ShareState.Idle
    }

    fun showWatchData() = data.showWatchData()

    /** Imports the GPX, TCX and FIT files the user picked; one import at a time. */
    fun importFiles(files: List<Uri>) {
        if (files.isEmpty()) return
        start { progress -> imports.importFiles(files, progress) }
    }

    /** Imports every GPX, TCX and FIT file in the folder the user picked. */
    fun importFolder(tree: Uri) = start { progress -> imports.importFolder(tree, progress) }

    private fun start(run: suspend (onProgress: (Int, Int) -> Unit) -> ImportSummary) {
        if (importState.value is ImportState.Importing) return
        importState.value = ImportState.Importing()
        viewModelScope.launch {
            val summary = run { done, total -> importState.value = ImportState.Importing(done, total) }
            importState.value = ImportState.Finished(summary)
        }
    }

    fun dismissImport() {
        if (importState.value is ImportState.Finished) importState.value = ImportState.Idle
    }

    private val _editFailure = MutableStateFlow<String?>(null)

    /** Why the user's last rename or delete did not go through, until [clearEditFailure]. */
    val editFailure: StateFlow<String?> = _editFailure.asStateFlow()

    /** Whether the user can rename or delete the session; see [TrainingData.canEdit]. */
    fun canEdit(id: String): Boolean = data.canEdit(id)

    /** Renames the session; null gives it its default title back. The list follows on its own. */
    fun rename(id: String, title: String?) = edit { data.rename(id, title) }

    /** Deletes the session and its raw records; the list follows on its own. */
    fun delete(id: String) = edit { data.delete(id) }

    fun clearEditFailure() {
        _editFailure.value = null
    }

    private fun edit(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _editFailure.value = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun reset() {
        refilter { ActivityFilter() }
    }
}
