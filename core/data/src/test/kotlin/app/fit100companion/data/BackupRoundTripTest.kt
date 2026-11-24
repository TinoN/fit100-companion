package app.fit100companion.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.ExportSource
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.export.backup.NotABackupException
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TrainingSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The full backup, written from one phone's database and read back into another's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupRoundTripTest {
    private class Phone(context: Context) {
        val db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        val training = TrainingRepository(db)
        val meditation = MeditationRepository(db)
        val heartRate = HeartRateRepository(db)
        val exchange = LocalDataExchange(training, meditation, heartRate)
    }

    private lateinit var old: Phone
    private lateinit var new: Phone

    private val clock = Clock.fixed(Instant.parse("2015-11-18T12:00:00Z"), ZoneOffset.UTC)
    private val run = SampleSessions.outdoorRun()
    private val imported = SampleSessions.yoga().copy(id = TrainingSession.importedIdFor(1_446_844_800), origin = SessionOrigin.gpx("SportsTrackingData"))
    private val runRecord = RawWatchRecord(RawRecordKind.ACTIVITY, 1_447_689_600_000, byteArrayOf(1, 2, 3, 4))
    private val dailyRecord = RawWatchRecord(RawRecordKind.DAILY, 1_447_689_700_000, byteArrayOf(9, 8, 7))
    private val day = DailyActivity("2015-11-14", 8_412, 380, 6_100, 3_900, 15, listOf(MinuteActivity(120, 6, 90), MinuteActivity(0, 0, 0)))
    private val health = DailyHealth(
        "2015-11-14",
        sleep = SleepSummary(1_380, 420, 90, 240, 80, 20),
        heartRate = DailyHeartRate(52, 48, 151),
    )
    private val spo2Day = DailyHealth("2015-11-15", spo2 = DailySpo2(97, 94, 99))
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
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        old = Phone(context)
        new = Phone(context)
        old.training.saveSession(run, listOf(runRecord))
        old.training.addImported(imported)
        old.training.saveUnparsed(listOf(dailyRecord))
        old.training.saveDaily(day)
        old.training.saveHealth(health)
        old.training.saveHealth(spo2Day)
        val recording = old.heartRate.begin(1_447_744_800_000)
        val readings = listOf(HeartRateSample(1_447_744_801_000, 71), HeartRateSample(1_447_744_802_000, 75))
        old.heartRate.finish(recording, HeartRateSummary.of(1_447_744_800_000, 1_447_744_803_000, readings)!!, readings)
        old.meditation.begin(sit.copy(mainSeconds = 0, mettaSeconds = 0, completed = false))
        old.meditation.appendHeartRate(sit.id, listOf(HeartRateSample(sit.startEpochMillis + 5_000, 63), HeartRateSample(sit.startEpochMillis + 9_000, 59)))
        old.meditation.finish(sit.id, sit.endEpochMillis, 2_700, 600, completed = true)
    }

    @After
    fun tearDown() {
        old.db.close()
        new.db.close()
    }

    private suspend fun backup(): ByteArray =
        ByteArrayOutputStream().also { FullBackup.write(old.exchange, it, ExportMetadata(appVersion = "9.9"), clock) }.toByteArray()

    @Test
    fun `everything comes back on the other phone exactly as it was`() = runTest {
        val bytes = backup()
        val summary = FullBackup.read(ByteArrayInputStream(bytes), new.exchange)

        assertEquals(setOf(run.id, imported.id), summary.sessionsAdded.toSet())
        assertEquals(2, summary.daysAdded, "the 14th with activity and health, the 15th with health")
        assertEquals(1, summary.heartRateRecordingsAdded)
        assertEquals(1, summary.meditationsAdded)
        assertEquals(1, summary.rawRecordsAdded)

        // Both samples start in the same second, so the list order between them is not set.
        assertEquals(old.exchange.sessions().sortedBy { it.id }, new.exchange.sessions().sortedBy { it.id })
        assertEquals(run, new.training.session(run.id))
        assertEquals(imported, new.training.session(imported.id))
        assertEquals(listOf(runRecord), new.training.rawRecordsFor(run.id))
        assertEquals(listOf(dailyRecord), new.training.unparsedRawRecords())
        assertEquals(listOf(day), new.exchange.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY))
        assertEquals(listOf(health, spo2Day), new.exchange.dailyHealth(ExportSource.FIRST_DAY, ExportSource.LAST_DAY))
        val oldRecording = old.heartRate.recordings().first().single()
        val newRecording = new.heartRate.recordings().first().single()
        assertEquals(oldRecording.summary, newRecording.summary)
        assertEquals(old.heartRate.samples(oldRecording.id), new.heartRate.samples(newRecording.id))
        assertEquals(old.meditation.all(), new.meditation.all())
        assertEquals(old.meditation.heartRate(sit.id), new.meditation.heartRate(sit.id))
    }

    @Test
    fun `restoring the same backup again adds nothing and keeps the user's edits`() = runTest {
        val bytes = backup()
        FullBackup.read(ByteArrayInputStream(bytes), new.exchange)
        new.training.rename(run.id, "Renamed on the new phone")
        new.meditation.rename(sit.id, "Evening sit")

        val again = FullBackup.read(ByteArrayInputStream(bytes), new.exchange)

        assertEquals(emptyList(), again.sessionsAdded)
        assertEquals(setOf(run.id, imported.id), again.sessionsExisting.toSet())
        assertEquals(0, again.daysAdded + again.heartRateRecordingsAdded + again.meditationsAdded + again.rawRecordsAdded)
        assertEquals(1, again.meditationsExisting)
        assertEquals("Renamed on the new phone", new.training.session(run.id)?.title)
        assertEquals("Evening sit", new.meditation.all().single().title)
        assertEquals(1, new.heartRate.recordings().first().size)
    }

    @Test
    fun `a day the phone holds keeps its readings and gains only what it lacks`() = runTest {
        val ownSleep = SleepSummary(1_400, 400, 100, 200, 60, 10)
        new.training.saveHealth(DailyHealth("2015-11-14", sleep = ownSleep))
        FullBackup.read(ByteArrayInputStream(backup()), new.exchange)
        val merged = new.exchange.dailyHealth(ExportSource.FIRST_DAY, ExportSource.LAST_DAY).first()
        assertEquals(ownSleep, merged.sleep)
        assertEquals(health.heartRate, merged.heartRate)
    }

    @Test
    fun `the backup states what it is and what it holds`() = runTest {
        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(backup())).use { zip ->
            while (true) entries += (zip.nextEntry ?: break).name
        }
        assertEquals(FullBackup.MANIFEST, entries.first())
        assertTrue("sessions/${run.id}.json" in entries)
        assertTrue("meditation/${sit.id}.json" in entries)
        val contents = FullBackup.contents(old.exchange)
        assertEquals(2, contents.sessions)
        assertEquals(1, contents.meditations)
        assertEquals(1, contents.heartRateRecordings)
        assertEquals(1, contents.dailyActivityDays)
        assertEquals(2, contents.dailyHealthDays)
    }

    @Test
    fun `a file that is not a backup is refused before anything is added`() = runTest {
        val otherZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("trainings/run.fit"))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }.toByteArray()
        assertFailsWith<NotABackupException> { FullBackup.read(ByteArrayInputStream(otherZip), new.exchange) }
        assertFailsWith<NotABackupException> { FullBackup.read(ByteArrayInputStream("not a zip".toByteArray()), new.exchange) }
        val newer = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry(FullBackup.MANIFEST))
                zip.write(
                    """{"format":"fit100-companion-backup","version":99,"creator":"x","creatorVersion":"9","exportedAtEpochSecond":0,"contents":{}}""".toByteArray(),
                )
                zip.closeEntry()
            }
        }.toByteArray()
        assertFailsWith<NotABackupException> { FullBackup.read(ByteArrayInputStream(newer), new.exchange) }
        assertEquals(emptyList(), new.exchange.sessions())
    }
}
