package app.fit100companion.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SportKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeditationRepositoryTest {
    private lateinit var db: CompanionDatabase
    private lateinit var repo: MeditationRepository

    /** 2015-11-18 07:00:08 in UTC+1. */
    private val start = 1_447_826_408_000L

    private val begun = MeditationSession(
        id = MeditationSession.idFor(start),
        startEpochMillis = start,
        utcOffsetSeconds = 3_600,
        endEpochMillis = start,
        settleSeconds = 8,
        plannedMainSeconds = 45 * 60L,
        plannedMettaSeconds = 10 * 60L,
        mainSeconds = 0,
        mettaSeconds = 0,
        completed = false,
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repo = MeditationRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a sit is listed once finished, with its Metta split and its heart rate`() = runTest {
        repo.begin(begun)
        repo.appendHeartRate(begun.id, listOf(HeartRateSample(start + 1_000, 70), HeartRateSample(start + 2_000, 64)))
        assertTrue(repo.sessions().first().isEmpty(), "a sit in progress is not listed")
        assertNull(repo.session(begun.id))

        repo.appendHeartRate(begun.id, listOf(HeartRateSample(start + 3_000, 58)))
        val finished = repo.finish(begun.id, start + 55 * 60_000L, mainSeconds = 2_700, mettaSeconds = 600, completed = true)

        val expected = begun.copy(
            endEpochMillis = start + 55 * 60_000L,
            mainSeconds = 2_700,
            mettaSeconds = 600,
            completed = true,
            heartRate = MeditationHeartRate(averageBpm = 64, minBpm = 58, maxBpm = 70, sampleCount = 3),
        )
        assertEquals(expected, finished)
        assertEquals(listOf(expected), repo.sessions().first())
        assertEquals(listOf(70, 64, 58), repo.heartRate(begun.id).map { it.bpm })
    }

    @Test
    fun `as a list row a sit is a meditation with its split`() = runTest {
        repo.begin(begun)
        val finished = repo.finish(begun.id, start + 55 * 60_000L, 2_700, 600, completed = true)!!
        val row = finished.toOverview()
        assertEquals(SportKind.MEDITATION, row.sportKind)
        assertEquals(3_300L, row.durationSeconds)
        assertEquals(2_700L, row.meditation?.mainSeconds)
        assertEquals(600L, row.meditation?.mettaSeconds)
        assertEquals(start / 1_000, row.startEpochSecond)
    }

    @Test
    fun `a sit the app could not finish is finished from its last note, however short it ran`() = runTest {
        repo.begin(begun)
        repo.progress(begun.id, start + 180_000, mainSeconds = 180, mettaSeconds = 0)
        val short = begun.copy(id = MeditationSession.idFor(start + 86_400_000), startEpochMillis = start + 86_400_000)
        repo.begin(short)
        repo.progress(short.id, short.startEpochMillis + 30_000, mainSeconds = 30, mettaSeconds = 0)

        repo.finishInterrupted()

        val kept = repo.sessions().first().associateBy { it.id }
        assertEquals(setOf(begun.id, short.id), kept.keys)
        assertEquals(180L, kept.getValue(begun.id).mainSeconds)
        assertEquals(start + 180_000, kept.getValue(begun.id).endEpochMillis)
        assertEquals(30L, kept.getValue(short.id).mainSeconds, "a sit of half a minute survives the app stopping")
        assertTrue(kept.values.none { it.completed })
        assertTrue(db.meditation().unfinished().isEmpty())
    }

    @Test
    fun `a finished sit takes no more notes`() = runTest {
        repo.begin(begun)
        repo.finish(begun.id, start + 60_000, 60, 0, completed = true)
        repo.progress(begun.id, start + 999_000, 999, 0)
        assertEquals(60L, repo.session(begun.id)?.mainSeconds)
    }

    @Test
    fun `renaming and deleting a sit`() = runTest {
        repo.begin(begun)
        repo.appendHeartRate(begun.id, listOf(HeartRateSample(start + 1_000, 70)))
        repo.finish(begun.id, start + 60_000, 60, 0, completed = true)
        repo.rename(begun.id, "Morning sit")
        assertEquals("Morning sit", repo.session(begun.id)?.title)
        repo.delete(begun.id)
        assertTrue(repo.sessions().first().isEmpty())
        assertTrue(repo.heartRate(begun.id).isEmpty(), "its readings go with it")
    }

    @Test
    fun `restoring a sit adds it once and keeps the one on the phone`() = runTest {
        val sit = begun.copy(
            mainSeconds = 2_700,
            mettaSeconds = 600,
            completed = true,
            title = "From the backup",
            heartRate = MeditationHeartRate(66, 66, 66, 1),
        )
        val readings = listOf(HeartRateSample(start + 1_000, 66))
        assertTrue(repo.restore(sit, readings))
        assertEquals(listOf(sit), repo.sessions().first())
        assertEquals(readings, repo.heartRate(sit.id))
        repo.rename(sit.id, "Edited on the phone")
        assertFalse(repo.restore(sit, readings))
        assertEquals("Edited on the phone", repo.session(sit.id)?.title)
    }
}
