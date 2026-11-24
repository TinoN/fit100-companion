package app.fit100companion.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a diagnostic text, the last sync's log or the raw watch records, to the Android share
 * sheet as a text file.
 */
object ShareSyncLog {
    private const val DIR = "diagnostics"
    const val FILE_NAME = "fit100-companion-sync-log.txt"
    const val RAW_RECORDS_FILE_NAME = "fit100-companion-raw-records.txt"

    fun intent(context: Context, log: String, subject: String, chooserTitle: String, fileName: String = FILE_NAME): Intent {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, fileName)
        target.writeText(log)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", target)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TITLE, fileName)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle)
    }
}
