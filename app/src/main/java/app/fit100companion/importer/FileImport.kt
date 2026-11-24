package app.fit100companion.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import app.fit100companion.data.AppSettings
import app.fit100companion.data.TrainingRepository
import app.fit100companion.export.SessionArchiveCodec
import app.fit100companion.export.backup.BackupSink
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.export.backup.NotABackupException
import app.fit100companion.export.backup.RestoreSummary
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.sync.RawRecordReport
import app.fit100companion.sync.KeptImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.InputStream
import java.time.ZoneId

/** What importing a batch of files did, file by file and session by session. */
data class ImportSummary(
    /** How many files were looked at. */
    val files: Int,
    /** Sessions new on the phone (ids, in the order of the files). */
    val added: List<String> = emptyList(),
    /** Sessions read that were already on the phone: imported before, or found twice in this batch. */
    val existing: List<String> = emptyList(),
    /** Files that are neither GPX, TCX nor FIT. */
    val notActivityFiles: Int = 0,
    /** GPX, TCX or FIT files that hold no recording: planned routes, courses, workouts. */
    val noRecording: Int = 0,
    /** Files that could not be opened or read to their end, or are damaged. */
    val unreadable: Int = 0,
    /** Backups of this app that were restored; their sessions count among [added] and [existing]. */
    val backups: Int = 0,
    /** What the backups brought besides sessions: days of daily data, meditation sits, heart-rate recordings. */
    val restoredDays: Int = 0,
    val restoredMeditations: Int = 0,
    val restoredHeartRateRecordings: Int = 0,
    /** Raw-records exports of this app that were restored; their workouts count among [added] and [existing], their days among [restoredDays]. */
    val rawRecordFiles: Int = 0,
    /** Nights of sleep the raw-records exports brought or completed. */
    val restoredNights: Int = 0,
    /** Routes the raw-records exports joined to activities already on the phone. */
    val restoredRoutes: Int = 0,
) {
    /** The session to open after the import, when it found exactly one. */
    val onlySessionId: String? get() = (added + existing).singleOrNull()

    val foundAny: Boolean get() = added.isNotEmpty() || existing.isNotEmpty() || backups > 0 || rawRecordFiles > 0
}

/** One file of a picked folder. */
data class FolderFile(val uri: Uri, val name: String)

/** Brings activities from files onto the phone. */
interface SessionImport {
    /** Imports each of [files]; [onProgress] hears how many of them are done after each one. */
    suspend fun importFiles(files: List<Uri>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): ImportSummary

    /** Imports every GPX, TCX and FIT file in the folder [tree] and the folders inside it. */
    suspend fun importFolder(tree: Uri, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): ImportSummary
}

/**
 * Imports GPX, TCX and FIT files the user picked, one or many at once or a whole folder, into the
 * same store synced sessions live in, so each activity they hold is listed and analysed like one
 * from the watch, marked as imported from its format. The format is told by each file's content
 * ([ActivityFileImporter]); a file that fails is counted and the rest go on.
 *
 * The app's own files come back the same way: a full backup ([FullBackup]) is restored into
 * [restore], adding what the phone lacks and keeping what it has, and a session's JSON archive
 * brings that session back with the watch's raw bytes. A raw-records export
 * ([RawRecordReport]) is the watch's own bytes, every one the phone kept: they are restored into
 * [restoreRawRecords], which decodes them as a sync would and adds what the phone lacks.
 *
 * Importing is idempotent: an activity already on the phone (same import key, see
 * [app.fit100companion.model.TrainingSession.importedIdFor]), from an earlier import, another
 * format, or earlier in the same batch, is left as it is. Files are read one at a time, off the
 * main thread, so a batch of hundreds needs no more memory than its largest file. After an import
 * that found an activity, sample data is turned off, so the user sees it in the list at once.
 */
