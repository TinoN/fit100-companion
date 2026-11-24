package app.fit100companion.importer

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** The folder walk through the storage access framework, against a documents provider standing in for the phone's storage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocumentTreeListerTest {

    /** A folder "export" with two files, a subfolder "2025" with two more, and inside it an empty folder. */
    class FakeStorage : DocumentsProvider() {
        private val children = mapOf(
            "export" to listOf(Triple("export/a.gpx", "a.gpx", "application/gpx+xml"), Triple("export/notes.txt", "notes.txt", "text/plain"), Triple("export/2025", "2025", Document.MIME_TYPE_DIR)),
            "export/2025" to listOf(Triple("export/2025/b.fit", "b.fit", "application/octet-stream"), Triple("export/2025/c.tcx.gz", "c.tcx.gz", "application/gzip"), Triple("export/2025/empty", "empty", Document.MIME_TYPE_DIR)),
            "export/2025/empty" to emptyList(),
        )

        override fun onCreate() = true

        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            cursor(projection).apply { addRow(arrayOf(documentId, documentId.substringAfterLast('/'), Document.MIME_TYPE_DIR)) }

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            cursor(projection).apply { children[parentDocumentId].orEmpty().forEach { (id, name, mime) -> addRow(arrayOf(id, name, mime)) } }

        override fun isChildDocument(parentDocumentId: String, documentId: String) = documentId.startsWith("$parentDocumentId/")

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            throw UnsupportedOperationException()

        private fun cursor(projection: Array<out String>?): MatrixCursor {
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            check(projection == null || projection.toList() == columns.toList()) { "asked for ${projection?.toList()}" }
            return MatrixCursor(columns)
        }
    }

    @Test
    fun `a picked folder is listed with the folders inside it`() {
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        Robolectric.buildContentProvider(FakeStorage::class.java).create(info)
        val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "export")
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

        val files = DocumentTreeLister(resolver).list(tree)
        assertEquals(listOf("a.gpx", "notes.txt", "b.fit", "c.tcx.gz"), files.map { it.name })
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(tree, "export/2025/b.fit"), files[2].uri)
        assertEquals(listOf("a.gpx", "b.fit", "c.tcx.gz"), files.map { it.name }.filter(FileImport::isActivityFileName))
    }

    private companion object {
        const val AUTHORITY = "test.storage.documents"
    }
}
