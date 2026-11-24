package app.fit100companion.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeImport
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.data.TrainingRepository
import app.fit100companion.data.WatchTrainingSource
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.SessionExporter
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.KeptRecordReplay
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.SyncOutput
import app.fit100companion.ui.activities.ActivitiesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The synthetic workout and track ([SyntheticRun]) from the watch to the activity list: the
 * sync manager fetches them from a watch that answers with exactly those bytes, the store saves
 * what the sync hands it into the real database, and the activity list reads it from there.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyntheticRunSyncTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-15T18:03:00Z"), ZoneId.of("Europe/Berlin"))
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CompanionDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = TrainingRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a synced run lists under Activities with its map, and the kept records hold it`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val settings = InMemorySettings(sampleMode = true)
            // The sync runs on virtual time; the database answers on its own threads, so the
            // answers are saved in the order the sync handed them out once it is done.
            val handedOut = mutableListOf<SyncOutput>()
            val manager = WatchSyncManager(
                settings = settings,
                transportFor = {
                    FakeGattWatch(backgroundScope).also {
                        it.watch.records[0x04] = listOf(SyntheticRun.training)
                        it.watch.records[0x05] = listOf(SyntheticRun.gps)
                    }
                },
                // Saved once the sync is done; a store with nothing on it yet counts each workout as new.
                save = { output ->
                    handedOut += output
                    SyncSaved(workouts = (output as? SyncOutput.Sessions)?.takeIf { it.type == SyncDataType.TRAINING }?.sessions?.size ?: 0)
                },
                scope = this,
                clock = clock,
                timeSource = testScheduler.timeSource,
            )
            manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
            manager.syncNow()
            advanceUntilIdle()
            val outcome = assertNotNull(manager.state.value.lastOutcome)
            assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind)
            assertEquals(1, outcome.sessions)

            val store = SyncStore(repository)
            handedOut.forEach { store.save(it) }
            assertEquals(KeptRecovery.NONE, store.recoverKept(clock.zone), "nothing left to read again")

            val data = TrainingData(settings, WatchTrainingSource(repository), SampleTrainingSource(clock))
            val list = ActivitiesViewModel(data, clock, FakeImport()).state.filterNotNull().first()
            assertEquals(false, list.isSample)
            val row = list.groups.single().sessions.single()
            assertEquals("session-1447609989", row.id)
            assertEquals(577, row.durationSeconds)
            assertEquals(812, row.distanceMeters)
            assertTrue(row.hasGps)
            assertEquals(290, repository.session(row.id)?.gpsTrack?.points?.size)
            assertEquals(
                listOf(RawRecordKind.ACTIVITY to row.id, RawRecordKind.GPS to row.id),
                repository.allRawRecords().filter { it.record.kind == RawRecordKind.ACTIVITY || it.record.kind == RawRecordKind.GPS }.map { it.record.kind to it.sessionId },
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a saved run whose session is gone comes back from its kept records, once, under its own id`() = runTest {
        val kept = listOf(
            RawWatchRecord(RawRecordKind.ACTIVITY, SyntheticRun.TRAINING_RECEIVED_AT, SyntheticRun.training),
            RawWatchRecord(RawRecordKind.GPS, SyntheticRun.GPS_RECEIVED_AT, SyntheticRun.gps),
        )
        val run = KeptRecordReplay(clock.zone).replay(kept).sessions.single()
        repository.saveSession(run.session.copy(title = null), run.raw)
        // The phone keeps the records linked to the session, but its saved copy is gone.
        db.sessions().delete(run.session.id)
        assertTrue(repository.observeSessions().first().isEmpty())

        // Read again with the phone in another zone: the session still comes back as it was.
        val store = SyncStore(repository)
        assertEquals(KeptRecovery(sessions = 1, tracks = 1), store.recoverKept(ZoneId.of("Europe/London")))
        val listed = repository.observeSessions().first().single()
        assertEquals("session-1447609989", listed.id)
        assertTrue(listed.hasGps)
        assertEquals(run.session, repository.session(listed.id))
        assertEquals(KeptRecovery.NONE, store.recoverKept(ZoneId.of("Europe/London")), "restored once, then left alone")
        assertEquals(1, repository.observeSessions().first().size)
    }

    @Test
    fun `the saved run exports in every format, its raw bytes included in the archive`() = runTest {
        val kept = listOf(
            RawWatchRecord(RawRecordKind.ACTIVITY, SyntheticRun.TRAINING_RECEIVED_AT, SyntheticRun.training),
            RawWatchRecord(RawRecordKind.GPS, SyntheticRun.GPS_RECEIVED_AT, SyntheticRun.gps),
        )
        val run = KeptRecordReplay(clock.zone).replay(kept).sessions.single()
        repository.saveSession(run.session, run.raw)
        val session = assertNotNull(repository.session(run.session.id))
        val exporter = SessionExporter()
        assertEquals(ExportFormat.entries, exporter.availableFormats(session))

        val fit = exporter.export(session, ExportFormat.FIT).bytes
        assertEquals(".FIT", String(fit, 8, 4, Charsets.US_ASCII))
        val gpx = String(exporter.export(session, ExportFormat.GPX).bytes, Charsets.UTF_8)
        assertEquals(290, Regex("<trkpt ").findAll(gpx).count())
        val tcx = String(exporter.export(session, ExportFormat.TCX).bytes, Charsets.UTF_8)
        assertTrue("<Trackpoint>" in tcx)
        val archive = String(exporter.export(session, ExportFormat.JSON_ARCHIVE, repository.rawRecordsFor(session.id)).bytes, Charsets.UTF_8)
        assertTrue("session-1447609989" in archive)
    }
}
