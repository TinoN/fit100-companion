package app.fit100companion.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.databaseContainer
import app.fit100companion.TestZone
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.TrainingRepository
import app.fit100companion.importer.FileImport
import app.fit100companion.importer.FitSamples
import app.fit100companion.importer.FolderFile
import app.fit100companion.importer.GpxSamples
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.TcxSamples
import app.fit100companion.model.TrainingSession
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.activities.ActivitiesContent
import app.fit100companion.ui.activities.ActivitiesUiState
import app.fit100companion.ui.activities.ImportState
import app.fit100companion.ui.theme.Fit100CompanionTheme
import app.fit100companion.insights.ActivityFilter
import app.fit100companion.insights.PeriodSummary
import app.fit100companion.sync.SyncStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The user's way through an import: Activities, "Import", files or a folder from the system
 * picker, the activities in the list, and the analysis with map, curves and laps. Real database,
 * real import; only the system pickers are stood in for, handing back what the user would pick.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ImportUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository
    private lateinit var settings: InMemorySettings

    /** What each picker was asked for, and what it hands back. */
    private val pickerInputs = mutableListOf<Any?>()
    private var pickedFiles: List<Uri> = emptyList()
    private var pickedFolder: Uri? = null
    private val folderFiles = mutableListOf<FolderFile>()

    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                pickerInputs += input
                when (contract) {
                    is ActivityResultContracts.OpenMultipleDocuments -> dispatchResult(requestCode, pickedFiles)
                    is ActivityResultContracts.OpenDocumentTree -> dispatchResult(requestCode, pickedFolder)
                    else -> error("unexpected picker $contract")
                }
            }
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).build()
        repository = TrainingRepository(db)
        settings = InMemorySettings(sampleMode = true)
    }

    @After
    fun tearDown() = db.close()

    private fun launch() {
        val container = databaseContainer(db, settings, imports = { exchange ->
            FileImport(
                repository,
                settings,
                zone = { TestZone },
                open = { context.contentResolver.openInputStream(it) },
                listFolder = { folderFiles },
                restore = exchange,
                restoreRawRecords = { SyncStore(repository).importKept(it, TestZone) },
            )
        })
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                Fit100CompanionTheme { CompanionApp(container) }
            }
        }
    }

    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) })

    private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    /** The analysis reads the run from the database, so it appears a moment after the tap. */
    private fun waitForAnalysis() = compose.waitUntil(5_000) {
        runCatching { compose.onNodeWithTag("map").assertIsDisplayed() }.isSuccess ||
            runCatching { compose.onNodeWithTag("header").assertIsDisplayed() }.isSuccess
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun chooseFiles() {
        compose.onNodeWithTag("import").performClick()
        compose.onNodeWithTag("import-files").performClick()
    }

    @Test
    fun `importing a decathlon hub gpx lists the run and opens it with map and curves`() {
        pickedFiles = listOf(file(GpxSamples.HUB_SHAPE_BARE, GpxSamples.bytes(GpxSamples.HUB_SHAPE_BARE)))
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("import").assertIsDisplayed()
        compose.snapshot("activities-import-button")
        compose.onNodeWithTag("import").performClick()
        compose.onNodeWithTag("import-files").assertIsDisplayed()
        compose.onNodeWithTag("import-folder").assertIsDisplayed()
        compose.snapshot("activities-import-menu")

        compose.onNodeWithTag("import-files").performClick()
        assertEquals(listOf(listOf("*/*")), pickerInputs.map { (it as Array<*>).toList() })
        waitForText("Activity imported.")
        val id = TrainingSession.importedIdFor(Instant.parse("2026-03-07T09:15:00Z").epochSecond)
        waitForTag("activity-$id")
        assertFalse(settings.sampleMode.value, "sample data made way for the imported run")
        compose.onNodeWithText("Laufen im Freien").assertIsDisplayed()
        compose.snapshot("activities-imported-run")

        compose.onNodeWithTag("import-open").performClick()
        waitForAnalysis()
        compose.onNodeWithTag("map").assertIsDisplayed()
        compose.onNodeWithText("Imported from a GPX file (SportsTrackingData)").assertIsDisplayed()
        compose.onNodeWithText("1.80", substring = true).assertExists()
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("chart-PACE"))
        compose.onNodeWithTag("chart-PACE").assertIsDisplayed()
        listOf("chart-HEART_RATE", "chart-CADENCE", "zones", "splits").forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
    }

    @Test
    fun `picking several files imports each and says what came of them`() {
        pickedFiles = listOf(
            file(TcxSamples.WITH_HR_CADENCE_LAPS, TcxSamples.bytes(TcxSamples.WITH_HR_CADENCE_LAPS)),
            file("morning.fit", FitSamples.withHrCadenceLaps()),
            file(GpxSamples.WITH_HR_CADENCE, GpxSamples.bytes(GpxSamples.WITH_HR_CADENCE)),
            file("notes.txt", "shopping list".encodeToByteArray()),
        )
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        chooseFiles()
        waitForText("3 activities imported.")
        compose.onNodeWithText("3 activities imported. 1 file is not GPX, TCX or FIT.").assertIsDisplayed()
        compose.onNodeWithTag("import-open").assertDoesNotExist()
        assertEquals(3, runBlocking { repository.sessionIds() }.size)
        compose.snapshot("activities-imported-batch")

        // The FIT run, with the device's laps as the table and its maker named.
        val fitId = TrainingSession.importedIdFor(FitSamples.WITH_HR_CADENCE_LAPS_START.epochSecond)
        waitForTag("activity-$fitId")
        compose.onNodeWithTag("activity-$fitId").performClick()
        waitForAnalysis()
        compose.onNodeWithText("Imported from a FIT file (Garmin)").assertIsDisplayed()
        compose.snapshot("analysis-imported-fit-top")
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("chart-HEART_RATE"))
        compose.onNodeWithTag("chart-HEART_RATE").assertIsDisplayed()
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("splits"))
        compose.onNodeWithText("Laps").assertIsDisplayed()
        listOf("split-1", "split-2", "split-3").forEach { compose.onNodeWithTag(it).assertExists() }
        compose.snapshot("analysis-imported-fit-laps")
    }

    @Test
    fun `importing the same files again adds nothing and says so`() {
        pickedFiles = listOf(
            file(TcxSamples.BARE, TcxSamples.bytes(TcxSamples.BARE)),
            file("ride.fit", FitSamples.bare()),
        )
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        chooseFiles()
        waitForText("2 activities imported.")
        compose.onNodeWithTag("import-dismiss").performClick()
        compose.onNodeWithTag("import-notice").assertDoesNotExist()

        chooseFiles()
        waitForText("These 2 activities are already on your phone.")
        compose.snapshot("activities-import-already")
        assertEquals(2, runBlocking { repository.sessionIds() }.size)
    }

    @Test
    fun `choosing a folder imports the activity files in it`() {
        folderFiles += FolderFile(file("2026-04-12.tcx", TcxSamples.bytes(TcxSamples.WITH_HR_CADENCE_LAPS)), "2026-04-12.tcx")
        folderFiles += FolderFile(file("2026-05-09.fit", FitSamples.bare()), "2026-05-09.fit")
        folderFiles += FolderFile(file("readme.txt", "hello".encodeToByteArray()), "readme.txt")
        pickedFolder = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AExport")
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("import").performClick()
        compose.onNodeWithTag("import-folder").performClick()
        waitForText("2 activities imported.")
        assertEquals(2, runBlocking { repository.sessionIds() }.size)
    }

    @Test
    fun `a file that is none of the formats is refused in plain words`() {
        pickedFiles = listOf(file("notes.txt", "shopping list".encodeToByteArray()))
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        chooseFiles()
        waitForText("This file is not a GPX, TCX or FIT file, nor a backup or raw-records export of this app.")
        compose.snapshot("activities-import-not-activity-file")
        assertEquals(0, runBlocking { repository.sessionIds() }.size)
    }

    @Test
    fun `a running batch shows how far it got`() {
        val state = ActivitiesUiState(
            isSample = false,
            today = LocalDate.of(2015, 11, 15),
            sports = emptyList(),
            filter = ActivityFilter(),
            summary = PeriodSummary.of(emptyList()),
            groups = emptyList(),
            totalCount = 0,
            import = ImportState.Importing(done = 4, total = 12),
        )
        compose.setContent {
            Fit100CompanionTheme {
                ActivitiesContent(state, onOpenSession = {}, onOpenSettings = {}, onToggleSport = {}, onAllSports = {}, onDates = {}, onReset = {})
            }
        }
        compose.onNodeWithText("Importing file 5 of 12…").assertIsDisplayed()
        compose.onNodeWithTag("import-progress").assertIsDisplayed()
        compose.onNodeWithTag("import-dismiss").assertDoesNotExist()
        compose.snapshot("activities-import-progress")
    }

    @Test
    fun `a summary with failures only is shown as a problem`() {
        val container = testContainer(imports = app.fit100companion.FakeImport(ImportSummary(files = 3, unreadable = 2, noRecording = 1)))
        pickedFiles = listOf(Uri.parse("content://x/1"), Uri.parse("content://x/2"), Uri.parse("content://x/3"))
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                Fit100CompanionTheme { CompanionApp(container) }
            }
        }
        compose.onNodeWithTag("tab-activities").performClick()
        chooseFiles()
        waitForText("2 files could not be read.")
        compose.onNodeWithText("1 file holds no recorded activity. 2 files could not be read.").assertIsDisplayed()
    }
}
