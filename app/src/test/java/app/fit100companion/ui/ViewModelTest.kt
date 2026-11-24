package app.fit100companion.ui

import app.fit100companion.FakeImport
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.DateFilter
import app.fit100companion.model.SportKind
import app.fit100companion.ui.activities.ActivitiesViewModel
import app.fit100companion.ui.analysis.AnalysisUiState
import app.fit100companion.ui.analysis.AnalysisViewModel
import app.fit100companion.ui.home.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    private val settings = InMemorySettings(sampleMode = true)
    private val data = TrainingData(settings, FakeWatchSource(), SampleTrainingSource(TestClock))

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `home builds today's dashboard from the data`() = runTest {
        val vm = HomeViewModel(data, TestClock)
        backgroundScope.launchCollect(vm.state)
        val state = vm.state.filterNotNull().first()
        assertTrue(state.isSample)
        assertEquals("2015-11-15", state.dashboard.date.toString())
        assertTrue(state.dashboard.recent.isNotEmpty())
    }

    @Test
    fun `activity filters update the list and the summary`() = runTest {
        val vm = ActivitiesViewModel(data, TestClock, FakeImport())
        backgroundScope.launchCollect(vm.state)
        val all = vm.state.filterNotNull().first()
        vm.toggleSport(SportKind.OUTDOOR_RUNNING)
        val runs = vm.state.filterNotNull().first { it.filter.sports.isNotEmpty() }
        assertTrue(runs.groups.flatMap { it.sessions }.all { it.sportKind == SportKind.OUTDOOR_RUNNING })
        assertTrue(runs.summary.count in 1 until all.summary.count)
        vm.setDates(DateFilter.LastDays(7))
        val recentRuns = vm.state.filterNotNull().first { it.filter.dates is DateFilter.LastDays }
        assertTrue(recentRuns.summary.count <= runs.summary.count)
        vm.reset()
        assertEquals(all.summary, vm.state.filterNotNull().first { it.filter.sports.isEmpty() && it.filter.dates == DateFilter.AllTime }.summary)
    }

    @Test
    fun `the Today date filter keeps only today's sessions`() = runTest {
        val vm = ActivitiesViewModel(data, TestClock, FakeImport())
        backgroundScope.launchCollect(vm.state)
        vm.setDates(DateFilter.Today)
        val today = vm.state.filterNotNull().first { it.filter.dates == DateFilter.Today }
        val shown = today.groups.flatMap { it.sessions }
        assertTrue(shown.isNotEmpty())
        assertTrue(shown.all { it.startLocal.toLocalDate() == today.today })
        assertEquals(shown.size, today.summary.count)
        assertTrue(today.summary.count < today.totalCount)
    }

    @Test
    fun `analysis loads a session, exports it and tracks the selection`() = runTest {
        val id = data.sessions().first().first { it.sportKind == SportKind.OUTDOOR_RUNNING }.id
        val vm = AnalysisViewModel(id, data, SessionExporter(), settings)
        val ready = vm.state.filterIsInstance<AnalysisUiState.Ready>().first()
        assertTrue(ready.isSample)
        assertEquals(ExportFormat.entries, vm.availableFormats())
        val fit = vm.export(ExportFormat.FIT)
        assertTrue(fit.fileName.endsWith(".fit") && fit.bytes.isNotEmpty())
        vm.selectMoment(300)
        assertEquals(300, vm.selection.value.offsetSeconds)
        vm.toggleSplit(2)
        assertEquals(2, vm.selection.value.splitNumber)
        assertEquals(null, vm.selection.value.offsetSeconds)
        vm.toggleSplit(2)
        assertEquals(null, vm.selection.value.splitNumber)
        vm.enableMapTiles()
        assertTrue(vm.mapTiles.value)
    }

    @Test
    fun `an unknown session id ends in not found`() = runTest {
        val vm = AnalysisViewModel("session-404", data, SessionExporter(), settings)
        assertEquals(AnalysisUiState.NotFound, vm.state.first { it != AnalysisUiState.Loading })
    }
}

private fun <T> CoroutineScope.launchCollect(flow: Flow<T>) = launch { flow.collect {} }
