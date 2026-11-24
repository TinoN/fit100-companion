package app.fit100companion.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeImport
import app.fit100companion.FakeWatchSource
import app.fit100companion.forgetFileProviderRoots
import app.fit100companion.TestZone
import app.fit100companion.TestClock
import app.fit100companion.export.AutoBackup
import app.fit100companion.export.BackupFolder
import app.fit100companion.export.BackupPrefs
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.importer.ImportSummary
import app.fit100companion.meditation.InMemoryMeditationStore
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.TrainingSession
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Exporting everything from Profile: the portable export with its days, its daily-data choice and
 * its live count, and the full backup with its restore. Only the system's file pickers are stood in for.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DataExportUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    // 2015-11-14 07:30, and a yoga session the next morning.
    private val run = SampleSessions.outdoorRun()
    private val yoga = SampleSessions.yoga().let { it.copy(id = TrainingSession.idFor(it.startEpochSecond + 86_400), startEpochSecond = it.startEpochSecond + 86_400) }
    private val sitStart = LocalDateTime.of(2015, 11, 15, 7, 0).atZone(TestZone).toInstant().toEpochMilli()
    private val sit = MeditationSession(
        id = MeditationSession.idFor(sitStart),
        startEpochMillis = sitStart,
        utcOffsetSeconds = 3_600,
        endEpochMillis = sitStart + 30 * 60_000L,
        settleSeconds = 8,
        plannedMainSeconds = 1_800,
        mainSeconds = 1_800,
        completed = true,
    )
    private val store = InMemoryMeditationStore().apply { add(sit) }
    private val watch = FakeWatchSource(
        sessions = listOf(run, yoga),
        days = listOf(DailyActivity("2015-11-14", 8_412, 380, 6_100, 3_900, 15), DailyActivity("2015-11-15", 5_000, 200, 3_500, 1_800, 15)),
        healthDays = listOf(DailyHealth("2015-11-15", spo2 = DailySpo2(97, 94, 99))),
    )
    private val restored = ImportSummary(files = 1, added = listOf("session-1"), backups = 1, restoredMeditations = 1, restoredDays = 3)
    private var imports = FakeImport(restored)

    /** What each picker was asked for; the file the user saves into, and the backup the user picks. */
    private val pickerInputs = mutableListOf<Any?>()
    private val saved = File(context.cacheDir, "picked.zip")
    private val picked = Uri.parse("content://picked/backup.zip")

    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                pickerInputs += input
                when (contract) {
                    is ActivityResultContracts.CreateDocument -> dispatchResult(requestCode, Uri.fromFile(saved))
                    is ActivityResultContracts.OpenDocument -> dispatchResult(requestCode, picked)
                    is ActivityResultContracts.OpenDocumentTree -> dispatchResult(requestCode, Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups"))
                    else -> error("unexpected picker $contract")
                }
            }
        }
    }

    /** The automatic backup, into [backupDir] as the user's folder; null leaves it out. */
    private var backups: AutoBackup? = null
    private val backupDir = File(context.cacheDir, "auto-backups").apply { deleteRecursively(); mkdirs() }
    private var backupFails = false

    private fun autoBackup(prefs: BackupPrefs = BackupPrefs.InMemory()) = AutoBackup(
        prefs,
        open = {
            object : BackupFolder {
                override fun list(): List<String> = backupDir.list().orEmpty().toList()

                override suspend fun write(name: String, write: suspend (java.io.OutputStream) -> Unit) {
                    if (backupFails) throw java.io.IOException("the folder is no longer there")
                    File(backupDir, name).outputStream().use { write(it) }
                }

                override fun delete(name: String) = File(backupDir, name).delete()
            }
        },
        writeBackup = { out -> out.write("backup".toByteArray()) },
        clock = TestClock,
    ).also { backups = it }

    private fun launch() {
        val container = testContainer(sampleMode = false, watch = watch, imports = imports, meditations = store, backups = backups)
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                Fit100CompanionTheme { CompanionApp(container) }
            }
        }
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("export-all"))
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("export-count")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun entries(file: File): Map<String, ByteArray> = buildMap {
        ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes())
            }
        }
    }

    @Test
    fun `by default every day and trainings only, with the count next to the button`() {
        launch()
        compose.onNodeWithTag("export-days").assertTextContains("Nov 14, 2015 to Nov 15, 2015")
        compose.onNodeWithTag("export-include-daily").assertIsOff()
        compose.onNodeWithTag("export-count").assertTextContains("2 trainings · 1 meditation", substring = true).assertTextContains("4 files", substring = true)
        compose.snapshot("profile-export")

        compose.onNodeWithTag("export-include-daily").performClick()
        compose.onNodeWithTag("export-include-daily").assertIsOn()
        compose.onNodeWithTag("export-count").assertTextContains("+ 2 days", substring = true).assertTextContains("6 files", substring = true)
        compose.snapshot("profile-export-daily")
    }

    @Test
    fun `Save ZIP writes the trainings as FIT, the sits and the chosen daily data, with a README`() {
        launch()
        compose.onNodeWithTag("export-include-daily").performClick()
        compose.onNodeWithTag("export-save").performClick()
        waitForText("Saved fit100-companion-export-2015-11-14-to-2015-11-15.zip.")
        assertEquals(listOf<Any?>("fit100-companion-export-2015-11-14-to-2015-11-15.zip"), pickerInputs, "the picker suggests the file's name")
        assertEquals(
            setOf(
                "README.txt",
                "trainings/fit100-2015-11-14-0730-outdoor-running.fit",
                "trainings/fit100-2015-11-15-0730-yoga.fit",
                "meditation/meditations.csv",
                "tagesdaten/steps.csv",
                "tagesdaten/spo2.csv",
            ),
            entries(saved).keys,
        )
        compose.snapshot("profile-export-saved")
    }

    @Test
    fun `Share hands the export to the share sheet`() {
        forgetFileProviderRoots()
        launch()
        compose.onNodeWithTag("export-share").performClick()
        // Written off the main thread; the button is back once the file is handed over.
        compose.waitUntil(10_000) { File(context.cacheDir, "exports/fit100-companion-export-2015-11-14-to-2015-11-15.zip").length() > 0 }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("export-share").assertIsEnabled() }.isSuccess }
        compose.waitForIdle()
        val chooser = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("application/zip", send.type)
        assertEquals("fit100-companion-export-2015-11-14-to-2015-11-15.zip", send.getStringExtra(Intent.EXTRA_TITLE))
    }

    @Test
    fun `the full backup says what it holds, saves everything and restores through the import`() {
        launch()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("backup"))
        compose.onNodeWithTag("backup-count").assertTextContains("2 trainings · 1 meditation · 2 days of daily data")
        compose.snapshot("profile-backup")

        compose.onNodeWithTag("backup-save").performClick()
        waitForText("Saved fit100-companion-backup-2015-11-15.zip.")
        val backup = entries(saved)
        assertEquals(FullBackup.MANIFEST, backup.keys.first())
        assertTrue("sessions/${run.id}.json" in backup.keys)
        assertTrue("meditation/${sit.id}.json" in backup.keys)

        compose.onNodeWithTag("backup-restore").performClick()
        waitForText("Activity imported.")
        assertEquals(listOf(picked), imports.files, "the backup goes through the app's own import")
        compose.onNodeWithTag("backup-outcome").assertTextContains("1 meditation sit added.", substring = true).assertTextContains("Daily data for 3 days added.", substring = true)
        compose.onNodeWithTag("backup-outcome").assertIsDisplayed()
    }

    @Test
    fun `Restore reads a raw-records export back and says what it brought`() {
        imports = FakeImport(
            ImportSummary(
                files = 1,
                added = listOf("session-1", "session-2", "session-3"),
                rawRecordFiles = 1,
                restoredDays = 1,
                restoredNights = 1,
            ),
        )
        launch()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("backup"))
        compose.onNodeWithTag("backup-restore").performClick()
        waitForText("3 activities imported.")
        assertEquals(listOf(picked), imports.files, "the export goes through the app's own import")
        compose.onNodeWithTag("backup-outcome")
            .assertTextContains("Daily data for 1 day added.", substring = true)
            .assertTextContains("Sleep for 1 night added.", substring = true)
            .assertIsDisplayed()
        compose.snapshot("profile-backup-raw-restored")
    }

    @Test
    fun `Restore of a raw-records export the phone already holds says nothing was new`() {
        imports = FakeImport(ImportSummary(files = 1, existing = listOf("session-1"), rawRecordFiles = 1))
        launch()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("backup"))
        compose.onNodeWithTag("backup-restore").performClick()
        waitForText("Everything in this backup is already on your phone.")
    }

    @Test
    fun `the automatic backup asks for a folder once, backs up into it at once, and says when`() {
        autoBackup()
        launch()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("auto-backup-now"))
        compose.onNode(hasText("Choose a folder once", substring = true)).assertIsDisplayed()
        compose.snapshot("profile-auto-backup-none")

        compose.onNodeWithTag("auto-backup-now").performClick()
        waitForText("Last backup:")
        compose.onNodeWithTag("auto-backup-folder").assertTextContains("primary:Backups", substring = true)
        assertEquals(listOf(AutoBackup.fileName(java.time.LocalDate.now(TestClock))), backupDir.list()!!.toList())
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("auto-backup-now"))
        compose.snapshot("profile-auto-backup-done")
    }

    @Test
    fun `a backup that failed stays in plain sight until one works again`() {
        val prefs = BackupPrefs.InMemory()
        prefs.setFolder(BackupPrefs.StoredFolder("content://tree/primary%3ABackups", "Backups"))
        autoBackup(prefs)
        backupFails = true
        launch()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("auto-backup-now"))
        compose.onNodeWithTag("auto-backup-now").performClick()
        waitForText("The last backup did not work: the folder is no longer there.")
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("auto-backup-now"))
        compose.snapshot("profile-auto-backup-failed")

        backupFails = false
        compose.onNodeWithTag("auto-backup-now").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("auto-backup-failure")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("auto-backup-last").assertTextContains("Last backup:", substring = true)
    }
}
