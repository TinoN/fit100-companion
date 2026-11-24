package app.fit100companion.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The archive as the app opens it: every commit is on the storage when it returns. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DurableDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = CompanionDatabase.open(context)

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(CompanionDatabase.FILE_NAME)
    }

    private fun pragma(name: String): String = db.openHelper.writableDatabase.query("PRAGMA $name").use { cursor ->
        cursor.moveToFirst()
        cursor.getString(0)
    }

    @Test
    fun `the archive syncs every commit to storage, never through write-ahead logging`() = runTest {
        TrainingRepository(db).sessionIds()
        assertEquals(CompanionDatabase.DURABLE_SYNC.toString(), pragma("synchronous"), "synchronous = FULL")
        // The phone's default rollback journal (Robolectric's own is "memory"), never write-ahead logging.
        assertNotEquals("wal", pragma("journal_mode").lowercase())
    }
}
