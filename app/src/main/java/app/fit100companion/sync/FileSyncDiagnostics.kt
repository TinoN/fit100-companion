package app.fit100companion.sync

import java.io.File

/**
 * Keeps the diagnostic log of the last sync in one file in the app's private storage, so it is
 * still there after the app was closed. Each sync replaces it. Backups and device transfers
 * leave it out, like all app data.
 */
class FileSyncDiagnostics(private val file: File) : SyncDiagnosticsStore {
    override fun save(text: String) {
        file.parentFile?.mkdirs()
        val partial = File(file.path + ".partial")
        partial.writeText(text)
        if (!partial.renameTo(file)) {
            file.writeText(text)
            partial.delete()
        }
    }

    override fun load(): String? = file.takeIf { it.isFile }?.readText()

    override val hasLog: Boolean get() = file.isFile
}
