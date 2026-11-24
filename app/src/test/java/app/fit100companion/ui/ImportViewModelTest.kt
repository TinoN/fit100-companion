package app.fit100companion.ui

import android.net.Uri
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.SessionImport
import app.fit100companion.ui.activities.ActivitiesViewModel
import app.fit100companion.ui.activities.ImportState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import kotlin.test.assertEquals

/** How the Activities screen's state follows an import; Robolectric only for real [Uri]s. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportViewModelTest {
    private val data = TrainingData(InMemorySettings(sampleMode = true), FakeWatchSource(), SampleTrainingSource(TestClock))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `an import shows its progress, ignores a second start while running, and ends in its summary`() = runTest {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val imports = object : SessionImport {
            override suspend fun importFiles(files: List<Uri>, onProgress: (done: Int, total: Int) -> Unit): ImportSummary {
                calls += files.size
                onProgress(0, files.size)
                onProgress(1, files.size)
                release.await()
                onProgress(files.size, files.size)
                return ImportSummary(files = files.size, added = listOf("import-1"), unreadable = files.size - 1)
            }

            override suspend fun importFolder(tree: Uri, onProgress: (done: Int, total: Int) -> Unit) = error("not used")
        }
        val vm = ActivitiesViewModel(data, TestClock, imports)
        backgroundScope.launch { vm.state.collect {} }
        val files = listOf("a", "b", "c").map { Uri.parse("content://x/$it") }

        vm.importFiles(emptyList())
        assertEquals(ImportState.Idle, vm.state.filterNotNull().first().import, "picking nothing starts nothing")
        vm.importFiles(files)
        assertEquals(ImportState.Importing(done = 1, total = 3), vm.state.filterNotNull().first { it.import is ImportState.Importing }.import)
        vm.importFiles(files)
        release.complete(Unit)
        val finished = vm.state.filterNotNull().first { it.import is ImportState.Finished }.import as ImportState.Finished
        assertEquals(ImportSummary(files = 3, added = listOf("import-1"), unreadable = 2), finished.summary)
        assertEquals(listOf(3), calls, "the second start while running was ignored")
        vm.dismissImport()
        assertEquals(ImportState.Idle, vm.state.filterNotNull().first { it.import == ImportState.Idle }.import)
    }
}
