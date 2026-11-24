package app.fit100companion.data

import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.model.SampleSessions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TrainingDataTest {
    private val watchSession = SampleSessions.outdoorRun()
    private val settings = InMemorySettings(sampleMode = true)
    private val data = TrainingData(settings, FakeWatchSource(listOf(watchSession)), SampleTrainingSource(TestClock))

    @Test
    fun `sample mode shows only sample data and switching shows only the watch's`() = runTest {
        val sample = data.sessions().first()
        assertTrue(sample.isNotEmpty() && sample.all { it.id.startsWith("sample-") })
        settings.setSampleMode(false)
        assertEquals(listOf(watchSession.id), data.sessions().first().map { it.id })
        assertTrue(data.daily(LocalDate.of(2015, 11, 1), LocalDate.of(2015, 11, 15)).first().isEmpty())
    }

    @Test
    fun `sessions resolve by id regardless of the current mode`() = runTest {
        val sampleId = data.sessions().first().first().id
        assertNotNull(data.session(watchSession.id))
        settings.setSampleMode(false)
        assertNotNull(data.session(sampleId))
    }

    @Test
    fun `sample daily data covers today`() = runTest {
        val today = LocalDate.now(TestClock)
        assertEquals(listOf(today.toString()), data.daily(today, today).first().map { it.date })
        assertNotNull(data.health(today, today).first().single().sleep)
    }

    @Test
    fun `sample data counts the watch's workouts it hides, and showing the watch's data turns it off`() = runTest {
        assertEquals(1, data.hiddenWatchSessions.first())
        data.showWatchData()
        assertEquals(false, settings.sampleMode.value)
        assertEquals(0, data.hiddenWatchSessions.first())
        assertEquals(listOf(watchSession.id), data.sessions().first().map { it.id })
    }
}
