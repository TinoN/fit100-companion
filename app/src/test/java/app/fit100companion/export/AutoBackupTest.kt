package app.fit100companion.export

import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The automatic backup into the user's folder: one file a day, replaced whole, pruned to 7 days and one a month. */
class AutoBackupTest {
    private val dir: File = Files.createTempDirectory("backups").toFile()
    private var day = LocalDate.of(2015, 11, 18)
    private var content = "backup 1"
    private val prefs = BackupPrefs.InMemory()

    /** The folder as a plain directory, with the same write-then-rename the document folder does. */
    private inner class Folder : BackupFolder {
        var failWrites = false

        override fun list(): List<String> = dir.list().orEmpty().toList()

        override suspend fun write(name: String, write: suspend (OutputStream) -> Unit) {
            if (failWrites) throw IOException("the folder is gone")
            val partial = File(dir, "$name.partial")
            partial.outputStream().use { write(it) }
            if (!partial.renameTo(File(dir, name))) throw IOException("rename failed")
        }

        override fun delete(name: String): Boolean = File(dir, name).delete()
    }

    private val folder = Folder()

    private val clock: Clock get() = Clock.fixed(day.atTime(19, 40).toInstant(ZoneOffset.UTC), ZoneId.of("UTC"))

    private fun backups(): AutoBackup = AutoBackup(prefs, { folder }, { out -> out.write(content.toByteArray()) }, clock)

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `without a folder nothing is written`() = runTest {
        assertEquals(AutoBackup.Result.NoFolder, backups().backUp())
        assertTrue(dir.list().orEmpty().isEmpty())
    }

    @Test
    fun `a backup of the same day replaces the earlier one, whole`() = runTest {
        val backups = backups()
        backups.setFolder(BackupPrefs.StoredFolder("content://tree/backups", "Backups"))
        backups.backUp()
        content = "backup 2"
        val result = backups.backUp()

        assertEquals(AutoBackup.Result.Written("fit100-companion-auto-backup-2015-11-18.zip"), result)
        assertEquals(listOf("fit100-companion-auto-backup-2015-11-18.zip"), dir.list()!!.toList())
        assertEquals("backup 2", File(dir, "fit100-companion-auto-backup-2015-11-18.zip").readText())
        assertEquals(clock.millis(), backups.state.value.lastBackupMillis)
        assertEquals("Backups", backups.state.value.folderName)
    }

    @Test
    fun `the last 7 days are kept and of every earlier month its last backup, and nothing else is touched`() = runTest {
        File(dir, "fit100-companion-backup-2015-09-01.zip").writeText("saved by hand")
        File(dir, "notes.txt").writeText("the user's")
        prefs.setFolder(BackupPrefs.StoredFolder("content://tree/backups", "Backups"))
        var d = LocalDate.of(2015, 9, 25)
        while (!d.isAfter(LocalDate.of(2015, 11, 18))) {
            day = d
            backups().backUp()
            d = d.plusDays(1)
        }

        val kept = dir.list()!!.mapNotNull { AutoBackup.dateOf(it) }.sorted()
        assertEquals(
            listOf(LocalDate.of(2015, 9, 30), LocalDate.of(2015, 10, 31)) + (12..18).map { LocalDate.of(2015, 11, it) },
            kept,
        )
        assertTrue(File(dir, "fit100-companion-backup-2015-09-01.zip").exists(), "a backup saved by hand stays")
        assertTrue(File(dir, "notes.txt").exists())
    }

    @Test
    fun `a failed backup is kept as a failure until a backup works again`() = runTest {
        prefs.setFolder(BackupPrefs.StoredFolder("content://tree/backups", "Backups"))
        backups().backUp()
        val written = prefs.lastBackupMillis
        folder.failWrites = true
        day = day.plusDays(1)

        assertIs<AutoBackup.Result.Failed>(backups().backUp())
        val again = backups()
        assertEquals("the folder is gone", again.state.value.failure, "the failure survives a restart")
        assertEquals(written, again.state.value.lastBackupMillis, "the last good backup is still named")

        folder.failWrites = false
        again.backUp()
        assertNull(again.state.value.failure)
    }
}
