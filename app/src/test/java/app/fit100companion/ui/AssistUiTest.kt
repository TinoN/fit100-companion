package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.fit100companion.FakeWatchController
import app.fit100companion.TestClock
import app.fit100companion.assist.AssistAttempt
import app.fit100companion.assist.AssistRecord
import app.fit100companion.assist.AssistSourceLookup
import app.fit100companion.assist.AssistSuccess
import app.fit100companion.assist.SdkLookup
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.sync.WatchInfo
import app.fit100companion.snapshot
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The GPS assist card on Profile: its status and dates, the update by hand only, and the source note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AssistUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val info = WatchInfo("1.2.3", 83, ByteArray(18))
    private val now = TestClock.millis()
    private val hour = 3_600_000L

    private val address = "https://assist.example.org/AbC123/"

    private fun launch(
        record: AssistRecord,
        phase: WatchPhase = WatchPhase.Idle,
        dark: Boolean = false,
        settings: InMemorySettings = InMemorySettings(sampleMode = false, assistBaseUrl = address),
        lookup: AssistSourceLookup = AssistSourceLookup { SdkLookup.Unreachable },
    ): FakeWatchController {
        val controller = FakeWatchController(WatchUiState(paired = paired, info = info, phase = phase))
        controller.assist.value = record
        val container = testContainer(sampleMode = false, controller = controller, settings = settings, assistSourceLookup = lookup)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("assist-source"))
        return controller
    }

    @Test
    fun `never sent - the first update by hand asks first, and the source is always named`() {
        val controller = launch(AssistRecord())
        compose.onNodeWithTag("assist-status").assertTextContains("Not sent to your watch yet", substring = true)
        compose.onNodeWithTag("assist-source").assertTextContains("not an official free source", substring = true)
        compose.onNodeWithTag("assist-source").assertTextContains("may change or stop working", substring = true)
        compose.snapshot("assist-never")
        compose.onNodeWithTag("assist-update").assertIsEnabled().performClick()
        compose.onNodeWithTag("assist-confirm").assertIsDisplayed()
        compose.snapshot("assist-confirm")
        compose.onNodeWithTag("assist-confirm").performClick()
        assertEquals(listOf("assist update"), controller.actions)
    }

    @Test
    fun `current - valid until, last updated, and at most one update a day`() {
        val record = AssistRecord(
            lastSuccess = AssistSuccess(now - 2 * hour, now - 3 * hour, idleGpsState = 0),
            lastAttempt = AssistAttempt(now - 2 * hour, manual = true, outcome = AssistAttempt.SUCCESS, piecesSent = 289, piecesTotal = 289),
        )
        val controller = launch(record)
        compose.onNodeWithTag("assist-status").assertTextContains("Current on your watch until", substring = true)
        compose.onNodeWithTag("assist-update").assertIsNotEnabled()
        compose.onNodeWithTag("assist-share").assertIsDisplayed()
        compose.onNodeWithTag("assist-manual").assertTextContains("After a sync, the app also sends fresh data", substring = true)
        compose.onNodeWithTag("toggle-assist-auto").assertDoesNotExist()
        compose.snapshot("assist-current")
        assertEquals(emptyList(), controller.actions)
    }

    @Test
    fun `an update in progress shows its pieces`() {
        launch(AssistRecord(lastAttempt = AssistAttempt(now, manual = true, outcome = AssistAttempt.STARTED)), phase = WatchPhase.UpdatingAssist(120, 289))
        compose.onNodeWithTag("assist-progress").assertTextContains("120 of 289", substring = true)
        compose.onNodeWithTag("assist-attempt").assertDoesNotExist()
        compose.onNodeWithTag("assist-update").assertIsNotEnabled()
        compose.snapshot("assist-sending")
    }

    @Test
    fun `an unfinished update and expired data are said in plain words`() {
        val record = AssistRecord(
            lastSuccess = AssistSuccess(now - 80 * hour, now - 80 * hour, idleGpsState = 0),
            lastAttempt = AssistAttempt(now - hour, manual = false, outcome = "GPS_IN_USE"),
        )
        launch(record, dark = true)
        compose.onNodeWithTag("assist-status").assertTextContains("Ran out on", substring = true)
        compose.onNodeWithTag("assist-attempt").assertTextContains("GPS was in use", substring = true)
        compose.onNodeWithTag("assist-update").assertIsEnabled()
        compose.snapshot("assist-expired-dark")
    }

    @Test
    fun `a watch that was not reachable is said plainly, and trying again starts at once`() {
        val record = AssistRecord(lastAttempt = AssistAttempt(now - hour, manual = true, outcome = AssistAttempt.UNREACHABLE, detail = "CONNECTING: timed out"))
        val controller = launch(record)
        compose.onNodeWithTag("assist-attempt").assertTextContains("could not start: watch not reachable", substring = true)
        compose.onNodeWithTag("assist-attempt").assertTextContains("Is it connected to another device, or out of range? Please try again.", substring = true)
        compose.onNodeWithTag("assist-update").assertTextContains("Try again").assertIsEnabled()
        compose.snapshot("assist-unreachable")
        compose.onNodeWithTag("assist-update").performClick()
        compose.onNodeWithTag("assist-confirm").assertDoesNotExist()
        assertEquals(listOf("assist update"), controller.actions)
    }

    private fun scrollTo(tag: String) {
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun `without a download address the card asks for one instead of offering an update`() {
        val settings = InMemorySettings(sampleMode = false)
        val controller = launch(AssistRecord(), settings = settings)
        scrollTo("assist-source-missing")
        compose.onNodeWithTag("assist-source-missing").assertTextContains("needs a data source first", substring = true)
        compose.onNodeWithTag("assist-update").assertDoesNotExist()
        compose.onNodeWithTag("assist-source-fetch").assertIsEnabled()
        compose.onNodeWithTag("assist-source-manual").assertIsEnabled()
        compose.onNodeWithTag("assist-source-message").assertDoesNotExist()
        compose.snapshot("assist-no-source")
        assertNull(settings.assistBaseUrl.value)
        assertEquals(emptyList(), controller.actions)
    }

    @Test
    fun `one tap reads the address from IDO's SDK, saves it, and the update is offered`() {
        val settings = InMemorySettings(sampleMode = false)
        launch(AssistRecord(), settings = settings, lookup = { SdkLookup.Found(address) })
        scrollTo("assist-source-fetch")
        compose.onNodeWithTag("assist-source-fetch").performClick()
        compose.waitForIdle()
        assertEquals(address, settings.assistBaseUrl.value)
        compose.onNodeWithTag("assist-source-missing").assertDoesNotExist()
        scrollTo("assist-source-set")
        compose.onNodeWithTag("assist-source-set").assertTextContains("Data source set", substring = true)
        compose.onNodeWithText(address, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("assist-source-message").assertTextContains("read from IDO's SDK and saved", substring = true)
        compose.onNodeWithTag("assist-update").assertIsEnabled()
        compose.snapshot("assist-source-saved")
    }

    @Test
    fun `each failure to read IDO's SDK is said plainly and changes nothing`() {
        val cases = listOf(
            SdkLookup.Unreachable to "GitHub could not be reached",
            SdkLookup.HttpStatus(404) to "GitHub answered with HTTP 404",
            SdkLookup.UnexpectedContent to "no longer contains the expected download address",
        )
        var next = cases.first().first
        val settings = InMemorySettings(sampleMode = false)
        launch(AssistRecord(), settings = settings, lookup = { next })
        for ((result, text) in cases) {
            next = result
            scrollTo("assist-source-fetch")
            compose.onNodeWithTag("assist-source-fetch").performClick()
            compose.waitForIdle()
            scrollTo("assist-source-message")
            compose.onNodeWithTag("assist-source-message").assertTextContains(text, substring = true)
            compose.onNodeWithTag("assist-source-message").assertTextContains("nter the address by hand", substring = true)
            assertNull(settings.assistBaseUrl.value)
        }
        compose.snapshot("assist-source-unexpected")
    }

    @Test
    fun `a failed lookup keeps the address already set`() {
        val settings = InMemorySettings(sampleMode = false, assistBaseUrl = address)
        launch(AssistRecord(), settings = settings, lookup = { SdkLookup.UnexpectedContent })
        scrollTo("assist-source-fetch")
        compose.onNodeWithTag("assist-source-fetch").performClick()
        compose.waitForIdle()
        scrollTo("assist-source-message")
        compose.onNodeWithTag("assist-source-message").assertTextContains("The saved address stays in use", substring = true)
        assertEquals(address, settings.assistBaseUrl.value)
        compose.snapshot("assist-source-change-failed")
    }

    @Test
    fun `an address entered by hand is checked before it is saved`() {
        val settings = InMemorySettings(sampleMode = false)
        launch(AssistRecord(), settings = settings)
        scrollTo("assist-source-manual")
        compose.onNodeWithTag("assist-source-manual").performClick()
        scrollTo("assist-source-field")
        compose.onNodeWithTag("assist-source-field").performTextInput("assist.example.org/files")
        scrollTo("assist-source-save")
        compose.onNodeWithTag("assist-source-save").performClick()
        scrollTo("assist-source-message")
        compose.onNodeWithTag("assist-source-message").assertTextContains("not a usable download address", substring = true)
        assertNull(settings.assistBaseUrl.value)
        compose.snapshot("assist-source-invalid")
        compose.onNodeWithTag("assist-source-field").performTextClearance()
        compose.onNodeWithTag("assist-source-field").performTextInput("http://assist.example.org/files/")
        compose.onNodeWithTag("assist-source-save").performClick()
        compose.waitForIdle()
        assertEquals("https://assist.example.org/files/", settings.assistBaseUrl.value)
        scrollTo("assist-source-set")
        compose.onNodeWithTag("assist-source-message").assertTextContains("Address saved", substring = true)
        compose.onNodeWithTag("assist-source-field").assertDoesNotExist()
        compose.onNodeWithText("assist.example.org", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the address set is never shown, and the field to enter one starts empty`() {
        launch(AssistRecord())
        scrollTo("assist-source-set")
        compose.onNodeWithTag("assist-source-set").assertTextContains("✓ Data source set")
        compose.onNodeWithTag("assist-source-fetch").assertIsEnabled()
        compose.onNodeWithTag("assist-source-field").assertDoesNotExist()
        compose.onNodeWithText(address, substring = true).assertDoesNotExist()
        compose.onNodeWithTag("assist-source").assertTextContains("open-source SDK on GitHub", substring = true)
        compose.snapshot("assist-source-set")
        scrollTo("assist-source-manual")
        compose.onNodeWithTag("assist-source-manual").performClick()
        scrollTo("assist-source-field")
        compose.onNodeWithTag("assist-source-field").assertTextEquals("Download address", "")
        compose.onNodeWithTag("assist-source-save").assertIsNotEnabled()
        compose.onNodeWithText(address, substring = true).assertDoesNotExist()
        compose.snapshot("assist-source-manual-empty")
    }
}
