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
import app.fit100companion.insights.GoalKind
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.SyncOutput
import app.fit100companion.ui.home.HomeUiState
import app.fit100companion.ui.home.HomeViewModel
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
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Synthetic steps records from the watch to the dashboard's daily goals: the morning of
 * 2015-11-16, worn since midnight and not moved yet (2 active kcal), and the day before.
 * The calorie goal counts the active kcal the watch shows, never the resting share its records
 * also carry (658 kcal by 10:07 without a single step).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyntheticDaySyncTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-16T09:07:44Z"), ZoneId.of("Europe/Berlin"))
    private val today = LocalDate.of(2015, 11, 16)
    private val yesterday = LocalDate.of(2015, 11, 15)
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

    private fun home() = HomeViewModel(TrainingData(InMemorySettings(sampleMode = false), WatchTrainingSource(repository), SampleTrainingSource(clock)), clock)

    private fun HomeUiState.goal(kind: GoalKind): Long = dashboard.goals.first { it.kind == kind }.current

    @Test
    fun `after a sync, a watch just put on and not moved shows the 2 kcal it counted on the dashboard, not 658`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            // The database answers on its own threads, so the answers are saved once the sync is done.
            val handedOut = mutableListOf<SyncOutput>()
            val manager = WatchSyncManager(
                settings = InMemorySettings(sampleMode = true),
                transportFor = { FakeGattWatch(backgroundScope).also { it.watch.records[0x08] = listOf(SyntheticRecords.steps1007Today) } },
                save = { handedOut += it; SyncSaved.NONE },
                scope = this,
                clock = clock,
                timeSource = testScheduler.timeSource,
            )
            manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
            manager.syncNow()
            advanceUntilIdle()
            assertEquals(SyncOutcome.Kind.COMPLETE, assertNotNull(manager.state.value.lastOutcome).kind)
            val store = SyncStore(repository)
            handedOut.forEach { store.save(it) }

            val shown = home().state.filterNotNull().first { it.day == today }
            assertEquals(2, shown.goal(GoalKind.CALORIES))
            assertEquals(0, shown.goal(GoalKind.STEPS))
            assertEquals(0, shown.goal(GoalKind.DISTANCE))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `days an earlier decode saved follow the corrected one from their kept records, once`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            // What the earlier decode saved: the kcal with the resting share of the latest records.
            repository.saveDaily(DailyActivity(yesterday.toString(), 7447, 1541, 5519, 53 * 60L, 15))
            repository.saveDaily(DailyActivity(today.toString(), 0, 650, 0, 0, 15))
            val received = Instant.parse("2015-11-15T16:20:45Z").toEpochMilli()
            repository.saveUnparsed(
                listOf(
                    RawWatchRecord(RawRecordKind.DAILY, received, SyntheticRecords.steps1720),
                    RawWatchRecord(RawRecordKind.DAILY, received + 1_000, SyntheticRecords.heartRate1720),
                    RawWatchRecord(RawRecordKind.DAILY, received + 6_000_000, SyntheticRecords.steps1903),
                    RawWatchRecord(RawRecordKind.DAILY, received + 60_000_000, SyntheticRecords.steps1007Today),
                    RawWatchRecord(RawRecordKind.DAILY, received + 60_001_000, SyntheticRecords.steps1007Today.copyOf(100)),
                ),
            )
            val redecode = KeptDaysRedecode(ApplicationProvider.getApplicationContext(), SyncStore(repository))

            assertEquals(2, redecode.runIfDue(), "one day per date, the truncated record passed over")
            val days = repository.observeDaily(yesterday.toString(), today.toString()).first()
            assertEquals(listOf(309L, 2L), days.map { it.calories }, "the active kcal of each date's latest record")
            assertEquals(listOf(7447L, 0L), days.map { it.steps })
            assertEquals(listOf(5519L, 0L), days.map { it.distanceMeters })

            val vm = home()
            assertEquals(2, vm.state.filterNotNull().first { it.day == today }.goal(GoalKind.CALORIES))
            vm.showPreviousDay()
            assertEquals(309, vm.state.filterNotNull().first { it.day == yesterday }.goal(GoalKind.CALORIES))

            repository.saveDaily(days.last().copy(calories = 7))
            assertNull(redecode.runIfDue(), "the kept records are read again only when the decode changes")
            assertEquals(7, repository.observeDaily(today.toString(), today.toString()).first().single().calories)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
