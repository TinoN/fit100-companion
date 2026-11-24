package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeWatchController
import app.fit100companion.forgetFileProviderRoots
import app.fit100companion.TestClock
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.link.ConnectStep
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.WatchInfo
import app.fit100companion.snapshot
import app.fit100companion.sync.SyncOutcome
import app.fit100companion.sync.TypeStatus
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import app.fit100companion.ui.watch.logExcerpt
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class WatchUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val info = WatchInfo("1.2.3", 83, ByteArray(18))

    private fun launch(
        state: WatchUiState,
        sampleMode: Boolean = false,
        dark: Boolean = false,
        settings: InMemorySettings = InMemorySettings(sampleMode = sampleMode),
    ): FakeWatchController {
        val controller = FakeWatchController(state)
        val container = testContainer(sampleMode = sampleMode, controller = controller, settings = settings)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
        return controller
    }

    @Test
    fun `without a paired watch Home has no sync bar and Profile offers pairing`() {
        launch(WatchUiState(), sampleMode = true)
        compose.onNodeWithTag("goals").assertIsDisplayed()
        compose.onNodeWithTag("sync-bar").assertDoesNotExist()
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("watch-pair").assertIsDisplayed()
        compose.onNodeWithText("Pair your Fit100 M", substring = true).assertIsDisplayed()
        compose.snapshot("profile-unpaired")
    }

    @Test
    fun `a running sync shows its progress and can be stopped`() {
        val controller = launch(WatchUiState(paired, WatchPhase.Syncing(SyncDataType.TRAINING, 4, 7), info))
        compose.onNodeWithTag("sync-bar").assertIsDisplayed()
        compose.onNodeWithText("Syncing workouts (5 of 7)…").assertIsDisplayed()
        compose.snapshot("home-syncing")
        compose.onNodeWithTag("watch-stop").performClick()
        assertEquals(listOf("stop"), controller.actions)
    }

    @Test
    fun `the watch card shows the last result and the watch's details`() {
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), 2, 1), TestClock.millis()))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText("FIT100 M 0001").assertIsDisplayed()
        compose.onNodeWithText("Up to date: 2 workouts, 1 day").assertIsDisplayed()
        compose.onNodeWithText("Battery 83 % · Firmware 1.2.3").assertIsDisplayed()
        compose.onNodeWithTag("watch-security-note").assertIsDisplayed()
        compose.onNodeWithText("this watch does not secure its Bluetooth data", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This is due to the watch, not this app.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("can read its stored data at any time", substring = true).assertIsDisplayed()
        compose.onNodeWithText("live heart rate can be read only while the watch is measuring it", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("watch-sync").assertIsDisplayed()
        compose.onNodeWithTag("watch-fetch-all").assertDoesNotExist()
        compose.snapshot("profile-paired")
    }

    @Test
    fun `there is no history test to switch any more, every sync brings the earlier days`() {
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), 0, 2), TestClock.millis()), settings = InMemorySettings(sampleMode = false))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile-trial").assertDoesNotExist()
        compose.onNodeWithText("History test (experimental)").assertDoesNotExist()
    }

    @Test
    fun `the earlier days a sync fetches are shown in plain words and can be stopped`() {
        val controller = launch(WatchUiState(paired, WatchPhase.History(SyncDataType.STEPS, 3), info))
        compose.onNodeWithText("Earlier records: steps, 3 so far…").assertIsDisplayed()
        compose.snapshot("home-history")
        compose.onNodeWithTag("watch-stop").performClick()
        assertEquals(listOf("stop"), controller.actions)
    }

    @Test
    fun `a problem is explained in plain words, with each type and how it fared`() {
        val types = listOf(
            TypeStatus(SyncDataType.STEPS, TypeStatus.State.SYNCED),
            TypeStatus(SyncDataType.TRAINING, TypeStatus.State.EMPTY),
            TypeStatus(SyncDataType.GPS, TypeStatus.State.SYNCED),
            TypeStatus(SyncDataType.SLEEP, TypeStatus.State.FAILED, "timed out"),
            TypeStatus(SyncDataType.HEART_RATE, TypeStatus.State.NOT_REACHED, "could not reconnect"),
        )
        launch(WatchUiState(paired, WatchPhase.Idle, null, SyncOutcome(SyncOutcome.Kind.PARTIAL, TestClock.millis(), detail = "sleep: timed out", types = types)))
        compose.onNodeWithText("Not everything synced", substring = true).assertIsDisplayed()
        compose.snapshot("home-sync-partial")
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("watch-types").assertIsDisplayed()
        compose.onNodeWithText("Steps: synced").assertIsDisplayed()
        compose.onNodeWithText("Workouts: nothing new on the watch").assertIsDisplayed()
        compose.onNodeWithText("Sleep: did not sync").assertIsDisplayed()
        compose.onNodeWithText("Heart rate: not reached").assertIsDisplayed()
        compose.onNodeWithTag("watch-detail").assertIsDisplayed()
        compose.onNodeWithText("Details: sleep: timed out").assertIsDisplayed()
        compose.snapshot("profile-sync-partial")
    }

    @Test
    fun `the last sync's log can be read and shared`() {
        val controller = launch(WatchUiState(paired, WatchPhase.Idle, info, hasDiagnostics = true))
        controller.log = "Fit100 Companion sync log\nOutcome: partial\n\n10:00:00.000             > fetch sleep: frame id 0x0004 seq 5\n"
        compose.onNodeWithTag("tab-profile").performClick()
        compose.snapshot("profile-sync-log-button")
        compose.onNodeWithTag("watch-log").performClick()
        compose.onNodeWithText("What the app and the watch said", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("watch-log-text").assertIsDisplayed()
        compose.onNodeWithText("> fetch sleep", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("watch-log-share").assertIsEnabled()
        compose.snapshot("profile-sync-log")
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("watch-log-text").assertDoesNotExist()
    }

    @Test
    fun `the raw watch records can be shared, and the card says so when there are none yet`() {
        forgetFileProviderRoots()
        val controller = launch(WatchUiState(paired, WatchPhase.Idle, info, hasDiagnostics = true))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("watch-raw-share").assertIsDisplayed()
        compose.onNodeWithTag("watch-raw-share").performClick()
        compose.onNodeWithTag("watch-raw-none").assertIsDisplayed()
        compose.onNodeWithText("No raw watch records on this phone yet.").assertIsDisplayed()

        controller.rawRecords = "Fit100 Companion raw watch records\n\ntype=0x04 seq=3 kind=activity len=137 da ad da ad\n"
        compose.onNodeWithTag("watch-raw-share").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("watch-raw-none").assertDoesNotExist()
        val chooser = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("fit100-companion-raw-records.txt", send.getStringExtra(Intent.EXTRA_TITLE))
        compose.snapshot("profile-raw-records")
    }

    @Test
    fun `no log button before the first sync, and none while syncing`() {
        launch(WatchUiState(paired, WatchPhase.Syncing(SyncDataType.SLEEP, 3, 6, attempt = 2), info, hasDiagnostics = true))
        compose.onNodeWithText("Trying sleep again (4 of 6)…").assertIsDisplayed()
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("watch-log").assertDoesNotExist()
        compose.onNodeWithTag("watch-raw-share").assertDoesNotExist()
    }

    @Test
    fun `reconnecting is shown in plain words`() {
        launch(WatchUiState(paired, WatchPhase.Reconnecting, info))
        compose.onNodeWithText("The watch stopped answering. Reconnecting…").assertIsDisplayed()
    }

    @Test
    fun `the log view shows the header and the end of a long log`() {
        val log = (listOf("Header", "Outcome: partial", "") + List(1_000) { "line $it" }).joinToString("\n")
        val shown = logExcerpt(log, earlier = { "... $it earlier ..." }).lines()
        assertEquals(listOf("Header", "Outcome: partial", "", "... 700 earlier ...", ""), shown.take(5))
        assertEquals("line 999", shown.last())
        assertEquals(305, shown.size)
    }

    @Test
    fun `pairing step asks the user to confirm and forget is disabled while busy`() {
        launch(WatchUiState(paired, WatchPhase.Connecting(ConnectStep.PAIRING)))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText("Confirm the pairing request if your phone asks…").assertIsDisplayed()
        compose.onNodeWithTag("watch-forget").assertIsNotEnabled()
    }

    @Test
    fun `a sync says what it brought by count, the nights included`() {
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), sessions = 2, days = 3, nights = 2)))
        compose.onNodeWithText("Up to date: 2 workouts, 3 days, 2 nights").assertIsDisplayed()
        compose.snapshot("home-synced-backlog")
    }

    @Test
    fun `a sync that brought nothing new says so, and one that left records on the watch asks for another`() {
        val shown = launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis())))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText("Up to date. Nothing new on the watch.").assertIsDisplayed()
        shown.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), sessions = 1, days = 14, moreWaiting = true))
        compose.onNodeWithText("Got 1 workout, 14 days. More is waiting on the watch: sync again.").assertIsDisplayed()
        compose.snapshot("profile-more-waiting")
        shown.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), moreWaiting = true))
        compose.onNodeWithText("More is waiting on the watch: sync again.").assertIsDisplayed()
    }

    @Test
    fun `days another app collected first are named calmly on Home and in the watch card`() {
        val missed = listOf("2015-11-20", "2015-11-21", "2015-11-22")
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, TestClock.millis(), sessions = 1, days = 1, missedDays = missed)))
        val text = "Up to date: 1 workout, 1 day. The watch no longer had 3 days since the last sync. " +
            "Another app connected to it (such as Decathlon's) most likely collected them first, with any workouts."
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.snapshot("home-missed-days")
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.snapshot("profile-missed-days")
    }

    @Test
    fun `a sync the app was closed during is shown as cut off`() {
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.INTERRUPTED, TestClock.millis())))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText("The last sync was cut off when the app was closed. What arrived is saved: sync again.").assertIsDisplayed()
    }

    @Test
    fun `a type the watch did not answer is never reported as one it recorded none of`() {
        val types = listOf(
            TypeStatus(SyncDataType.STEPS, TypeStatus.State.SYNCED),
            TypeStatus(SyncDataType.SLEEP, TypeStatus.State.NO_ANSWER),
            TypeStatus(SyncDataType.SPO2, TypeStatus.State.EMPTY),
            TypeStatus(SyncDataType.HEART_RATE, TypeStatus.State.FAILED, "link lost"),
        )
        launch(WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.PARTIAL, TestClock.millis(), types = types, detail = "link lost")))
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithText("Sleep: the watch did not answer").assertIsDisplayed()
        compose.onNodeWithText("Blood oxygen: nothing new on the watch").assertIsDisplayed()
    }

    @Test
    fun `the daily sync is offered once a watch is paired, off until the user turns it on`() {
        val settings = InMemorySettings(sampleMode = false)
        launch(WatchUiState(paired, WatchPhase.Idle, info, lastSyncMillis = TestClock.millis()), settings = settings)
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("toggle-daily-sync"))
        compose.onNodeWithTag("toggle-daily-sync").assertIsDisplayed()
        compose.onNodeWithText("Sync every day").assertIsDisplayed()
        assertEquals(false, settings.dailySync.value)
        compose.snapshot("profile-daily-sync-off")

        compose.onNodeWithTag("toggle-daily-sync").performClick()
        assertEquals(true, settings.dailySync.value)
        compose.onNodeWithTag("toggle-daily-sync").performClick()
        assertEquals(false, settings.dailySync.value)
    }

    @Test
    fun `forgetting the watch asks first`() {
        val controller = launch(WatchUiState(paired, WatchPhase.Idle, info), dark = true)
        compose.onNodeWithTag("tab-profile").performClick()
        compose.snapshot("profile-paired-dark")
        compose.onNodeWithTag("watch-forget").performClick()
        compose.onNodeWithText("Forget this watch?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList(), controller.actions)
        compose.onNodeWithTag("watch-forget").performClick()
        compose.onNodeWithTag("watch-forget-confirm").performClick()
        assertEquals(listOf("forget"), controller.actions)
    }
}
