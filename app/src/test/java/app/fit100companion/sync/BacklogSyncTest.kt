package app.fit100companion.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.data.TrainingRepository
import app.fit100companion.data.WatchTrainingSource
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.ui.home.HomeViewModel
import app.fit100companion.ui.sleep.SleepViewModel
import app.fit100companion.ui.watch.SyncWording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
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
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A watch with a backlog on 2015-11-18 15:57 ([SyntheticBacklog]: two days without a sync, two nights
 * worn, two workouts waiting), synced by the real sync manager into the real store, and then what
 * the user sees: the outcome in words, the dashboard reaching back to the earlier days, and the
 * Sleep screen with both nights. Then a second sync at once: nothing new, nothing twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BacklogSyncTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-18T14:57:30Z"), ZoneId.of("Europe/Berlin"))
    private val today = LocalDate.of(2015, 11, 18)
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

    /** The watch's queues, kept between its connections as the watch keeps them. */
    private val queues = SyntheticBacklog.storedAt1557()

    private fun TestScope.manager(outcomes: SyncOutcomeStore, phases: MutableList<WatchPhase>): WatchSyncManager {
        val store = SyncStore(repository)
        return WatchSyncManager(
            settings = InMemorySettings(sampleMode = false),
            transportFor = {
                FakeGattWatch(backgroundScope).also {
                    it.watch.records += SyntheticBacklog.todayAt1557
                    it.watch.stored += queues
                    it.watch.announcementAnswer = SyntheticBacklog.announceAnswer1557
                }
            },
            // The database answers on its own threads: each save is awaited where the sync hands it out.
            save = { output -> runBlocking { store.save(output) } },
            scope = this,
            clock = clock,
            timeSource = testScheduler.timeSource,
            outcomes = outcomes,
        ).also { manager -> backgroundScope.launchCollect(manager) { if (phases.lastOrNull() != it.phase) phases += it.phase } }
    }

    private fun data() = TrainingData(InMemorySettings(sampleMode = false), WatchTrainingSource(repository), SampleTrainingSource(clock))

    @Test
    fun `one sync brings the backlog, says so by count, and the dashboard and the Sleep screen show it`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val outcomes = SyncOutcomeStore.InMemory()
            val phases = mutableListOf<WatchPhase>()
            val manager = manager(outcomes, phases)
            manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
            manager.syncNow()
            advanceUntilIdle()

            // What the sync brought: both workouts, four days (2015-11-15 to today), both nights.
            val outcome = assertNotNull(manager.state.value.lastOutcome)
            assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
            assertEquals(listOf(2, 4, 2), listOf(outcome.sessions, outcome.days, outcome.nights))
            assertFalse(outcome.moreWaiting)
            assertEquals("Up to date: 2 workouts, 4 days, 2 nights", SyncWording.outcome(context.resources, outcome))
            assertEquals(outcome, outcomes.load())
            assertEquals(
                listOf(0, 1, 2),
                phases.filterIsInstance<WatchPhase.History>().filter { it.type == SyncDataType.STEPS }.map { it.records },
                "the earlier days have their own progress",
            )
            assertTrue(queues.filterKeys { it != 0x01 }.values.all { it.isEmpty() }, "everything acknowledged after it was saved")

            // Both workouts in the list, each with its route.
            val sessions = repository.observeSessions().first()
            assertEquals(listOf("session-1447850811", "session-1447684241"), sessions.map { it.id })
            assertTrue(sessions.all { it.hasGps })

            // The dashboard reaches back to 2015-11-15, the whole day the watch kept of it.
            val home = HomeViewModel(data(), clock)
            val opened = home.state.filterNotNull().first()
            assertEquals(LocalDate.of(2015, 11, 15), opened.days.first)
            assertEquals(listOf(0L, 0L, 0L, 7710L, 1200L, 2400L), opened.dashboard.week.take(6).map { it.steps }, "Steps this week: the seven days ending today")
            assertEquals(today, opened.dashboard.sleep!!.date, "last night's sleep")
            assertEquals(498, opened.dashboard.sleep!!.weekAvgAsleepMinutes)
            repeat(3) { home.showPreviousDay() }
            val earliest = home.state.filterNotNull().first { it.day == LocalDate.of(2015, 11, 15) }
            assertEquals(7710L, earliest.dashboard.goals.first().current)
            assertFalse(earliest.canShowPrevious)

            // The Sleep screen on the night that ended on the morning of 2015-11-17.
            val sleep = SleepViewModel(data(), LocalDate.of(2015, 11, 17), clock)
            val night = sleep.state.filterNotNull().first()
            assertEquals(listOf(22 * 60 + 58, 8 * 60 + 4, 546, 28), night.week.night!!.let { listOf(it.fallAsleepMinuteOfDay, it.wakeUpMinuteOfDay, it.asleepMinutes, it.stages.size) })
            assertEquals(LocalDate.of(2015, 11, 17), night.firstNight)
            assertFalse(night.canShowPrevious)
            sleep.showNext()
            val lastNight = sleep.state.filterNotNull().first { it.date == today }
            assertEquals(450, lastNight.week.night!!.asleepMinutes)
            assertEquals(498, lastNight.week.averageAsleepMinutes)
            assertFalse(lastNight.canShowNext)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a second sync right after brings nothing new and says so`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val manager = manager(SyncOutcomeStore.InMemory(), mutableListOf())
            manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
            manager.syncNow()
            advanceUntilIdle()
            val sessions = repository.observeSessions().first()
            val days = repository.dailyBetween("2015-11-01", "2015-11-30")

            manager.syncNow()
            advanceUntilIdle()
            val again = assertNotNull(manager.state.value.lastOutcome)
            assertEquals(SyncOutcome.Kind.COMPLETE, again.kind, again.detail)
            assertTrue(again.nothingNew, again.toString())
            assertEquals("Up to date. Nothing new on the watch.", SyncWording.outcome(context.resources, again))
            assertEquals(sessions, repository.observeSessions().first(), "nothing duplicated")
            assertEquals(days, repository.dailyBetween("2015-11-01", "2015-11-30"), "nothing older changed")
        } finally {
            Dispatchers.resetMain()
        }
    }
}
