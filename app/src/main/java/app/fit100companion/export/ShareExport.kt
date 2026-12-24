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
    fun newFile(context: Context, fileName: String): File = File(emptyFolder(context), fileName)

    /**
     * The app's private export folder, emptied for the next export. The files of an open
     * [ShareRun] stay: the user has yet to send them.
     */
    fun emptyFolder(context: Context): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val keep = if (ShareRunStore(context).run != null) runPath(context) else null
        dir.listFiles()?.forEach { if (it != keep) it.deleteRecursively() }
        return dir
    }

    /** Where the files of a [ShareRun] are. */
    fun runPath(context: Context): File = File(context.cacheDir, "$DIR/run")

    /** The folder for a new [ShareRun], emptied; only while no run is open. */
    fun runFolder(context: Context): File {
        emptyFolder(context)
        return runPath(context).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    /** A share intent for [target], a file from [newFile]. */
    fun intent(context: Context, target: File, mimeType: String, chooserTitle: String): Intent =
        Intent.createChooser(send(context, target, mimeType), chooserTitle)

    /** The send of one file, with read access for whoever receives it. */
    fun send(context: Context, target: File, mimeType: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", target)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, target.name)
            clipData = ClipData.newRawUri(target.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** A share intent for several [targets] from [emptyFolder], all of one [mimeType], each a file of its own. */
    fun intent(context: Context, targets: List<File>, mimeType: String, chooserTitle: String): Intent {
        require(targets.isNotEmpty())
        val uris = targets.map { FileProvider.getUriForFile(context, "${context.packageName}.exports", it) }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newRawUri(targets.first().name, uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle)
    }
}
