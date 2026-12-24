package app.fit100companion.ui

import androidx.compose.ui.test.assertIsSelected
import app.fit100companion.meditation.GongTone
import app.fit100companion.meditation.FakeGongPlayer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeQuietAccess
import app.fit100companion.FakeWatchController
import app.fit100companion.TestClock
import app.fit100companion.TestZone
import app.fit100companion.data.InMemoryMeditationSettings
import app.fit100companion.data.MeditationPreferences
import app.fit100companion.data.PairedWatch
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.heartrate.LiveStatus
import app.fit100companion.meditation.FakeQuietMode
import app.fit100companion.meditation.InMemoryMeditationStore
import app.fit100companion.meditation.MeditationPlan
import app.fit100companion.meditation.SitOptions
import app.fit100companion.meditation.SitPhase
import app.fit100companion.meditation.SitPosition
import app.fit100companion.meditation.SitResult
import app.fit100companion.meditation.SitState
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import app.fit100companion.snapshot
import app.fit100companion.sync.WatchUiState
import app.fit100companion.testContainer
import app.fit100companion.testSits
import app.fit100companion.ui.meditation.MeditationDetailContent
import app.fit100companion.ui.meditation.MeditationDetailViewModel
import app.fit100companion.ui.meditation.LocalSmoothRing
import app.fit100companion.ui.meditation.SitFinished
import app.fit100companion.ui.meditation.SitRunning
import app.fit100companion.ui.theme.Fit100CompanionTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MeditationUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val store = InMemoryMeditationStore()
    private val settings = InMemoryMeditationSettings()
    private val quiet = FakeQuietMode()
    private val today: LocalDate = LocalDate.now(TestClock)

    private companion object {
        /** The ring's accent colour, 0xFFC995B6, as a bitmap pixel. */
        val ACCENT = 0xFFC995B6.toInt()
    }

    /** This morning at 07:00, 45 minutes of Vipassana and 10 of Metta, with the pulse recorded. */
    private val morning = sit(LocalDateTime.of(2015, 11, 15, 7, 0), mainMinutes = 45, mettaMinutes = 10, heart = MeditationHeartRate(61, 56, 72, 3))

    private fun sit(start: LocalDateTime, mainMinutes: Int, mettaMinutes: Int? = null, heart: MeditationHeartRate? = null): MeditationSession {
        val millis = start.atZone(TestZone).toInstant().toEpochMilli()
        val sat = (mainMinutes + (mettaMinutes ?: 0)) * 60L
        return MeditationSession(
            id = MeditationSession.idFor(millis),
            startEpochMillis = millis,
            utcOffsetSeconds = 3_600,
            endEpochMillis = millis + sat * 1_000,
            settleSeconds = 8,
            plannedMainSeconds = mainMinutes * 60L,
            plannedMettaSeconds = mettaMinutes?.let { it * 60L },
            mainSeconds = mainMinutes * 60L,
            mettaSeconds = (mettaMinutes ?: 0) * 60L,
            completed = true,
            heartRate = heart,
        )
    }

    private val preview = FakeGongPlayer(now = { 0L })

    private fun launch(paired: Boolean = false, quietGranted: Boolean = true, sampleMode: Boolean = false) {
        val controller = FakeWatchController(if (paired) WatchUiState(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M")) else WatchUiState())
        val container = testContainer(
            sampleMode = sampleMode,
            controller = controller,
            meditations = store,
            sits = testSits(store, quiet = quiet),
            meditationSettings = settings,
            gongPreview = preview,
            quietAccess = FakeQuietAccess(quietGranted),
        )
        // A frame loop that never ends would keep these whole-app tests from going idle; the ring has its own test.
        compose.setContent { CompositionLocalProvider(LocalSmoothRing provides false) { Fit100CompanionTheme { CompanionApp(container) } } }
        compose.onNodeWithTag("tab-meditate").performClick()
        compose.onNodeWithTag("meditation").assertIsDisplayed()
    }

    @Test
    fun `the Meditate tab sets up a sit from the last setup and remembers each change`() {
        launch()
        compose.onNodeWithTag("meditation-main-value").assertTextEquals("60 min")
        compose.onNodeWithTag("meditation-metta").assertIsOff()
        compose.onAllNodesWithTag("meditation-metta-length-value").assertCountEquals(0)
        compose.onNodeWithTag("meditation-settle-value").assertTextEquals("8 s")
        compose.onNodeWithTag("meditation-gongs").assertTextContains("Gongs at the start and the end", substring = true)
        compose.snapshot("meditation-setup")

        compose.onNodeWithTag("meditation-main-shorter").performClick()
        compose.onNodeWithTag("meditation-main-shorter").performClick()
        compose.onNodeWithTag("meditation-main-value").assertTextEquals("50 min")
        compose.onNodeWithTag("meditation-metta").performClick()
        compose.onNodeWithTag("meditation-metta").assertIsOn()
        compose.onNodeWithTag("meditation-metta-length-value").assertTextEquals("10 min")
        compose.onNodeWithTag("meditation-metta-length-longer").performClick()
        compose.onNodeWithTag("meditation-metta-length-value").assertTextEquals("15 min")
        compose.onNodeWithTag("meditation-gongs").assertTextContains("before Metta", substring = true)
        compose.onNodeWithTag("meditation-gongs").assertTextContains("1 h 05 min in all", substring = true)
        compose.onNodeWithTag("meditation-settle-shorter").performClick()
        compose.onNodeWithTag("meditation-settle-value").assertTextEquals("7 s")
        compose.snapshot("meditation-setup-metta")

        assertEquals(MeditationPreferences(mainMinutes = 50, metta = true, mettaMinutes = 15, settleSeconds = 7), settings.preferences.value)
    }

    @Test
    fun `a tap on a gong tone picks it and sounds it once, the chosen one too`() {
        launch()
        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("meditation-tone-deep"))
        compose.onNodeWithTag("meditation-tone-bright").assertIsSelected()
        compose.snapshot("meditation-tone")
        compose.onNodeWithTag("meditation-tone-deep").performClick()
        compose.onNodeWithTag("meditation-tone-deep").assertIsSelected()
        assertEquals(GongTone.DEEP, settings.preferences.value.tone)
        assertEquals(1, preview.struck.size)
        compose.onNodeWithTag("meditation-tone-deep").performClick()
        assertEquals(2, preview.struck.size)
    }

    @Test
    fun `starting fills the screen without the tabs, and ending in the settle moment keeps nothing`() {
        launch()
        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("meditation-start"))
        compose.onNodeWithTag("meditation-start").performClick()
        compose.onNodeWithTag("meditation-running").assertIsDisplayed()
        compose.onNodeWithTag("meditation-phase").assertTextEquals("The start gong sounds in")
        compose.onAllNodesWithTag("tab-home").assertCountEquals(0)
        assertTrue(quiet.quiet, "Do Not Disturb is on from Start")
        compose.onNodeWithText("Do Not Disturb is on").assertIsDisplayed()
        compose.snapshot("meditation-settling")

        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithText("Nothing has begun yet; no gong will sound.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-end-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("meditation").assertIsDisplayed()
        compose.onNodeWithTag("tab-home").assertIsDisplayed()
        assertFalse(quiet.quiet)
        assertTrue(runBlocking { store.sessions().first() }.isEmpty())
    }

    @Test
    fun `heart rate needs a paired watch, Do Not Disturb needs access`() {
        launch(paired = false, quietGranted = false)
        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("meditation-quiet"))
        compose.onNodeWithTag("meditation-heart-rate").assertIsNotEnabled()
        compose.onNodeWithText("Pair your watch in Profile to record your heart rate during a sit.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-quiet").assertIsNotEnabled()
        compose.onNodeWithTag("meditation-quiet-allow").performClick()
        val started = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
        assertEquals("test.QUIET_SETTINGS", started.action, "the phone's Do Not Disturb access page")
    }

    @Test
    fun `with a paired watch the heart rate can be recorded`() {
        launch(paired = true)
        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("meditation-heart-rate"))
        compose.onNodeWithTag("meditation-heart-rate").assertIsEnabled().assertIsOff().performClick()
        compose.onNodeWithTag("meditation-heart-rate").assertIsOn()
        assertTrue(settings.preferences.value.recordHeartRate)
    }

    @Test
    fun `the stats show this week, the total and the streak, and recent sits open their screen`() {
        store.add(morning, listOf(HeartRateSample(morning.startEpochMillis + 60_000, 72), HeartRateSample(morning.startEpochMillis + 600_000, 60), HeartRateSample(morning.startEpochMillis + 3_000_000, 56)))
        store.add(sit(LocalDateTime.of(2015, 11, 14, 7, 0), mainMinutes = 30))
        store.add(sit(LocalDateTime.of(2015, 10, 1, 7, 0), mainMinutes = 20))
        launch()
        // The test phone's weeks start on Sunday, today, so this week holds this morning's sit only.
        compose.onNodeWithTag("meditation-stats-week").assertTextContains("55 min", substring = true).assertTextContains("1 sit", substring = true)
        compose.onNodeWithTag("meditation-stats-total").assertTextContains("1 h 45 min", substring = true).assertTextContains("3 sits", substring = true)
        compose.onNodeWithTag("meditation-stats-streak").assertTextContains("2 days", substring = true).assertTextContains("Including today", substring = true)

        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("activity-${morning.id}"))
        compose.snapshot("meditation-setup-with-sits")
        compose.onNodeWithTag("activity-${morning.id}").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("meditation-detail").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("meditation-split").assertTextContains("55 min", substring = true)
        compose.onNodeWithTag("meditation-detail-planned").assertTextContains("Metta 10 min", substring = true)
        compose.onNodeWithTag("meditation-detail-chart").assertIsDisplayed()
        compose.snapshot("meditation-detail")
    }

    @Test
    fun `a sit is listed with its split among the activities and in the calendar`() {
        store.add(morning)
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activity-${morning.id}").assertIsDisplayed()
            .assertTextContains("Meditation", substring = true)
            .assertTextContains("Vipassana", substring = true)
            .assertTextContains("Metta", substring = true)
        compose.snapshot("meditation-in-activities")

        compose.onNodeWithTag("tab-home").performClick()
        compose.onNodeWithTag("open-calendar").performClick()
        compose.onNodeWithTag("calendar-totals").assertTextContains("1 meditation, 55 min", substring = true)
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("activity-${morning.id}"))
        compose.onNodeWithTag("activity-${morning.id}").assertTextContains("45 min", substring = true).assertTextContains("10 min", substring = true)
        compose.snapshot("meditation-in-calendar")
        compose.onNodeWithTag("activity-${morning.id}").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("meditation-detail").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a running sit shows the phase, the time to its gong, what follows and the heart rate`() {
        val plan = MeditationPlan(settleSeconds = 8, mainMinutes = 45, mettaMinutes = 10)
        val state = SitState.Running(
            plan = plan,
            options = SitOptions(recordHeartRate = true),
            position = plan.positionAt(8_000 + 20 * 60_000L + 500)!!,
            heartRate = LiveHeartRateState(status = LiveStatus.Live, bpm = 62),
            quiet = true,
        )
        compose.setContent { Fit100CompanionTheme { SitRunning(state, onEnd = {}) } }
        compose.onNodeWithTag("meditation-phase").assertTextEquals("Vipassana · 45 min")
        compose.onNodeWithTag("meditation-countdown").assertTextEquals("25:00")
        compose.onNodeWithText("Then Metta, 10 min").assertIsDisplayed()
        compose.onNodeWithText("35 min left in all").assertIsDisplayed()
        compose.onNodeWithTag("meditation-heart").assertTextContains("62 bpm", substring = true)
        compose.snapshot("meditation-running")
    }

    @Test
    fun `without a heart rate the running sit says why, in plain words`() {
        val plan = MeditationPlan(settleSeconds = 0, mainMinutes = 20)
        val state = SitState.Running(plan, SitOptions(recordHeartRate = true), SitPosition(SitPhase.MAIN, 1_200_000, 600_000, 600_000), LiveHeartRateState(status = LiveStatus.NoSignal))
        compose.setContent { Fit100CompanionTheme { SitRunning(state, onEnd = {}) } }
        compose.onNodeWithTag("meditation-heart").assertTextContains("turn on Herzfrequenzübertragung", substring = true)
        compose.onNodeWithText("Then the end gong").assertIsDisplayed()
    }

    @Test
    fun `after the sit its split is shown until the user is done`() {
        var done = false
        compose.setContent { Fit100CompanionTheme { SitFinished(SitResult.Saved(morning), onDone = { done = true }) } }
        compose.onNodeWithText("Sit complete").assertIsDisplayed()
        compose.onNodeWithText("It is in your calendar and your activities.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-split").assertTextContains("55 min", substring = true).assertTextContains("45 min", substring = true)
        compose.onNodeWithTag("meditation-heart-values").assertTextContains("61", substring = true)
        compose.snapshot("meditation-finished")
        compose.onNodeWithTag("meditation-done").performClick()
        assertTrue(done)
    }

    private fun running(settle: Int = 0, ranSeconds: Long, plan: MeditationPlan = MeditationPlan(settleSeconds = settle, mainMinutes = 20)) = SitState.Running(
        plan = plan,
        options = SitOptions(),
        position = plan.positionAt(settle * 1_000L + ranSeconds * 1_000)!!,
        ranSeconds = ranSeconds,
    )

    @Test
    fun `ending a sit under a minute offers to keep it or discard it, and says which is which`() {
        var ended = 0
        var discarded = 0
        compose.setContent { Fit100CompanionTheme { SitRunning(running(ranSeconds = 30), onEnd = { ended++ }, onDiscard = { discarded++ }) } }
        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithText("You have sat less than a minute. Keep it as an ended sit, or discard it.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-end-confirm").assertTextEquals("End and keep")
        compose.onNodeWithTag("meditation-end-discard").assertTextEquals("Discard")
        compose.onNodeWithTag("meditation-keep-sitting").assertIsDisplayed()
        compose.onNodeWithTag("meditation-end-dialog").assertIsDisplayed()

        compose.onNodeWithTag("meditation-end-discard").performClick()
        assertEquals(0 to 1, ended to discarded)
        compose.onAllNodesWithTag("meditation-end-dialog").assertCountEquals(0)

        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithTag("meditation-end-confirm").performClick()
        assertEquals(1 to 1, ended to discarded)
    }

    @Test
    fun `keep sitting closes the dialog and ends nothing`() {
        var ended = 0
        var discarded = 0
        compose.setContent { Fit100CompanionTheme { SitRunning(running(ranSeconds = 30), onEnd = { ended++ }, onDiscard = { discarded++ }) } }
        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithTag("meditation-keep-sitting").performClick()
        compose.onAllNodesWithTag("meditation-end-dialog").assertCountEquals(0)
        assertEquals(0 to 0, ended to discarded)
    }

    @Test
    fun `from a minute on the dialog promises the sit is kept as ended early and offers no discard`() {
        compose.setContent { Fit100CompanionTheme { SitRunning(running(ranSeconds = 120), onEnd = {}) } }
        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithText("It is kept as ended early, with the time you have sat so far.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-end-confirm").assertTextEquals("End and keep")
        compose.onAllNodesWithTag("meditation-end-discard").assertCountEquals(0)
    }

    @Test
    fun `in the settle moment the dialog says nothing is kept and offers no discard`() {
        compose.setContent { Fit100CompanionTheme { SitRunning(running(settle = 8, ranSeconds = 0).copy(position = MeditationPlan(8, 20).positionAt(3_000)!!), onEnd = {}) } }
        compose.onNodeWithTag("meditation-end").performClick()
        compose.onNodeWithText("Nothing has begun yet; no gong will sound.").assertIsDisplayed()
        compose.onNodeWithTag("meditation-end-confirm").assertTextEquals("End")
        compose.onAllNodesWithTag("meditation-end-discard").assertCountEquals(0)
    }

    @Test
    fun `a muted alarm volume is noted on the running screen, gently, and only then`() {
        var muted by mutableStateOf(true)
        compose.setContent { Fit100CompanionTheme { SitRunning(running(ranSeconds = 5), onEnd = {}, gongMuted = muted) } }
        compose.onNodeWithTag("meditation-gong-muted").assertTextContains("alarm volume is off", substring = true)
        muted = false
        compose.waitForIdle()
        compose.onAllNodesWithTag("meditation-gong-muted").assertCountEquals(0)
    }

    @Test
    fun `the ring sweeps on between the once a second ticks, drawn from the frame clock`() {
        val plan = MeditationPlan(settleSeconds = 0, mainMinutes = 1)
        val timer = 1_000_000L
        // One state, published once: nothing about it changes while the test advances time.
        val state = SitState.Running(plan, SitOptions(), plan.positionAt(0)!!, phaseEndsAtMillis = timer + 60_000)
        compose.mainClock.autoAdvance = false
        compose.setContent { Fit100CompanionTheme { SitRunning(state, onEnd = {}, elapsedClock = { timer + compose.mainClock.currentTime }) } }

        // The ring's stroke runs through its right-hand middle, the three o'clock point, which the sweep reaches at a quarter.
        fun swept(): Boolean {
            val bitmap = compose.onNodeWithTag("meditation-ring").captureToImage().asAndroidBitmap()
            val pixel = bitmap.getPixel(bitmap.width - (bitmap.width * 9 / 780), bitmap.height / 2)
            return pixel == ACCENT
        }
        compose.mainClock.advanceTimeBy(12_000)
        assertFalse(swept(), "a fifth of the sit: the sweep has not reached three o'clock")
        compose.mainClock.advanceTimeBy(6_000)
        assertTrue(swept(), "three tenths: it has, with no new state published in between")
        compose.onNodeWithTag("meditation-countdown").assertTextEquals("1:00")
    }

    @Test
    fun `without a muted alarm the running screen has no note, and a sit in a real app shows it when the volume is off`() {
        launch()
        ApplicationProvider.getApplicationContext<android.app.Application>().getSystemService(android.media.AudioManager::class.java)
            .setStreamVolume(android.media.AudioManager.STREAM_ALARM, 0, 0)
        compose.onNodeWithTag("meditation").performScrollToNode(hasTestTag("meditation-start"))
        compose.onNodeWithTag("meditation-start").performClick()
        compose.onNodeWithTag("meditation-gong-muted").assertIsDisplayed()
    }

    @Test
    fun `a sit ended early says so on its screen`() {
        val early = morning.copy(mettaSeconds = 0, mainSeconds = 1_200, completed = false, heartRate = null)
        compose.setContent { Fit100CompanionTheme { MeditationDetailContent(MeditationDetailViewModel.UiState.Loaded(early, emptyList()), today) } }
        compose.onNodeWithTag("meditation-detail-ending").assertTextEquals("Ended early, before the end gong")
        compose.onAllNodesWithTag("meditation-detail-chart").assertCountEquals(0)
    }
}
