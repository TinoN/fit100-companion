package app.fit100companion.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Looper
import android.service.chooser.ChooserResult
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeWatchSource
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.ShareExport
import app.fit100companion.export.ShareRun
import app.fit100companion.export.ShareRunStore
import app.fit100companion.forgetFileProviderRoots
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.toOverview
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The user sends several activities one file at a time, to an app that takes only one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class OneByOneShareUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val run = SampleSessions.outdoorRun().copy(title = "Morning run")
    private val twin = run.copy(id = "twin", title = "Twin run")
    private val treadmill = SampleSessions.treadmillRun()
    private val signal = ComponentName("org.example.messenger", "org.example.messenger.ShareActivity")
    private val application get() = ApplicationProvider.getApplicationContext<Application>()
    private val store get() = ShareRunStore(application)

    @Before
    fun setUp() = forgetFileProviderRoots()

    private fun launch(dark: Boolean = false) {
        val container = testContainer(sampleMode = false, watch = FakeWatchSource(listOf(run, twin, treadmill)))
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun click(tag: String) {
        waitForTag(tag)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    /** Picks all three activities and sends them one by one as FIT. */
    private fun startRun() {
        click("tab-activities")
        waitForTag("activity-${run.id}")
        click("select")
        listOf(run, twin, treadmill).forEach {
            compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-${it.id}"))
            compose.onNodeWithTag("activity-${it.id}").performClick()
        }
        click("selection-share")
        click("export-FIT")
        click("share-one-by-one")
    }

    private fun started(): Intent {
        var intent: Intent? = null
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            intent = intent ?: shadowOf(application).nextStartedActivity
            intent != null
        }
        return intent!!
    }

    private fun nothingStarted() {
        compose.waitForIdle()
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Suppress("DEPRECATION")
    private fun name(send: Intent) = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!.lastPathSegment!!

    /** The file name in a chooser, and the chooser's callback. */
    @Suppress("DEPRECATION")
    private fun chooser(intent: Intent): Pair<String, IntentSender> {
        assertEquals(Intent.ACTION_CHOOSER, intent.action)
        val send = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        // Android 15 names the callback differently; createChooser picks the one the phone knows.
        val sender = intent.getParcelableExtra<IntentSender>(Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER)
            ?: intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER)
        return name(send) to sender!!
    }

    /** What the system does once the user picked [app] in the share sheet. */
    private fun pick(sender: IntentSender, app: ComponentName) {
        sender.sendIntent(application, 0, Intent().putExtra(Intent.EXTRA_CHOSEN_COMPONENT, app), null, null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the choice is also understood in Android 15's form`() {
        launch()
        startRun()
        val (_, sender) = chooser(started())
        val result = ChooserResult::class.java
            .getDeclaredConstructor(Int::class.javaPrimitiveType, ComponentName::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT, signal, false)
        sender.sendIntent(application, 0, Intent().putExtra(Intent.EXTRA_CHOOSER_RESULT, result), null, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(signal, store.app)
    }

    private fun direct(intent: Intent): String {
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(signal, intent.component)
        assertEquals("application/vnd.ant.fit", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertNotNull(intent.clipData)
        return name(intent)
    }

    private fun runFiles() = ShareExport.runPath(application).list()?.sorted().orEmpty()

    private fun position(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()

    @Test
    fun `the files go in the list's order to the app picked for the first`() {
        launch()
        startRun()
        val (first, sender) = chooser(started())
        pick(sender, signal)
        assertEquals(signal, store.app)
        val names = store.run!!.items.map { it.fileName }
        assertEquals(3, names.toSet().size)
        assertEquals(names.sorted(), runFiles())
        assertEquals(names[0], first)
        position("2 of 3")
        compose.snapshotScreen("run-second")
        nothingStarted()

        click("run-next")
        assertEquals(names[1], direct(started()))
        position("3 of 3")
        click("run-next")
        assertEquals(names[2], direct(started()))
        compose.onNodeWithText("No more files to open", useUnmergedTree = true).assertIsDisplayed()
        compose.snapshotScreen("run-finished")

        click("run-done")
        compose.onNodeWithTag("share-run").assertDoesNotExist()
        assertNull(store.run)
        assertNull(store.app)
        assertEquals(3, runFiles().size, "the other app may still be reading")
        ShareExport.emptyFolder(application)
        assertEquals(0, runFiles().size, "cleaned with the next export")
    }

    @Test
    fun `a file can be opened again or skipped, and stop ends the run`() {
        launch()
        startRun()
        val (first, sender) = chooser(started())
        pick(sender, signal)
        click("run-again")
        assertEquals(first, direct(started()))
        position("2 of 3")
        click("run-skip")
        position("3 of 3")
        nothingStarted()
        click("run-next")
        assertEquals(store.run!!.items[2].fileName, direct(started()))
        click("run-done")
        nothingStarted()
    }

    @Test
    fun `stop leaves the rest unsent`() {
        launch()
        startRun()
        started()
        click("run-stop")
        compose.onNodeWithTag("share-run").assertDoesNotExist()
        assertNull(store.run)
        nothingStarted()
    }

    @Test
    fun `without a reported app, or when another one is wanted, the share sheet asks`() {
        launch()
        startRun()
        started()
        click("run-next")
        val (_, sender) = chooser(started())
        pick(sender, signal)
        click("run-other-app")
        compose.onNodeWithText("You will be asked which app to use.").assertIsDisplayed()
        nothingStarted()
        click("run-next")
        chooser(started())
    }

    @Test
    fun `an app that cannot be opened any more brings the share sheet back`() {
        val dir = ShareExport.runFolder(application)
        val file = File(dir, "a.fit").apply { writeText("x") }
        val open = ShareRun.of(ExportFormat.FIT, listOf(run.toOverview()), listOf(file))
        store.run = open
        listOf(ActivityNotFoundException(), SecurityException()).forEach { failure ->
            store.app = signal
            val started = mutableListOf<Intent>()
            val phone = object : ContextWrapper(application) {
                override fun startActivity(intent: Intent) {
                    if (intent.component == signal) throw failure
                    started += intent
                }
            }
            store.open(phone, open, 0, "Share")
            assertEquals("a.fit", chooser(started.single()).first)
            assertNull(store.app)
        }
    }

    @Test
    fun `a report for an ended run is ignored`() {
        launch()
        startRun()
        val (_, old) = chooser(started())
        click("run-stop")
        runCatching { pick(old, signal) }
        assertNull(store.app)
    }

    @Test
    fun `other exports leave an open run's files alone`() {
        launch()
        startRun()
        started()
        ShareExport.newFile(application, "other.gpx").writeText("x")
        ShareExport.emptyFolder(application)
        assertEquals(3, runFiles().size)
    }

    /** As after the phone ended the app while the other one was in front. */
    private fun leftOpen(context: Context, withFiles: Boolean) {
        val dir = ShareExport.runFolder(context)
        val files = listOf(run, twin).map { File(dir, "${it.id}.fit").apply { if (withFiles) writeText("x") } }
        ShareRunStore(context).run = ShareRun.of(ExportFormat.FIT, listOf(run, twin).map { it.toOverview() }, files).copy(next = 1, last = 0)
        ShareRunStore(context).app = signal
    }

    @Test
    fun `a recreated app shows where the run stands and opens nothing by itself`() {
        leftOpen(application, withFiles = true)
        launch(dark = true)
        waitForTag("share-run")
        position("2 of 2")
        position("Twin run")
        compose.snapshotScreen("run-restored-dark")
        nothingStarted()
        click("run-next")
        assertEquals("twin.fit", direct(started()))
    }

    @Test
    fun `when the files are gone, the run says so and starts again`() {
        leftOpen(application, withFiles = false)
        launch()
        waitForTag("share-run")
        compose.onNodeWithText("The files are no longer on this phone.").assertIsDisplayed()
        compose.snapshotScreen("run-gone")
        nothingStarted()
        click("run-start-again")
        chooser(started())
        assertEquals(2, runFiles().size)
        position("2 of 2")
    }

    @Test
    fun `how to share is asked after the format`() {
        launch()
        click("tab-activities")
        waitForTag("activity-${run.id}")
        click("select")
        compose.onNodeWithTag("activity-${run.id}").performClick()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-${twin.id}"))
        compose.onNodeWithTag("activity-${twin.id}").performClick()
        click("selection-share")
        click("export-FIT")
        waitForTag("share-way")
        compose.onNodeWithText("For apps like Signal that take only one file").assertIsDisplayed()
        compose.snapshotScreen("share-way")
        nothingStarted()
    }
}
