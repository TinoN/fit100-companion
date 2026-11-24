package app.fit100companion.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.TrainingRepository
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.ui.watch.SyncWording
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two syncs on 2015-11-23 (16:46, then 16:48), end to end through the real manager and
 * database: the last finished sync was on 2015-11-19, and in between another app collected the
 * watch's stored days and every workout but the last one. The watch hands each record over only
 * once, so the sync cannot bring them back; it tells the user instead, once, and the next sync,
 * with nothing missed since, says nothing of it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MissedDaysSyncTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val clock = Clock.fixed(Instant.parse("2015-11-23T15:46:30Z"), berlin)
    private val today = LocalDate.of(2015, 11, 23)
    private val lastSync = LocalDate.of(2015, 11, 19).atTime(18, 58).atZone(berlin).toInstant().toEpochMilli()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repository = TrainingRepository(db)
    }

    @After
    fun tearDown() = db.close()

    /** The watch's workout queue, kept between its connections: only the one workout no other app took. */
    private val workouts = ArrayDeque(listOf(SyntheticRun.training))

    private val todaySteps = RecordFixtures.stepsRecord(today, listOf(RecordFixtures.stepsItem(5250, 77, 3900, 120)), today = 1)

    private fun TestScope.manager(settings: InMemorySettings, diagnostics: SyncDiagnosticsStore): WatchSyncManager {
        val store = SyncStore(repository)
        return WatchSyncManager(
            settings = settings,
            transportFor = {
                FakeGattWatch(backgroundScope).also {
                    it.watch.records[0x08] = listOf(todaySteps)
                    it.watch.stored[0x04] = workouts
                }
            },
            save = { output -> runBlocking { store.save(output) } },
            scope = this,
            clock = clock,
            timeSource = testScheduler.timeSource,
            diagnostics = diagnostics,
        )
    }

    @Test
    fun `days the watch no longer held since the last sync are named once, calmly, and the next sync says nothing of them`() = runTest {
        val settings = InMemorySettings(sampleMode = false, lastSyncMillis = lastSync)
        val diagnostics = SyncDiagnosticsStore.InMemory()
        val manager = manager(settings, diagnostics)
        manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))

        // 16:46: the one workout left and today's steps arrive; the stored days 11-20 to 11-22 do not.
        manager.syncNow()
        advanceUntilIdle()
        val first = assertNotNull(manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, first.kind, first.detail)
        assertEquals(listOf("2015-11-20", "2015-11-21", "2015-11-22"), first.missedDays)
        assertEquals(1, repository.observeSessions().first().size, "the one workout the watch still held is saved")
        assertEquals(
            "Up to date: 1 workout, 1 day. The watch no longer had 3 days since the last sync. " +
                "Another app connected to it (such as Decathlon's) most likely collected them first, with any workouts.",
            SyncWording.outcome(context.resources, first),
        )
        assertTrue(!SyncWording.isProblem(first), "a calm note, not an error")
        val log = assertNotNull(diagnostics.load())
        assertTrue(log.contains("Missed: the watch no longer held 2015-11-20, 2015-11-21, 2015-11-22"), log)
        assertTrue(log.contains("history: the watch no longer held 2015-11-20, 2015-11-21, 2015-11-22, days after the last finished sync (2015-11-19)"), log)

        // 16:48: the last finished sync is today now; nothing more to name.
        manager.syncNow()
        advanceUntilIdle()
        val again = assertNotNull(manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, again.kind, again.detail)
        assertEquals(emptyList(), again.missedDays)
        assertEquals("Up to date. Nothing new on the watch.", SyncWording.outcome(context.resources, again))
    }

    @Test
    fun `a first sync names no missed days`() = runTest {
        val manager = manager(InMemorySettings(sampleMode = false), SyncDiagnosticsStore.InMemory())
        manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
        manager.syncNow()
        advanceUntilIdle()
        val outcome = assertNotNull(manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        assertEquals(emptyList(), outcome.missedDays)
    }
}
