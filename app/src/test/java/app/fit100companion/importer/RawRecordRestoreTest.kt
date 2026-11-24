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
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.protocol.sync.KeptRecordReplay
import app.fit100companion.protocol.sync.RawRecordReport
import app.fit100companion.sync.SyncStore
import app.fit100companion.ui.activities.restoredNothingNew
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A raw-records export ("Share raw records" on the watch card) read back through the app's own
 * import, the one behind "Restore" in Profile and "Import" in Activities, into a phone's archive:
 * the workouts with their routes, the days and the nights come back from the watch's own bytes,
 * without the watch, and a second import changes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RawRecordRestoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: CompanionDatabase
    private lateinit var training: TrainingRepository
    private lateinit var settings: InMemorySettings

    /** The zone the phone is in while it restores; the workouts' instants must not depend on it. */
    private var phoneZone: ZoneId = TestZone

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        training = TrainingRepository(db)
        settings = InMemorySettings(sampleMode = true)
    }

    @After
    fun tearDown() = db.close()

    private fun import() = FileImport(
        training,
        settings,
        zone = { phoneZone },
        open = { context.contentResolver.openInputStream(it) },
        listFolder = { emptyList() },
        restore = LocalDataExchange(training, MeditationRepository(db), HeartRateRepository(db)),
        restoreRawRecords = { SyncStore(training).importKept(it, phoneZone) },
    )

    private fun file(text: String): Uri =
        Uri.fromFile(File(context.cacheDir, "fit100-companion-raw-records.txt").apply { writeText(text) })

    private fun stored(kind: RawRecordKind, at: LocalDateTime, bytes: ByteArray, session: String? = null) =
        StoredRawRecord(RawWatchRecord(kind, at.atZone(TestZone).toInstant().toEpochMilli(), bytes), session)

    /**
     * An export as the app wrote them over the first days: the 2015-11-15 18:53 run with its route
     * (decoded at the time, so named by its session), the workouts of 2015-11-16 and 2015-11-18
     * (their routes are the user's and stay out of this repository), the stored day 2015-11-15 and
     * the night to 2015-11-17 that the history test kept as `other`, and heart rate of 2015-11-15.
     */
    private val export: String = RawRecordReport.render(
        listOf(
            stored(RawRecordKind.ACTIVITY, LocalDateTime.of(2015, 11, 15, 19, 3, 28), SyntheticRun.training, RUN_1115),
            stored(RawRecordKind.GPS, LocalDateTime.of(2015, 11, 15, 19, 3, 34), SyntheticRun.gps, RUN_1115),
            stored(RawRecordKind.DAILY, LocalDateTime.of(2015, 11, 15, 19, 4, 0), SyntheticRecords.heartRate1903),
            stored(RawRecordKind.ACTIVITY, LocalDateTime.of(2015, 11, 18, 15, 57, 24), SyntheticBacklog.training1557, RUN_1116),
            stored(RawRecordKind.ACTIVITY, LocalDateTime.of(2015, 11, 18, 16, 44, 59), SyntheticBacklog.training1644, RUN_1118),
            stored(RawRecordKind.OTHER, LocalDateTime.of(2015, 11, 18, 16, 45, 42), SyntheticBacklog.storedSteps1115),
            stored(RawRecordKind.OTHER, LocalDateTime.of(2015, 11, 18, 16, 45, 52), SyntheticBacklog.storedNight1116),
        ),
        TestZone,
        listOf(RawRecordReport.TITLE, "App: test", "Exported: 2015-11-18 16:46:55 +01:00"),
    )

    /** Everything the archive holds that an import may touch, to tell whether one changed anything. */
    private suspend fun archive(): List<Any?> = listOf(
        training.sessionIds().sorted().map { training.session(it) },
        training.allRawRecords().map { it.record.sha256 to it.sessionId }.sortedBy { it.first },
        training.dailyBetween(FIRST_DAY, LAST_DAY),
        training.healthBetween(FIRST_DAY, LAST_DAY),
    )

    private fun localStart(session: TrainingSession): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochSecond(session.startEpochSecond), TestZone)

    @Test
    fun `an export restores its workouts with their route, its days and its nights into an empty archive`() = runTest {
        val summary = import().importFiles(listOf(file(export)))

        assertEquals(setOf(RUN_1115, RUN_1116, RUN_1118), summary.added.toSet())
        assertEquals(setOf(RUN_1115, RUN_1116, RUN_1118), training.sessionIds())
        assertEquals(1, summary.rawRecordFiles)
        assertEquals(LocalDateTime.of(2015, 11, 15, 18, 53, 9), localStart(training.session(RUN_1115)!!))
        assertEquals(LocalDateTime.of(2015, 11, 16, 15, 30, 41), localStart(training.session(RUN_1116)!!))
        assertEquals(LocalDateTime.of(2015, 11, 18, 13, 46, 51), localStart(training.session(RUN_1118)!!))
        assertEquals(290, training.session(RUN_1115)!!.gpsTrack?.points?.size, "the run comes back with its route")
        assertEquals(listOf(SyntheticRun.training, SyntheticRun.gps).map { it.toList() }, training.rawRecordsFor(RUN_1115).map { it.bytes.toList() })

        val day = training.dailyBetween("2015-11-15", "2015-11-15").single()
        assertEquals(stepsOf(SyntheticBacklog.storedSteps1115), day.steps, "the whole stored day, not a partial one")
        val health = training.healthBetween(FIRST_DAY, LAST_DAY).associateBy { it.date }
        assertNotNull(health["2015-11-15"]?.heartRate, "the heart rate of 2015-11-15")
        assertNotNull(health["2015-11-17"]?.sleep, "the night ending on the morning of 2015-11-17")
        assertEquals(1, summary.restoredDays)
        assertEquals(1, summary.restoredNights)
        assertTrue(training.allRawRecords().none { it.record.kind == RawRecordKind.OTHER }, "kept as what they are")
        assertFalse(settings.sampleMode.value, "the restored data shows at once")
    }

    @Test
    fun `importing the same export again changes nothing`() = runTest {
        import().importFiles(listOf(file(export)))
        val before = archive()

        val again = import().importFiles(listOf(file(export)))

        assertEquals(before, archive())
        assertEquals(emptyList(), again.added)
        assertEquals(setOf(RUN_1115, RUN_1116, RUN_1118), again.existing.toSet())
        assertTrue(again.restoredNothingNew(), "the import says everything was there")
    }

    @Test
    fun `the workouts come back at their own instants in whatever zone the phone is in now`() = runTest {
        phoneZone = ZoneId.of("America/New_York")
        import().importFiles(listOf(file(export)))
        assertEquals(setOf(RUN_1115, RUN_1116, RUN_1118), training.sessionIds())
        assertEquals(TrainingSession.startEpochOf(RUN_1118), training.session(RUN_1118)?.startEpochSecond)
    }

    @Test
    fun `a workout on the phone keeps what it has and only gains the route it lacked`() = runTest {
        val withoutRoute = KeptRecordReplay(TestZone).replay(listOf(RawWatchRecord(RawRecordKind.ACTIVITY, 1, SyntheticRun.training))).sessions.single().session
        assertEquals(RUN_1115, withoutRoute.id)
        assertNull(withoutRoute.gpsTrack)
        training.saveSession(withoutRoute.copy(title = "Evening loop"))

        val summary = import().importFiles(listOf(file(export)))

        val run = training.session(RUN_1115)!!
        assertEquals("Evening loop", run.title, "the user's title stays")
        assertEquals(290, run.gpsTrack?.points?.size)
        assertEquals(listOf(RUN_1115), summary.existing)
        assertEquals(1, summary.restoredRoutes)
        assertEquals(setOf(RUN_1116, RUN_1118), summary.added.toSet())
    }

    @Test
    fun `a day the phone holds more of is never replaced by the export's smaller copy`() = runTest {
        val full = (DailyRecordParser().parse(SyntheticBacklog.storedSteps1115) as DailyRecord.Activity).day
        training.saveDaily(full)
        val partial = RawRecordReport.render(
            listOf(stored(RawRecordKind.DAILY, LocalDateTime.of(2015, 11, 15, 19, 3, 22), SyntheticRecords.steps1903)),
            TestZone,
            listOf(RawRecordReport.TITLE),
        )

        val summary = import().importFiles(listOf(file(partial)))

        assertEquals(listOf(full), training.dailyBetween("2015-11-15", "2015-11-15"))
        assertEquals(0, summary.restoredDays)
        assertTrue(summary.restoredNothingNew())
    }

    @Test
    fun `an export whose record lines are all damaged is unreadable`() = runTest {
        val summary = import().importFiles(listOf(file("${RawRecordReport.TITLE}\nRecords: 1\n\ntype=0x04 seq=3 kind=activity received=x session=kept-raw len=4 da ad")))
        assertEquals(1, summary.unreadable)
        assertEquals(0, summary.rawRecordFiles)
        assertTrue(training.sessionIds().isEmpty())
    }

    private fun stepsOf(record: ByteArray): Long = (DailyRecordParser().parse(record) as DailyRecord.Activity).day.steps

    private companion object {
        const val RUN_1115 = "session-1447609989"
        const val RUN_1116 = "session-1447684241"
        const val RUN_1118 = "session-1447850811"
        const val FIRST_DAY = "2000-01-01"
        const val LAST_DAY = "2100-12-31"
    }
}
