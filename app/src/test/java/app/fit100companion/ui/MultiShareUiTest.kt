package app.fit100companion.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeWatchSource
import app.fit100companion.forgetFileProviderRoots
import app.fit100companion.meditation.InMemoryMeditationStore
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SampleSessions
import app.fit100companion.snapshot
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

/** The user picks several activities in the list and sends them, one file each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MultiShareUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val run = SampleSessions.outdoorRun()

    /** A second record of the same minute and sport: its file would have the same name. */
    private val twin = run.copy(id = "twin")
    private val treadmill = SampleSessions.treadmillRun()
    private val sitId = MeditationSession.idFor(SampleSessions.START_EPOCH * 1000 - 3_600_000)
    private val application get() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() = forgetFileProviderRoots()

    private fun launch(dark: Boolean = false) {
        val meditations = InMemoryMeditationStore()
        val start = SampleSessions.START_EPOCH * 1000 - 3_600_000
        meditations.add(MeditationSession(sitId, start, 3600, start + 600_000, 10, 600, null, 600, 0, true))
        val container = testContainer(sampleMode = false, watch = FakeWatchSource(listOf(run, twin, treadmill)), meditations = meditations)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
        compose.onNodeWithTag("tab-activities").performClick()
        waitForTag("activity-${run.id}")
    }

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(id: String) {
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-$id"))
        compose.onNodeWithTag("activity-$id").performClick()
    }

    private fun share(format: String) {
        compose.onNodeWithTag("selection-share").performClick()
        waitForTag("export-sheet")
        compose.onNodeWithTag("export-$format").performClick()
    }

    private fun shareAllAtOnce(format: String) {
        share(format)
        compose.onNodeWithTag("share-all").performClick()
    }

    /** The share intent inside the chooser, once the files are written. */
    private fun sent(): Intent {
        var chooser: Intent? = null
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            chooser = chooser ?: shadowOf(application).nextStartedActivity
            chooser != null
        }
        assertEquals(Intent.ACTION_CHOOSER, chooser!!.action)
        @Suppress("DEPRECATION")
        return chooser!!.getParcelableExtra(Intent.EXTRA_INTENT)!!
    }

    private fun exported() = File(application.cacheDir, "exports").list()!!.sorted()

    @Test
    fun `picking shows the count, clears, and leaves`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        compose.onNodeWithText("0 selected").assertIsDisplayed()
        compose.onNodeWithTag("selection-share").assertIsNotEnabled()
        tap(run.id)
        tap(twin.id)
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithTag("activity-${run.id}").assertIsOn()
        compose.snapshot("select-two")
        tap(run.id)
        compose.onNodeWithTag("activity-${run.id}").assertIsOff()
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithTag("selection-clear").performClick()
        compose.onNodeWithText("0 selected").assertIsDisplayed()
        compose.onNodeWithTag("selection-leave").performClick()
        compose.onNodeWithTag("selection-bar").assertDoesNotExist()
        compose.onNodeWithTag("select").assertIsDisplayed()
    }

    @Test
    fun `a long press keeps its actions and offers Select`() {
        launch()
        compose.onNodeWithTag("activity-${run.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("action-rename").assertIsDisplayed()
        compose.onNodeWithTag("action-delete").assertIsDisplayed()
        compose.snapshotScreen("select-actions-sheet")
        compose.onNodeWithTag("action-select").performClick()
        compose.onNodeWithText("1 selected").assertIsDisplayed()
        compose.onNodeWithTag("activity-${run.id}").assertIsOn()
    }

    @Test
    fun `several go out as one file each, with distinct names, read access and clip data`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        tap(run.id)
        tap(twin.id)
        shareAllAtOnce("FIT")
        val send = sent()
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals("application/vnd.ant.fit", send.type)
        @Suppress("DEPRECATION")
        val uris = send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals(2, uris.distinct().size)
        assertEquals(uris, (0 until send.clipData!!.itemCount).map { send.clipData!!.getItemAt(it).uri })
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val names = exported()
        assertEquals(2, names.size, "$names")
        assertTrue(names.all { it.endsWith(".fit") } && names.any { it.endsWith("-2.fit") }, "$names")
        compose.onNodeWithText("2 selected").assertIsDisplayed()
    }

    @Test
    fun `one picked activity goes out as the single share`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        tap(run.id)
        share("GPX")
        val send = sent()
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("application/gpx+xml", send.type)
        assertNotNull(send.clipData)
        assertEquals(1, exported().size)
    }

    @Test
    fun `one without a route offers no GPX`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        tap(treadmill.id)
        compose.onNodeWithTag("selection-share").performClick()
        waitForTag("export-sheet")
        compose.onNodeWithTag("export-GPX").assertDoesNotExist()
    }

    @Test
    fun `what a format cannot hold is named, and the rest goes out only when asked`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        tap(run.id)
        tap(treadmill.id)
        tap(sitId)
        shareAllAtOnce("GPX")
        waitForTag("share-unavailable")
        compose.onNodeWithText("2 activities have no .gpx file").assertIsDisplayed()
        compose.onNodeWithText("no route, which GPX needs", substring = true).assertIsDisplayed()
        compose.onNodeWithText("meditations are not exported", substring = true).assertIsDisplayed()
        compose.snapshotScreen("select-unavailable")
        assertNull(shadowOf(application).nextStartedActivity, "nothing is sent without the user's yes")
        compose.onNodeWithTag("share-rest").performClick()
        assertEquals(Intent.ACTION_SEND, sent().action)
    }

    @Test
    fun `when none can be written, the dialog only says so`() {
        launch()
        compose.onNodeWithTag("select").performClick()
        tap(sitId)
        share("FIT")
        waitForTag("share-unavailable")
        compose.onNodeWithTag("share-rest").assertDoesNotExist()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithTag("share-unavailable").assertDoesNotExist()
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    fun `picking in the dark theme`() {
        launch(dark = true)
        compose.onNodeWithTag("select").performClick()
        tap(run.id)
        compose.snapshot("select-dark")
    }
}
