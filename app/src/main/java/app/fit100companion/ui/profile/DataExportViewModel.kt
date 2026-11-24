package app.fit100companion.ui.profile

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fit100companion.export.AutoBackup
import app.fit100companion.export.AutoBackupState
import app.fit100companion.export.BackupPrefs
import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.ExportSource
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.export.bulk.ExportInventory
import app.fit100companion.export.bulk.ExportSelection
import app.fit100companion.export.bulk.PortableExport
import app.fit100companion.export.bulk.PortableExportPlan
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.SessionImport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate

/** Where an export goes: a document the user picked to save into, or a file handed to the share sheet. */
interface ExportDestinations {
    /** Opens the document the user picked; null when it cannot be written. */
    fun openDocument(uri: Uri): OutputStream?

    /** A new file to write an export into, before it is shared. */
    fun shareFile(fileName: String): File

    /** Keeps the permission to the folder [tree] the user picked for the automatic backup; returns it with its name. */
    fun rememberFolder(tree: Uri): BackupPrefs.StoredFolder = BackupPrefs.StoredFolder(tree.toString(), tree.lastPathSegment.orEmpty())
}

/** What the Profile's export and backup cards show. */
data class DataExportState(
    /** Null while the phone's data is being counted. */
    val inventory: ExportInventory? = null,
    /** The days and choices of the portable export; null while nothing is on the phone. */
    val selection: ExportSelection? = null,
    /** Live heart-rate recordings on the phone, which only the backup holds. */
    val heartRateRecordings: Int = 0,
    val work: DataExportState.Work = Work.Idle,
    val outcome: DataExportState.Outcome? = null,
) {
    /** What the portable export of [selection] holds. */
    val plan: PortableExportPlan? get() = selection?.let { inventory?.plan(it) }

    /** Days with any daily data on the phone, as the backup holds them. */
    val backupDays: Int
        get() = inventory?.let { inv -> (inv.dailyActivity.map { it.date } + inv.dailyHealth.map { it.date }).toSet().size } ?: 0

    val isEmpty: Boolean get() = inventory != null && selection == null && heartRateRecordings == 0

    sealed interface Work {
        data object Idle : Work

        /** [done] of [total] entries of the ZIP are written; [backup] says whether it is the backup. */
        data class Exporting(val done: Int = 0, val total: Int = 0, val backup: Boolean = false) : Work

        data object Restoring : Work
    }

    /** How the last export, backup or restore ended; [backup] says which card it belongs to. */
    sealed interface Outcome {
        val backup: Boolean

        data class Saved(val fileName: String, override val backup: Boolean) : Outcome

        data class Failed(val reason: String, override val backup: Boolean) : Outcome

        data class Restored(val summary: ImportSummary) : Outcome {
            override val backup: Boolean get() = true
        }
    }
}

/** A file ready for the share sheet. */
data class ShareRequest(val file: File, val mimeType: String, val backup: Boolean)

/**
 * Exports everything at once, from Profile: the portable export (FIT trainings, the sits and,
 * when chosen, daily data as CSV, for other apps) of the days the user picks, by default every
 * day anything is on the phone, and the full backup (everything, lossless, for this app to read
 * back), which it also restores through the app's import. Files are written off the main thread
 * straight into the document the user picked, or into a file for the share sheet.
 */
