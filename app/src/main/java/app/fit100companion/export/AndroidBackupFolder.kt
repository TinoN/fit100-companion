package app.fit100companion.export

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * A folder the user picked with the system's folder picker, kept with a persisted permission
 * ([remember]). Files are written under a temporary name first and only then given their own,
 * replacing the older file of that name.
 */
class DocumentTreeBackupFolder(private val resolver: ContentResolver, private val tree: Uri) : BackupFolder {
    private val folder: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    override fun list(): List<String> = children().map { it.second }

    override suspend fun write(name: String, write: suspend (OutputStream) -> Unit) {
        val partialName = "$name$PARTIAL"
        find(partialName)?.let { DocumentsContract.deleteDocument(resolver, it) }
        val partial = DocumentsContract.createDocument(resolver, folder, OCTET_STREAM, partialName)
            ?: throw IOException("the backup folder cannot be written; choose it again")
        try {
            stream(partial).use { out ->
                write(out)
                out.flush()
                (out as? FileOutputStream)?.fd?.sync()
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, partial) }
            throw e
        }
        // The new backup is complete: only now does it take the place of the older one.
        find(name)?.let { old -> if (!DocumentsContract.deleteDocument(resolver, old)) throw IOException("the older $name could not be replaced") }
        val renamed = try {
            DocumentsContract.renameDocument(resolver, partial, name)
        } catch (e: UnsupportedOperationException) {
            null
        }
        if (renamed == null) {
            // A folder that cannot rename gets a copy under the final name.
            val target = DocumentsContract.createDocument(resolver, folder, OCTET_STREAM, name) ?: throw IOException("$name could not be created")
            (resolver.openInputStream(partial) ?: throw IOException("the backup could not be read back")).use { input ->
                stream(target).use { out -> input.copyTo(out) }
            }
            DocumentsContract.deleteDocument(resolver, partial)
        }
    }

    override fun delete(name: String): Boolean = find(name)?.let { DocumentsContract.deleteDocument(resolver, it) } ?: true

    private fun stream(document: Uri): OutputStream = resolver.openOutputStream(document, "wt") ?: throw IOException("the backup folder cannot be written; choose it again")

    private fun find(name: String): Uri? = children().firstOrNull { it.second == name }?.first

    private fun children(): List<Pair<Uri, String>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(children, projection, null, null, null) ?: throw IOException("the backup folder cannot be read; choose it again")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    add(DocumentsContract.buildDocumentUriUsingTree(tree, id) to it.getString(1).orEmpty())
                }
            }
        }
    }

    companion object {
        private const val PARTIAL = ".partial"
        private const val OCTET_STREAM = "application/octet-stream"

        /** Keeps the permission to the folder [tree] the user picked; returns it with its name. */
        fun remember(resolver: ContentResolver, tree: Uri): BackupPrefs.StoredFolder {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = runCatching {
                resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            return BackupPrefs.StoredFolder(tree.toString(), name ?: tree.lastPathSegment.orEmpty())
        }
    }
}

/** [BackupPrefs] in the app's private shared preferences. */
class PreferenceBackupPrefs(context: Context) : BackupPrefs {
    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)

    override val folder: BackupPrefs.StoredFolder?
        get() = prefs.getString(KEY_URI, null)?.let { BackupPrefs.StoredFolder(it, prefs.getString(KEY_NAME, null).orEmpty()) }
    override val lastBackupMillis: Long? get() = prefs.getLong(KEY_LAST, 0L).takeIf { it > 0 }
    override val failure: String? get() = prefs.getString(KEY_FAILURE, null)

    override fun setFolder(folder: BackupPrefs.StoredFolder?) = prefs.edit {
        if (folder == null) {
            remove(KEY_URI)
            remove(KEY_NAME)
        } else {
            putString(KEY_URI, folder.uri)
            putString(KEY_NAME, folder.name)
        }
    }

    override fun setResult(lastBackupMillis: Long?, failure: String?) = prefs.edit {
        if (lastBackupMillis == null) remove(KEY_LAST) else putLong(KEY_LAST, lastBackupMillis)
        if (failure == null) remove(KEY_FAILURE) else putString(KEY_FAILURE, failure)
    }

    private companion object {
        const val KEY_URI = "folder_uri"
        const val KEY_NAME = "folder_name"
        const val KEY_LAST = "last_backup_millis"
        const val KEY_FAILURE = "failure"
    }
}
