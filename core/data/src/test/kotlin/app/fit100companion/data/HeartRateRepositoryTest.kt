package app.fit100companion.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeartRateRepositoryTest {
    private lateinit var db: CompanionDatabase
    private lateinit var repo: HeartRateRepository

    private val start = 1_794_844_800_000L
    private fun sample(second: Int, bpm: Int) = HeartRateSample(start + second * 1_000L, bpm)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repo = HeartRateRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a recording is listed once it is finished, with its summary and every reading`() = runTest {
        val id = repo.begin(start)
        repo.append(id, listOf(sample(1, 90), sample(2, 100)))
        assertTrue(repo.recordings().first().isEmpty(), "a recording in progress is not listed")

        val summary = HeartRateSummary(start, start + 4_000, minBpm = 90, maxBpm = 120, averageBpm = 103, sampleCount = 3)
        repo.finish(id, summary, listOf(sample(3, 120)))

        assertEquals(listOf(HeartRateRecording(id, summary)), repo.recordings().first())
        assertEquals(HeartRateRecording(id, summary), repo.recording(id))
        assertEquals(listOf(sample(1, 90), sample(2, 100), sample(3, 120)), repo.samples(id))
    }

    @Test
    fun `recordings are listed newest first`() = runTest {
        val older = repo.begin(start)
        repo.finish(older, HeartRateSummary(start, start + 1_000, 80, 80, 80, 1), listOf(sample(1, 80)))
        val newer = repo.begin(start + 3_600_000)
        repo.finish(newer, HeartRateSummary(start + 3_600_000, start + 3_601_000, 90, 90, 90, 1), listOf(sample(3_601, 90)))
        assertEquals(listOf(newer, older), repo.recordings().first().map { it.id })
    }

    @Test
    fun `a reading at a moment already stored is kept once`() = runTest {
        val id = repo.begin(start)
        repo.append(id, listOf(sample(1, 90)))
        repo.append(id, listOf(sample(1, 90), sample(2, 95)))
        assertEquals(listOf(sample(1, 90), sample(2, 95)), repo.samples(id))
    }

    @Test
    fun `deleting a recording removes its readings too`() = runTest {
        val kept = repo.begin(start)
        repo.finish(kept, HeartRateSummary(start, start + 1_000, 80, 80, 80, 1), listOf(sample(1, 80)))
        val id = repo.begin(start + 10_000)
        repo.finish(id, HeartRateSummary(start + 10_000, start + 12_000, 90, 90, 90, 1), listOf(sample(11, 90)))

        repo.delete(id)

        assertEquals(listOf(kept), repo.recordings().first().map { it.id })
        assertNull(repo.recording(id))
        assertTrue(repo.samples(id).isEmpty())
        assertEquals(listOf(sample(1, 80)), repo.samples(kept))
    }

    @Test
    fun `a recording left open is finished at its last reading, one without readings is removed`() = runTest {
        val interrupted = repo.begin(start)
        repo.append(interrupted, listOf(sample(1, 80), sample(2, 110), sample(5, 95)))
        val empty = repo.begin(start + 60_000)

        repo.finishInterrupted()

        assertEquals(HeartRateSummary(start, start + 5_000, 80, 110, 95, 3), repo.recording(interrupted)?.summary)
        assertNull(repo.recording(empty))
        assertEquals(listOf(interrupted), repo.recordings().first().map { it.id })
    }
}
