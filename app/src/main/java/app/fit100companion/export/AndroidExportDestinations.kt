package app.fit100companion.export

import android.content.Context
import android.net.Uri
import app.fit100companion.ui.profile.ExportDestinations
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream

/** Exports go into the document the user picked through Android's file picker, or into a file for the share sheet. */
class AndroidExportDestinations(private val context: Context) : ExportDestinations {
    override fun openDocument(uri: Uri): OutputStream? = try {
        // "wt" empties a file the user chose to overwrite; not every provider knows it.
        context.contentResolver.openOutputStream(uri, "wt")
    } catch (e: FileNotFoundException) {
        context.contentResolver.openOutputStream(uri, "w")
    } catch (e: IllegalArgumentException) {
        context.contentResolver.openOutputStream(uri, "w")
    }

    override fun shareFile(fileName: String): File = ShareExport.newFile(context, fileName)

    override fun rememberFolder(tree: Uri): BackupPrefs.StoredFolder = DocumentTreeBackupFolder.remember(context.contentResolver, tree)
}
