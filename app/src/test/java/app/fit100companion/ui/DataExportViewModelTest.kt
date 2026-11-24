package app.fit100companion.ui

import android.net.Uri
import app.fit100companion.FakeExportSource
import app.fit100companion.FakeImport
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.export.ExportMetadata
import app.fit100companion.meditation.InMemoryMeditationStore
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SportKind
import app.fit100companion.ui.profile.DataExportState
import app.fit100companion.ui.profile.DataExportViewModel
import app.fit100companion.ui.profile.ExportDestinations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The export's days and choices, and that sits join the workouts in every list; Robolectric only for [Uri]s. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataExportViewModelTest {
    private val run = SampleSessions.outdoorRun()
    private val store = InMemoryMeditationStore()
    private val watch = FakeWatchSource(sessions = listOf(run), days = listOf(DailyActivity("2015-11-10", 100, 1, 1, 1, 15)))

    private val nowhere = object : ExportDestinations {
        override fun openDocument(uri: Uri): OutputStream? = null

        override fun shareFile(fileName: String): File = File.createTempFile("export", ".zip")
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(source: FakeExportSource = FakeExportSource(watch, store)) =
        DataExportViewModel(source, FakeImport(), nowhere, ExportMetadata(), TestClock)

    private suspend fun DataExportViewModel.loaded(): DataExportState = state.first { it.inventory != null }

    @Test
    fun `the days follow what is on the phone until the user picks some`() = runTest {
        val vm = viewModel()
        assertEquals(LocalDate.of(2015, 11, 10)..LocalDate.of(2015, 11, 14), vm.loaded().selection!!.let { it.from..it.to })

        vm.setIncludeDaily(true)
        vm.setDays(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 12))
        val picked = vm.state.value.selection!!
        assertEquals(LocalDate.of(2015, 11, 12), picked.from, "in either order")
        assertEquals(LocalDate.of(2015, 11, 14), picked.to)
        assertTrue(picked.includeDaily, "the daily-data choice stays")
        assertEquals(0, vm.state.value.plan!!.days, "the 10th lies outside the picked days")

        vm.refresh()
        vm.loaded()
        assertEquals(LocalDate.of(2015, 11, 12), vm.state.value.selection!!.from, "picked days stay when the phone is counted again")

        vm.showAllDays()
        assertEquals(LocalDate.of(2015, 11, 10), vm.state.value.selection!!.from)
        assertTrue(vm.state.value.selection!!.includeDaily)
        assertEquals(1, vm.state.value.plan!!.days)
    }

    @Test
    fun `nothing on the phone leaves nothing to export`() = runTest {
        val vm = viewModel(FakeExportSource(FakeWatchSource(), InMemoryMeditationStore()))
        val state = vm.loaded()
        assertNull(state.selection)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `a document that cannot be written ends in a plain failure`() = runTest {
        val vm = viewModel()
        vm.loaded()
        vm.saveExport(Uri.parse("content://nowhere/export.zip"))
        val ended = vm.state.first { it.work == DataExportState.Work.Idle && it.outcome != null }
        assertEquals(DataExportState.Outcome.Failed("the chosen file cannot be written", backup = false), ended.outcome)
    }

    @Test
    fun `sits join the workouts in every list, newest first, and are renamed and deleted in their own store`() = runTest {
        val sitMillis = (run.startEpochSecond + 3_600) * 1_000
        val sit = MeditationSession(MeditationSession.idFor(sitMillis), sitMillis, 3_600, sitMillis + 600_000, 8, 600, null, 600, 0, true)
        store.add(sit)
        val settings = InMemorySettings(sampleMode = false)
        val data = TrainingData(settings, watch, SampleTrainingSource(TestClock), store)
        assertEquals(listOf(sit.id, run.id), data.sessions().first().map { it.id })
        assertEquals(SportKind.MEDITATION, data.sessions().first().first().sportKind)

        data.rename(sit.id, "  Dawn sit  ")
        assertEquals("Dawn sit", store.session(sit.id)?.title)
        assertEquals(null, watch.session(sit.id), "the workouts are left alone")
        data.delete(sit.id)
        assertEquals(listOf(run.id), data.sessions().first().map { it.id })

        store.add(sit)
        settings.setSampleMode(true)
        assertTrue(data.sessions().first().none { MeditationSession.isMeditationId(it.id) }, "sample data shows no real sits")
    }
}