class FileImport(
    private val repository: TrainingRepository,
    private val settings: AppSettings,
    private val zone: () -> ZoneId,
    private val open: (Uri) -> InputStream?,
    private val listFolder: (Uri) -> List<FolderFile>,
    /** Where a restored backup or session archive goes. */
    private val restore: BackupSink,
    /** Where the records of a raw-records export go (see [app.fit100companion.sync.SyncStore.importKept]). */
    private val restoreRawRecords: suspend (List<StoredRawRecord>) -> KeptImport,
) : SessionImport {

    override suspend fun importFiles(files: List<Uri>, onProgress: (done: Int, total: Int) -> Unit): ImportSummary =
        withContext(Dispatchers.IO) {
            var summary = ImportSummary(files = files.size)
            onProgress(0, files.size)
            files.forEachIndexed { i, uri ->
                ensureActive()
                summary = summary.with(importOne(uri))
                onProgress(i + 1, files.size)
            }
            if (summary.foundAny) settings.setSampleMode(false)
            summary
        }

    override suspend fun importFolder(tree: Uri, onProgress: (done: Int, total: Int) -> Unit): ImportSummary {
        val files = withContext(Dispatchers.IO) {
            try {
                listFolder(tree)
            } catch (e: Exception) {
                // A folder the system no longer lets the app read lists nothing.
                if (e is kotlinx.coroutines.CancellationException) throw e
                emptyList()
            }
        }
        return importFiles(files.filter { isActivityFileName(it.name) }.sortedBy { it.name.lowercase() }.map { it.uri }, onProgress)
    }

    private sealed interface FileResult {
        data class Read(val added: List<String>, val existing: List<String>) : FileResult

        data object NotActivityFile : FileResult

        data object NoRecording : FileResult

        data object Unreadable : FileResult

        data class Restored(val summary: RestoreSummary) : FileResult

        data class RawRestored(val import: KeptImport) : FileResult
    }

    private suspend fun importOne(uri: Uri): FileResult = try {
        open(uri)?.use { stream -> readOne(BufferedInputStream(stream, ActivityFileImporter.SNIFF_BYTES)) } ?: FileResult.Unreadable
    } catch (e: Exception) {
        // One file that cannot be read (gone, no permission, cut short, or broken in a way no
        // check foresaw) must not end the batch.
        if (e is kotlinx.coroutines.CancellationException) throw e
        FileResult.Unreadable
    }

    /** Reads and keeps one file: the app's own backup or session archive, or an activity file of any format. */
    private suspend fun readOne(stream: BufferedInputStream): FileResult {
        val head = peek(stream)
        if (FullBackup.mayBeBackup(head)) {
            return try {
                FileResult.Restored(FullBackup.read(stream, restore))
            } catch (e: NotABackupException) {
                FileResult.NotActivityFile
            }
        }
        if (RawRecordReport.mayBeReport(head)) {
            val read = RawRecordReport.read(stream.readBytes().toString(Charsets.UTF_8))
            if (read.records.isEmpty() && read.damagedLines > 0) return FileResult.Unreadable
            return FileResult.RawRestored(restoreRawRecords(read.records))
        }
        if (looksLikeJson(head)) {
            val archive = try {
                SessionArchiveCodec.decode(stream.readBytes().toString(Charsets.UTF_8))
            } catch (e: IllegalArgumentException) {
                return FileResult.NotActivityFile
            }
            val id = archive.session.id
            return if (restore.session(archive)) FileResult.Read(listOf(id), emptyList()) else FileResult.Read(emptyList(), listOf(id))
        }
        return when (val read = ActivityFileImporter.read(stream, zone())) {
            is ActivityReadResult.Sessions -> {
                val (added, existing) = read.sessions.partition { repository.addImported(it) }
                FileResult.Read(added.map { it.id }, existing.map { it.id })
            }
            is ActivityReadResult.NoRecording -> FileResult.NoRecording
            is ActivityReadResult.Damaged -> FileResult.Unreadable
            is ActivityReadResult.Unsupported -> FileResult.NotActivityFile
        }
    }

    /** The first bytes of [stream], which is left where it was. */
    private fun peek(stream: BufferedInputStream): ByteArray {
        stream.mark(HEAD_BYTES)
        val head = ByteArray(HEAD_BYTES)
        var length = 0
        while (length < HEAD_BYTES) {
            val n = stream.read(head, length, HEAD_BYTES - length)
            if (n < 0) break
            length += n
        }
        stream.reset()
        return head.copyOf(length)
    }

    private fun looksLikeJson(head: ByteArray): Boolean =
        head.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("{")

    private fun ImportSummary.with(result: FileResult): ImportSummary = when (result) {
        is FileResult.Restored -> copy(
            added = added + result.summary.sessionsAdded,
            existing = existing + result.summary.sessionsExisting,
            backups = backups + 1,
            restoredDays = restoredDays + result.summary.daysAdded,
            restoredMeditations = restoredMeditations + result.summary.meditationsAdded,
            restoredHeartRateRecordings = restoredHeartRateRecordings + result.summary.heartRateRecordingsAdded,
        )
        is FileResult.RawRestored -> copy(
            added = added + result.import.added,
            existing = existing + result.import.existing,
            rawRecordFiles = rawRecordFiles + 1,
            restoredDays = restoredDays + result.import.days.size,
            restoredNights = restoredNights + result.import.nights.size,
            restoredRoutes = restoredRoutes + result.import.routesAdded,
        )
        is FileResult.Read -> copy(added = added + result.added, existing = existing + result.existing)
        FileResult.NotActivityFile -> copy(notActivityFiles = notActivityFiles + 1)
        FileResult.NoRecording -> copy(noRecording = noRecording + 1)
        FileResult.Unreadable -> copy(unreadable = unreadable + 1)
    }

    companion object {
        /** How much of a file is looked at to tell the app's own files from activity files. */
        private const val HEAD_BYTES = 64

        private val ACTIVITY_FILE = Regex(""".*\.(gpx|tcx|fit)(\.gz)?""", RegexOption.IGNORE_CASE)

        /**
         * Whether a file in a picked folder is imported: by its name, so a folder of photos or
         * notes is not opened file by file. Files picked one by one are all tried, whatever their name.
         */
        fun isActivityFileName(name: String): Boolean = ACTIVITY_FILE.matches(name.trim())
    }
}

/**
 * Lists the files in a folder the user picked with the system's folder picker, and in every folder
 * inside it, through the storage access framework.
 */
class DocumentTreeLister(private val resolver: ContentResolver) {

    fun list(tree: Uri): List<FolderFile> {
        val out = mutableListOf<FolderFile>()
        walk(tree, DocumentsContract.getTreeDocumentId(tree), depth = 0, out)
        return out
    }

    private fun walk(tree: Uri, documentId: String, depth: Int, out: MutableList<FolderFile>) {
        if (depth > MAX_DEPTH || out.size >= MAX_FILES) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val folders = mutableListOf<String>()
        resolver.query(children, projection, null, null)?.use { cursor ->
            while (cursor.moveToNext() && out.size < MAX_FILES) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    folders += id
                } else {
                    out += FolderFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), name)
                }
            }
        }
        folders.forEach { walk(tree, it, depth + 1, out) }
    }

    private companion object {
        /** Folders nested deeper than this are not walked; an export is a few levels deep at most. */
        const val MAX_DEPTH = 8

        /** More files than this in one folder pick are not listed. */
        const val MAX_FILES = 20_000
    }
}
