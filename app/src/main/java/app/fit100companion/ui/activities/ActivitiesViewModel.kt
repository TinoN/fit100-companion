package app.fit100companion.ui.activities

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.data.TrainingData
import app.fit100companion.insights.ActivityFilter
import app.fit100companion.insights.ActivityLists
import app.fit100companion.insights.DateFilter
import app.fit100companion.insights.MonthGroup
import app.fit100companion.insights.PeriodSummary
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.SessionImport
import app.fit100companion.model.SportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
)

/** Where importing files stands; the last summary stays until the user dismisses it. */
sealed interface ImportState {
    data object Idle : ImportState

    /** [done] of [total] files are imported; a total of zero means the files are still being looked for. */
    data class Importing(val done: Int = 0, val total: Int = 0) : ImportState

    data class Finished(val summary: ImportSummary) : ImportState
}

class ActivitiesViewModel(private val data: TrainingData, clock: Clock, private val imports: SessionImport) : ViewModel() {
    private val today = LocalDate.now(clock)
    private val filter = MutableStateFlow(ActivityFilter())
    private val importState = MutableStateFlow<ImportState>(ImportState.Idle)

    val state: StateFlow<ActivitiesUiState?> = combine(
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
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun toggleSport(sport: SportKind) = filter.update { it.toggle(sport) }

    fun clearSports() = filter.update { it.copy(sports = emptySet()) }

    fun setDates(dates: DateFilter) = filter.update { it.copy(dates = dates) }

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
        filter.value = ActivityFilter()
    }
}
