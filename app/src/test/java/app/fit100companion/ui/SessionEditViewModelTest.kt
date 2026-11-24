package app.fit100companion.ui

import app.fit100companion.FakeImport
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.SessionExporter
import app.fit100companion.model.SampleSessions
import app.fit100companion.sample.SampleData
import app.fit100companion.ui.activities.ActivitiesViewModel
import app.fit100companion.ui.analysis.AnalysisUiState
import app.fit100companion.ui.analysis.AnalysisViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.time.LocalDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Renaming and deleting a session through the screens' view models. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionEditViewModelTest {
    private val run = SampleSessions.outdoorRun()
    private val treadmill = SampleSessions.treadmillRun()
    private val settings = InMemorySettings(sampleMode = false)
    private val watch = FakeWatchSource(listOf(run, treadmill))
    private val data = TrainingData(settings, watch, SampleTrainingSource(TestClock))

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a title is stored trimmed and cut, and a blank one gives the default back`() {
        assertEquals("Sunday long run", TrainingData.normalizedTitle("  Sunday long run \n"))
        assertNull(TrainingData.normalizedTitle("   "))
        assertNull(TrainingData.normalizedTitle(null))
        assertEquals(TrainingData.MAX_TITLE_LENGTH, TrainingData.normalizedTitle("x".repeat(200))!!.length)
    }

    @Test
    fun `renaming in the list changes the session and the list follows`() = runTest {
        val vm = ActivitiesViewModel(data, TestClock, FakeImport())
        backgroundScope.launchCollect(vm.state)
        assertTrue(vm.canEdit(run.id))
        vm.rename(run.id, "  Sunday long run ")
        val renamed = vm.state.filterNotNull().first { state -> state.groups.flatMap { it.sessions }.any { it.title == "Sunday long run" } }
        assertEquals(2, renamed.totalCount)
        assertEquals("Sunday long run", watch.session(run.id)!!.title)

        vm.rename(run.id, "")
        vm.state.filterNotNull().first { state -> state.groups.flatMap { it.sessions }.single { it.id == run.id }.title == null }
        assertNull(vm.editFailure.value)
    }

    @Test
    fun `deleting in the list removes the session at once and leaves the others`() = runTest {
        val vm = ActivitiesViewModel(data, TestClock, FakeImport())
        backgroundScope.launchCollect(vm.state)
        vm.delete(run.id)
        val after = vm.state.filterNotNull().first { it.totalCount == 1 }
        assertEquals(listOf(treadmill.id), after.groups.flatMap { it.sessions }.map { it.id })
        assertNull(watch.session(run.id))
    }

    @Test
    fun `sample sessions cannot be renamed or deleted`() = runTest {
        val sampleData = TrainingData(InMemorySettings(sampleMode = true), watch, SampleTrainingSource(TestClock))
        val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone).sessions.first()
        assertFalse(sampleData.canEdit(sample.id))
        assertFailsWith<IllegalArgumentException> { sampleData.rename(sample.id, "Mine now") }
        assertFailsWith<IllegalArgumentException> { sampleData.delete(sample.id) }

        val vm = AnalysisViewModel(sample.id, sampleData, SessionExporter(), settings)
        val ready = vm.state.filterIsInstance<AnalysisUiState.Ready>().first()
        assertFalse(ready.canEdit)
        vm.rename("Mine now")
        vm.delete()
        assertEquals(ready, vm.state.value, "a sample session is left as it is")
        assertNull(vm.editFailure.value)
    }

    @Test
    fun `renaming on the session screen shows the new title and exports under it`() = runTest {
        val vm = AnalysisViewModel(run.id, data, SessionExporter(), settings)
        val ready = vm.state.filterIsInstance<AnalysisUiState.Ready>().first()
        assertTrue(ready.canEdit)
        assertNull(ready.title)

        vm.rename(" Hill repeats ")
        val renamed = vm.state.filterIsInstance<AnalysisUiState.Ready>().first { it.title == "Hill repeats" }
        assertTrue(renamed.analysis === ready.analysis, "the analysis is not computed again")
        assertEquals("Hill repeats", watch.session(run.id)!!.title)
        val tcx = String(vm.export(ExportFormat.TCX).bytes, Charsets.UTF_8)
        assertTrue("Hill repeats" in tcx, "the export carries the new title")

        vm.rename(null)
        vm.state.filterIsInstance<AnalysisUiState.Ready>().first { it.title == null }
        assertNull(watch.session(run.id)!!.title)
    }

    @Test
    fun `deleting on the session screen removes it and closes the screen`() = runTest {
        val vm = AnalysisViewModel(run.id, data, SessionExporter(), settings)
        vm.state.filterIsInstance<AnalysisUiState.Ready>().first()
        vm.delete()
        assertEquals(AnalysisUiState.Deleted, vm.state.value)
        assertNull(watch.session(run.id))
        assertEquals(listOf(treadmill.id), data.sessions().first().map { it.id })
    }
}

private fun <T> CoroutineScope.launchCollect(flow: Flow<T>) = launch { flow.collect {} }
