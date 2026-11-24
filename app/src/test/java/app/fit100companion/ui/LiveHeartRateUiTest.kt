package app.fit100companion.ui

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.FakeWatchController
import app.fit100companion.TestClock
import app.fit100companion.data.PairedWatch
import app.fit100companion.heartrate.FakeHeartRateLink
import app.fit100companion.heartrate.HeartRateProblem
import app.fit100companion.heartrate.InMemoryHeartRateRecordings
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.heartrate.LiveRecording
import app.fit100companion.heartrate.LiveStatus
import app.fit100companion.heartrate.RecordingResult
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.protocol.link.ConnectStep
import app.fit100companion.snapshot
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState
import app.fit100companion.testContainer
import app.fit100companion.ui.heartrate.HeartRateRecordingContent
import app.fit100companion.ui.heartrate.HeartRateRecordingViewModel
import app.fit100companion.ui.heartrate.LiveHeartRateContent
import app.fit100companion.ui.theme.Fit100CompanionTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class LiveHeartRateUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M")
    private val link = FakeHeartRateLink()
    private val recordings = InMemoryHeartRateRecordings()
    private val now = TestClock.millis()

    private fun launch(state: WatchUiState = WatchUiState(paired), sampleMode: Boolean = false): FakeWatchController {
        val controller = FakeWatchController(state)
        val container = testContainer(sampleMode, controller = controller, heartRateLink = link, heartRateRecordings = recordings)
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
        return controller
    }

    private fun openFromProfile(snapshot: String? = null) {
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("profile-live-hr"))
        snapshot?.let(compose::snapshot)
        compose.onNodeWithTag("profile-live-hr").performClick()
        compose.onNodeWithTag("live-hr").assertIsDisplayed()
    }

    private fun send(bpm: Int) {
        link.send(bpm)
        compose.waitForIdle()
    }

    @Test
    fun `Profile opens the live heart rate, which shows each reading as it arrives`() {
        launch()
        openFromProfile(snapshot = "live-hr-entry-profile")
        assertTrue(link.connected, "the screen connects when it is shown")
        compose.onNodeWithTag("live-hr-status").assert(hasText("Connected, waiting for the heart rate…"))
        compose.onNodeWithTag("live-hr-bpm").assert(hasContentDescription("No heart rate right now"))
        compose.onNodeWithTag("live-hr-start").assertIsNotEnabled()

        send(72)
        compose.onNodeWithTag("live-hr-status").assert(hasText("Live from FIT100 M"))
        compose.onNodeWithTag("live-hr-bpm").assert(hasContentDescription("72 beats per minute"))
        compose.onNodeWithTag("live-hr-trend").assertIsDisplayed()
        send(131)
        compose.onNodeWithTag("live-hr-bpm").assert(hasContentDescription("131 beats per minute"))

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("profile").assertIsDisplayed()
        assertFalse(link.connected, "leaving the screen closes the connection")
    }

    @Test
    fun `a recording is saved with its summary and can be opened and deleted`() {
        launch()
        openFromProfile()
        send(70)
        compose.onNodeWithTag("live-hr-start").assertIsEnabled().performClick()
        compose.onNodeWithText("Waiting for the first reading…").assertIsDisplayed()
        listOf(80, 90, 100).forEach(::send)
        compose.onNodeWithTag("live-hr-elapsed").assertIsDisplayed()
        compose.onNodeWithText("90 bpm").assertIsDisplayed()
        compose.onNodeWithTag("live-hr-stop").performClick()

        compose.onNodeWithText("Recording saved").assertIsDisplayed()
        val saved = runBlocking { recordings.recordings().first() }.single()
        assertEquals(HeartRateSummary(now, now, minBpm = 80, maxBpm = 100, averageBpm = 90, sampleCount = 3), saved.summary)

        compose.onNodeWithTag("live-hr").performScrollToNode(hasTestTag("live-hr-recording-${saved.id}"))
        compose.onNodeWithTag("live-hr-recording-${saved.id}").performClick()
        compose.onNodeWithTag("live-hr-recording").assertIsDisplayed()
        compose.onNodeWithText("3 readings", substring = true).assertIsDisplayed()
        assertFalse(link.connected, "a saved recording is read from the phone, not the watch")

        compose.onNodeWithTag("live-hr-delete").performClick()
        compose.onNodeWithTag("live-hr-delete-confirm").performClick()
        compose.onNodeWithTag("live-hr").assertIsDisplayed()
        compose.onNodeWithTag("live-hr").performScrollToNode(hasTestTag("live-hr-recordings-empty"))
        assertTrue(runBlocking { recordings.recordings().first() }.isEmpty())
        assertTrue(link.connected, "back on the live screen, it connects again")
    }

    @Test
    fun `leaving the screen while recording saves the recording`() {
        launch()
        openFromProfile()
        send(70)
        compose.onNodeWithTag("live-hr-start").performClick()
        send(75)
        send(85)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        assertFalse(link.connected)
        assertEquals(listOf(2), runBlocking { recordings.recordings().first() }.map { it.summary.sampleCount })
    }

    @Test
    fun `while a sync runs the live heart rate waits and does not connect`() {
        val controller = launch(WatchUiState(paired, phase = WatchPhase.Connecting(ConnectStep.CONNECTING)))
        openFromProfile()
        compose.onNodeWithTag("live-hr-status").assert(hasText("Waiting for the sync to finish…"))
        compose.onNodeWithTag("live-hr-hint").assertIsDisplayed()
        assertEquals(0, link.opens)

        controller.state.value = controller.state.value.copy(phase = WatchPhase.Idle)
        compose.waitForIdle()
        assertTrue(link.connected, "connects once the sync has ended")
    }

    @Test
    fun `a watch the app may not reach asks for the permission`() {
        link.failNext += HeartRateProblem.NO_PERMISSION
        launch()
        openFromProfile()
        compose.onNodeWithTag("live-hr-status").assert(hasText("Bluetooth access needed"))
        compose.onNodeWithTag("live-hr-action").assert(hasText("Allow"))
    }

    @Test
    fun `Home's health section opens the live heart rate once a watch is paired`() {
        launch(sampleMode = true)
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-hr"))
        compose.snapshot("live-hr-entry-home")
        compose.onNodeWithText("Live heart rate").performClick()
        compose.onNodeWithTag("live-hr").assertIsDisplayed()
    }

    @Test
    fun `without a paired watch neither Home nor Profile offers the live heart rate`() {
        launch(WatchUiState(), sampleMode = true)
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-hr"))
        compose.onNodeWithText("Live heart rate").assertDoesNotExist()
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile-live-hr").assertDoesNotExist()
    }

    // Snapshots of each state, for visual review under build/snapshots.

    /** A workout's heart rate: a slow rise with a ripple, one reading a second. */
    private fun workout(from: Long, seconds: Int, base: Int = 120): List<HeartRateSample> = (0 until seconds).map { s ->
        val bpm = base + 25 * s / seconds.coerceAtLeast(1) + 6 * sin(2 * PI * s / 40)
        HeartRateSample(from + s * 1_000L, bpm.roundToInt())
    }

    private fun content(state: LiveHeartRateState, saved: List<HeartRateRecording>? = emptyList(), dark: Boolean = false) {
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { LiveHeartRateContent(state, saved, "FIT100 M", TestClock) } }
    }

    private val savedRecordings = listOf(
        HeartRateRecording(2, HeartRateSummary(now - 26 * 3_600_000L, now - 26 * 3_600_000L + 41 * 60_000L + 12_000, 92, 171, 138, 2_470)),
        HeartRateRecording(1, HeartRateSummary(now - 50 * 3_600_000L, now - 50 * 3_600_000L + 25 * 60_000L + 30_000, 88, 162, 131, 1_528)),
    )

    @Test
    fun `snapshot while recording`() {
        val trend = workout(now - 119_000, 120)
        val recordingStart = now - 754_000
        content(
            LiveHeartRateState(
                status = LiveStatus.Live,
                bpm = trend.last().bpm,
                trend = trend,
                recording = LiveRecording(recordingStart, 754_000, HeartRateSummary(recordingStart, now, 96, 151, 128, 752)),
            ),
            savedRecordings,
        )
        compose.onNodeWithTag("live-hr-elapsed").assert(hasText("12:34"))
        compose.snapshot("live-hr-recording-light")
    }

    @Test
    fun `snapshot while recording, dark`() {
        val trend = workout(now - 119_000, 120)
        content(
            LiveHeartRateState(status = LiveStatus.Live, bpm = trend.last().bpm, trend = trend, recording = LiveRecording(now - 60_000, 60_000, null)),
            savedRecordings,
            dark = true,
        )
        compose.snapshot("live-hr-recording-dark")
    }

    @Test
    fun `snapshot without a signal asks for the broadcast`() {
        content(LiveHeartRateState(status = LiveStatus.NoSignal, trend = workout(now - 70_000, 50, base = 80), atEpochMillis = now))
        compose.onNodeWithText("Herzfrequenzübertragung", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("live-hr-action").assertDoesNotExist()
        compose.snapshot("live-hr-no-signal")
    }

    @Test
    fun `snapshot of a watch not reached offers to try again`() {
        content(LiveHeartRateState(status = LiveStatus.Failed(HeartRateProblem.NOT_REACHED)), saved = null)
        compose.onNodeWithTag("live-hr-action").assert(hasText("Try again"))
        compose.snapshot("live-hr-not-reached")
    }

    @Test
    fun `snapshot after a recording was saved`() {
        val summary = HeartRateSummary(now - 41 * 60_000L - 12_000, now, 92, 171, 138, 2_470)
        content(
            LiveHeartRateState(status = LiveStatus.Live, bpm = 104, trend = workout(now - 119_000, 120, base = 95), lastResult = RecordingResult.Saved(summary)),
            listOf(HeartRateRecording(3, summary)) + savedRecordings,
        )
        compose.onNodeWithText("41:12").assertIsDisplayed()
        compose.snapshot("live-hr-saved")
    }

    @Test
    fun `snapshot of a saved recording`() {
        val start = now - 30 * 60_000L
        // Twenty minutes, a minute without readings, then nine more.
        val samples = workout(start + 1_000, 1_200) + workout(start + 1_261_000, 540, base = 140)
        val summary = HeartRateSummary.of(start, now, samples)!!
        compose.setContent {
            Fit100CompanionTheme { HeartRateRecordingContent(HeartRateRecordingViewModel.UiState.Loaded(HeartRateRecording(7, summary), samples), TestClock) }
        }
        compose.onNodeWithText("1,740 readings", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("live-hr-recording-chart").assertIsDisplayed()
        compose.snapshot("live-hr-saved-recording")
    }
}
