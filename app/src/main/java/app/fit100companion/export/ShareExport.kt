package app.fit100companion.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Hands an exported file to the Android share sheet. */
object ShareExport {
    private const val DIR = "exports"

    /** Writes [file] to the app's private export folder and returns a share intent for it. */
    fun intent(context: Context, file: ExportedFile, chooserTitle: String): Intent {
        val target = newFile(context, file.fileName)
        target.writeBytes(file.bytes)
        return intent(context, target, file.mimeType, chooserTitle)
    }

    /**
     * A new, empty file named [fileName] in the app's private export folder, for an export written
     * as it is made. Only the latest export is kept; older files are removed so nothing piles up.
     */
    fun newFile(context: Context, fileName: String): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, fileName)
    }

    /** A share intent for [target], a file from [newFile]. */
    fun intent(context: Context, target: File, mimeType: String, chooserTitle: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", target)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, target.name)
            clipData = ClipData.newRawUri(target.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle)
    }
}
