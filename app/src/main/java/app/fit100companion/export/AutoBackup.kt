package app.fit100companion.export

import app.fit100companion.export.backup.FullBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A folder the user picked once, which the automatic backup writes into. */
interface BackupFolder {
    /** The names of the files directly in the folder. Throws when the folder cannot be read. */
    fun list(): List<String>

    /**
     * Writes a file called [name] with [write], replacing one of that name only once the new one
     * is complete: it is written under a temporary name first. Throws when it cannot be written.
     */
    suspend fun write(name: String, write: suspend (OutputStream) -> Unit)

    /** Deletes the file called [name]; false when it could not be deleted. */
    fun delete(name: String): Boolean
}

/** Where the automatic backup's folder and its last result are kept between starts. */
interface BackupPrefs {
    val folder: StoredFolder?
    val lastBackupMillis: Long?

    /** Why the last backup into the folder failed; null after a backup that worked. */
    val failure: String?

    fun setFolder(folder: StoredFolder?)
    fun setResult(lastBackupMillis: Long?, failure: String?)

    /** The folder as a persisted document-tree permission: its URI, and the name to show. */
    data class StoredFolder(val uri: String, val name: String)

    class InMemory(
        private var storedFolder: StoredFolder? = null,
        private var last: Long? = null,
        private var lastFailure: String? = null,
    ) : BackupPrefs {
        override val folder: StoredFolder? get() = storedFolder
        override val lastBackupMillis: Long? get() = last
        override val failure: String? get() = lastFailure

        override fun setFolder(folder: StoredFolder?) {
            storedFolder = folder
        }

        override fun setResult(lastBackupMillis: Long?, failure: String?) {
            last = lastBackupMillis
            lastFailure = failure
        }
    }
}

/** What the automatic backup shows: the folder, the last backup, and a failure to fix. */
data class AutoBackupState(
    /** The folder's name; null while the user has not picked one. */
    val folderName: String? = null,
    val lastBackupMillis: Long? = null,
    /** Why the last backup failed; it stays until a backup works again. */
    val failure: String? = null,
    val running: Boolean = false,
)

/**
 * The automatic backup: after every sync that brought something new, and whenever the user
 * presses "Back up now", the full backup ([FullBackup], everything the app keeps, losslessly,
 * which "Restore" reads back) is written into the folder the user picked once, on the phone or
 * on a memory card, or one a cloud-drive app of their choice keeps in step. The app itself sends
 * nothing anywhere.
 *
 * One file per day, `fit100-companion-auto-backup-2026-01-31.zip`, replaced by the day's later
 * backups only once the new one is complete. The last [KEEP_DAILY] days are kept, and of every
 * earlier month its last backup; only files of this name are ever deleted, so a backup the user
 * saved by hand stays. A backup that fails is kept as a failure, which the screens show until a
 * backup works again.
 */
class AutoBackup(
    private val prefs: BackupPrefs,
    /** Opens the folder of [BackupPrefs.folder]. */
    private val open: (BackupPrefs.StoredFolder) -> BackupFolder,
    private val writeBackup: suspend (OutputStream) -> Unit,
    private val clock: Clock,
) {
    private val mutable = MutableStateFlow(AutoBackupState(prefs.folder?.name, prefs.lastBackupMillis, prefs.failure))
    val state: StateFlow<AutoBackupState> = mutable.asStateFlow()
    private val mutex = Mutex()

    /** The user picked [folder] (null forgets it). */
    fun setFolder(folder: BackupPrefs.StoredFolder?) {
        prefs.setFolder(folder)
        prefs.setResult(null, null)
        mutable.value = AutoBackupState(folder?.name)
    }

    /** How a backup ended. */
    sealed interface Result {
        data object NoFolder : Result
        data class Written(val fileName: String) : Result
        data class Failed(val reason: String) : Result
    }

    /** Writes the backup into the folder now, then removes the backups the rules above do not keep. */
    suspend fun backUp(): Result = mutex.withLock {
        val folder = prefs.folder ?: return@withLock Result.NoFolder
        mutable.update { it.copy(running = true) }
        val result = try {
            withContext(Dispatchers.IO) {
                val target = open(folder)
                val name = fileName(LocalDate.now(clock))
                target.write(name, writeBackup)
                prune(target)
                Result.Written(name)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
        val now = clock.millis()
        when (result) {
            is Result.Written -> prefs.setResult(now, null)
            is Result.Failed -> prefs.setResult(prefs.lastBackupMillis, result.reason)
            Result.NoFolder -> Unit
        }
        mutable.value = AutoBackupState(folder.name, prefs.lastBackupMillis, prefs.failure)
        result
    }

    /** Deletes the automatic backups that are neither of the last [KEEP_DAILY] days nor the last of their month. */
    private fun prune(folder: BackupFolder) {
        val dated = folder.list().mapNotNull { name -> dateOf(name)?.let { it to name } }.sortedByDescending { it.first }
        val keep = dated.take(KEEP_DAILY).map { it.second }.toMutableSet()
        dated.groupBy { it.first.withDayOfMonth(1) }.values.forEach { month -> keep += month.maxBy { it.first }.second }
        dated.map { it.second }.filter { it !in keep }.forEach { name ->
            if (!folder.delete(name)) throw IOException("an old backup, $name, could not be removed")
        }
    }

    companion object {
        const val PREFIX = "fit100-companion-auto-backup-"
        const val SUFFIX = ".zip"

        /** Days of daily backups kept; earlier months keep their last one. */
        const val KEEP_DAILY = 7

        private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
        private val NAME = Regex("""${Regex.escape(PREFIX)}(\d{4}-\d{2}-\d{2})${Regex.escape(SUFFIX)}""")

        fun fileName(day: LocalDate): String = PREFIX + DAY.format(day) + SUFFIX

        /** The day of an automatic backup's file, or null for any other file. */
        fun dateOf(name: String): LocalDate? = NAME.matchEntire(name)?.let {
            try {
                LocalDate.parse(it.groupValues[1], DAY)
            } catch (e: java.time.format.DateTimeParseException) {
                null
            }
        }
    }
}
