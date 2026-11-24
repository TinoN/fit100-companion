package app.fit100companion.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.TestZone
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.HeartRateRepository
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.LocalDataExchange
import app.fit100companion.data.MeditationRepository
import app.fit100companion.data.TrainingRepository
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionExporter
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.export.bulk.ExportInventory
import app.fit100companion.export.bulk.PortableExport
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.sync.SyncStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The full backup and a session's JSON archive, read back through the app's own import, the one
 * behind "Import" in Activities and "Restore" in Profile, into another phone's database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private class Phone(context: Context) {
        val db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        val training = TrainingRepository(db)
        val meditation = MeditationRepository(db)
        val exchange = LocalDataExchange(training, meditation, HeartRateRepository(db))
    }

    private lateinit var old: Phone
    private lateinit var new: Phone
    private lateinit var settings: InMemorySettings
    private lateinit var import: FileImport

    private val run = SampleSessions.outdoorRun()
    private val raw = RawWatchRecord(RawRecordKind.ACTIVITY, 1_447_689_600_000, ByteArray(112) { it.toByte() })
    private val sit = MeditationSession(
        id = MeditationSession.idFor(1_447_826_408_000),
        startEpochMillis = 1_447_826_408_000,
        utcOffsetSeconds = 3_600,
        endEpochMillis = 1_447_826_408_000 + 55 * 60_000L,
        settleSeconds = 8,
        plannedMainSeconds = 2_700,
        plannedMettaSeconds = 600,
        mainSeconds = 2_700,
        mettaSeconds = 600,
        completed = true,
    )

    @Before
    fun setUp(): Unit = runBlocking {
        old = Phone(context)
        new = Phone(context)
        settings = InMemorySettings(sampleMode = true)
        import = FileImport(
            new.training,
            settings,
            zone = { TestZone },
            open = { context.contentResolver.openInputStream(it) },
            listFolder = { emptyList() },
            restore = new.exchange,
            restoreRawRecords = { SyncStore(new.training).importKept(it, TestZone) },
        )
        old.training.saveSession(run, listOf(raw))
        old.training.saveDaily(DailyActivity("2015-11-14", 8_000, 300, 6_000, 3_600, 15))
        old.meditation.begin(sit.copy(mainSeconds = 0, mettaSeconds = 0, completed = false))
        old.meditation.appendHeartRate(sit.id, listOf(HeartRateSample(sit.startEpochMillis + 4_000, 64)))
        old.meditation.finish(sit.id, sit.endEpochMillis, 2_700, 600, completed = true)
    }

    @After
    fun tearDown() {
        old.db.close()
        new.db.close()
    }

    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) })

    private suspend fun backupFile(): Uri =
        file("fit100-companion-backup-2015-11-18.zip", ByteArrayOutputStream().also { FullBackup.write(old.exchange, it) }.toByteArray())

    @Test
    fun `importing the full backup brings back the same sessions, sits and days`() = runTest {
        val summary = import.importFiles(listOf(backupFile()))

        assertEquals(listOf(run.id), summary.added)
        assertEquals(1, summary.backups)
        assertEquals(1, summary.restoredDays)
        assertEquals(1, summary.restoredMeditations)
        assertEquals(run, new.training.session(run.id), "the same session, field for field")
        assertEquals(listOf(raw), new.training.rawRecordsFor(run.id), "with the watch's raw bytes")
        assertEquals(old.meditation.all(), new.meditation.all())
        assertEquals(old.meditation.heartRate(sit.id), new.meditation.heartRate(sit.id))
        assertEquals(old.exchange.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY), new.exchange.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY))
        assertFalse(settings.sampleMode.value, "the restored data shows at once")
    }

    @Test
    fun `importing the backup twice keeps everything once`() = runTest {
        import.importFiles(listOf(backupFile()))
        val again = import.importFiles(listOf(backupFile()))
        assertEquals(emptyList(), again.added)
        assertEquals(listOf(run.id), again.existing)
        assertEquals(0, again.restoredDays + again.restoredMeditations)
        assertEquals(1, new.training.observeSessions().first().size)
        assertEquals(1, new.meditation.all().size)
    }

    @Test
    fun `a session's JSON archive brings the session back with its raw bytes`() = runTest {
        val archive = SessionExporter().export(run, ExportFormat.JSON_ARCHIVE, listOf(raw))
        val summary = import.importFiles(listOf(file(archive.fileName, archive.bytes)))
        assertEquals(listOf(run.id), summary.added)
        assertEquals(run, new.training.session(run.id))
        assertEquals(listOf(raw), new.training.rawRecordsFor(run.id))
    }

    @Test
    fun `the portable export is for other apps, so the import says it is not a backup`() = runTest {
        val inventory = ExportInventory(old.exchange.sessions(), old.exchange.meditations(), emptyList(), emptyList())
        val zip = ByteArrayOutputStream().also { PortableExport.write(inventory.plan(inventory.defaultSelection()!!), old.exchange, it) }.toByteArray()
        val summary = import.importFiles(listOf(file("export.zip", zip)))
        assertEquals(1, summary.notActivityFiles)
        assertTrue(new.training.sessionIds().isEmpty())
        assertTrue(settings.sampleMode.value)
    }
}