class DataExportViewModel(
    private val source: ExportSource,
    private val imports: SessionImport,
    private val destinations: ExportDestinations,
    private val metadata: ExportMetadata,
    private val clock: Clock,
    /** The automatic backup into the user's folder; null where there is none. */
    private val backups: AutoBackup? = null,
) : ViewModel() {
    private val mutable = MutableStateFlow(DataExportState())
    val state: StateFlow<DataExportState> = mutable.asStateFlow()

    private val pendingShare = MutableStateFlow<ShareRequest?>(null)

    /** A file written for the share sheet, until the screen has handed it over ([shareShown]). */
    val share: StateFlow<ShareRequest?> = pendingShare.asStateFlow()

    /** The automatic backup's folder, its last backup, and a failure to fix. */
    val autoBackup: StateFlow<AutoBackupState> = backups?.state ?: MutableStateFlow(AutoBackupState()).asStateFlow()

    /** Whether this app keeps an automatic backup at all. */
    val hasAutoBackup: Boolean get() = backups != null

    /** Whether the user picked the days; otherwise they follow what is on the phone. */
    private var ownDays = false

    init {
        refresh()
    }

    /** Counts what is on the phone again, as when Profile is shown. */
    fun refresh() {
        viewModelScope.launch {
            try {
                val inventory = withContext(Dispatchers.IO) {
                    ExportInventory(
                        trainings = source.sessions(),
                        meditations = source.meditations(),
                        dailyActivity = source.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY),
                        dailyHealth = source.dailyHealth(ExportSource.FIRST_DAY, ExportSource.LAST_DAY),
                    )
                }
                val recordings = withContext(Dispatchers.IO) { source.heartRateRecordings().size }
                mutable.update { s ->
                    val default = inventory.defaultSelection()
                    val selection = when {
                        default == null -> null
                        ownDays && s.selection != null -> s.selection
                        else -> default.copy(includeDaily = s.selection?.includeDaily ?: false)
                    }
                    s.copy(inventory = inventory, selection = selection, heartRateRecordings = recordings)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutable.update { it.copy(outcome = DataExportState.Outcome.Failed(e.message ?: e.javaClass.simpleName, backup = false)) }
            }
        }
    }

    /** Exports the days from [from] to [to], both included, in either order. */
    fun setDays(from: LocalDate, to: LocalDate) {
        ownDays = true
        mutable.update { s -> s.copy(selection = s.selection?.let { ExportSelection(minOf(from, to), maxOf(from, to), it.includeDaily) }) }
    }

    /** Back to every day anything is on the phone. */
    fun showAllDays() {
        ownDays = false
        mutable.update { s ->
            val default = s.inventory?.defaultSelection()
            s.copy(selection = default?.copy(includeDaily = s.selection?.includeDaily ?: false))
        }
    }

    fun setIncludeDaily(include: Boolean) = mutable.update { s -> s.copy(selection = s.selection?.copy(includeDaily = include)) }

    fun exportFileName(): String? = state.value.selection?.let(PortableExport::fileName)

    fun backupFileName(): String = FullBackup.fileName(LocalDate.now(clock))

    /** Writes the portable export into the document [uri] the user picked. */
    fun saveExport(uri: Uri) {
        val name = exportFileName() ?: return
        exportOnce(backup = false) {
            writeExport(destinations.openDocument(uri) ?: throw IOException("the chosen file cannot be written"))
            DataExportState.Outcome.Saved(name, backup = false)
        }
    }

    /** Writes the portable export into a file and hands it to the share sheet. */
    fun shareExport() {
        val name = exportFileName() ?: return
        exportOnce(backup = false) {
            val file = destinations.shareFile(name)
            writeExport(file.outputStream())
            pendingShare.value = ShareRequest(file, PortableExport.MIME_TYPE, backup = false)
            null
        }
    }

    /** Writes the full backup into the document [uri] the user picked. */
    fun saveBackup(uri: Uri) {
        val name = backupFileName()
        exportOnce(backup = true) {
            writeBackup(destinations.openDocument(uri) ?: throw IOException("the chosen file cannot be written"))
            DataExportState.Outcome.Saved(name, backup = true)
        }
    }

    /** Writes the full backup into a file and hands it to the share sheet. */
    fun shareBackup() {
        val name = backupFileName()
        exportOnce(backup = true) {
            val file = destinations.shareFile(name)
            writeBackup(file.outputStream())
            pendingShare.value = ShareRequest(file, FullBackup.MIME_TYPE, backup = true)
            null
        }
    }

    /** Restores the backup in [uri] through the app's own import, which keeps everything on the phone and adds what it lacks. */
    fun restore(uri: Uri) {
        if (state.value.work != DataExportState.Work.Idle) return
        mutable.update { it.copy(work = DataExportState.Work.Restoring, outcome = null) }
        viewModelScope.launch {
            val summary = imports.importFiles(listOf(uri))
            mutable.update { it.copy(work = DataExportState.Work.Idle, outcome = DataExportState.Outcome.Restored(summary)) }
            refresh()
        }
    }

    /** The user picked [tree] as the automatic backup's folder: kept, and a first backup written into it at once. */
    fun chooseBackupFolder(tree: Uri) {
        val backups = backups ?: return
        val folder = try {
            destinations.rememberFolder(tree)
        } catch (e: Exception) {
            mutable.update { it.copy(outcome = DataExportState.Outcome.Failed(e.message ?: e.javaClass.simpleName, backup = true)) }
            return
        }
        backups.setFolder(folder)
        backUpNow()
    }

    /** Writes the backup into the user's folder now. */
    fun backUpNow() {
        val backups = backups ?: return
        viewModelScope.launch { backups.backUp() }
    }

    fun dismissOutcome() = mutable.update { it.copy(outcome = null) }

    /** The share sheet has the file. */
    fun shareShown() {
        pendingShare.value = null
    }

    private suspend fun writeExport(out: OutputStream) {
        val plan = state.value.plan ?: return
        withContext(Dispatchers.IO) {
            out.use { PortableExport.write(plan, source, it, metadata, clock) { done, total -> progress(done, total) } }
        }
    }

    private suspend fun writeBackup(out: OutputStream) {
        withContext(Dispatchers.IO) {
            out.use { FullBackup.write(source, it, metadata, clock) { done, total -> progress(done, total) } }
        }
    }

    private fun progress(done: Int, total: Int) = mutable.update { s ->
        val backup = (s.work as? DataExportState.Work.Exporting)?.backup ?: false
        s.copy(work = DataExportState.Work.Exporting(done, total, backup))
    }

    /** Runs one export at a time; [block] returns how it ended, or null when the share sheet says so. */
    private fun exportOnce(backup: Boolean, block: suspend () -> DataExportState.Outcome?) {
        if (state.value.work != DataExportState.Work.Idle) return
        mutable.update { it.copy(work = DataExportState.Work.Exporting(backup = backup), outcome = null) }
        viewModelScope.launch {
            val outcome = try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                DataExportState.Outcome.Failed(e.message ?: e.javaClass.simpleName, backup)
            }
            mutable.update { it.copy(work = DataExportState.Work.Idle, outcome = outcome) }
        }
    }
}
