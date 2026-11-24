package app.fit100companion.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.FakeWatchSource
import app.fit100companion.model.SportKind
import app.fit100companion.model.SportType
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.SyntheticYoga
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.GpsRecordParser
import app.fit100companion.protocol.parse.SessionAssembler
import app.fit100companion.sample.SampleData
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.TestClock
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    private val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone)

    private fun launch(sampleMode: Boolean = true, dark: Boolean = false) {
        val container = testContainer(sampleMode)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    @Test
    fun `home shows goals, recent activities and sample label`() {
        launch()
        compose.onNodeWithTag("goals").assertIsDisplayed()
        compose.onNodeWithText("Sample data").assertIsDisplayed()
        compose.onNodeWithText("Daily goals").assertIsDisplayed()
        compose.onNodeWithText("Recent activities").assertExists()
        compose.snapshot("home-light")
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-hr"))
        compose.onNodeWithTag("health-hr").assertIsDisplayed()
        compose.snapshot("home-light-scrolled")
    }

    @Test
    fun `home renders in dark theme`() {
        launch(dark = true)
        compose.onNodeWithTag("goals").assertIsDisplayed()
        compose.snapshot("home-dark")
    }

    @Test
    fun `tabs switch between home, activities and profile`() {
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activities").assertIsDisplayed()
        compose.onNodeWithTag("summary").assertIsDisplayed()
        compose.snapshot("activities-light")
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").assertIsDisplayed()
        compose.onNodeWithTag("toggle-sample").assertIsOn()
        compose.snapshot("profile-light")
        compose.onNodeWithTag("tab-home").performClick()
        compose.onNodeWithTag("home").assertIsDisplayed()
    }

    @Test
    fun `sport filter narrows the list and the totals`() {
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("filters").performScrollToNode(hasTestTag("filter-YOGA"))
        compose.onNodeWithTag("filter-YOGA").performClick()
        compose.onNodeWithTag("summary").assertIsDisplayed()
        val yoga = sample.sessions.single { it.sport.kind.name == "YOGA" }
        compose.onNodeWithTag("activity-${yoga.id}").assertIsDisplayed()
        val run = sample.sessions.first { it.sport.kind.name == "OUTDOOR_RUNNING" }
        compose.onNodeWithTag("activity-${run.id}").assertDoesNotExist()
        compose.snapshot("activities-filtered")
    }

    @Test
    fun `the Today date filter lists only today's sessions`() {
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("filter-dates").performClick()
        compose.onNodeWithText("Today").performClick()
        compose.onNodeWithTag("filter-dates").assertTextContains("Today")
        val today = LocalDateTime.now(TestClock).toLocalDate()
        val (todays, older) = sample.sessions.partition { it.startLocal.toLocalDate() == today }
        assertTrue(todays.isNotEmpty() && older.isNotEmpty(), "sample data has sessions today and before")
        compose.onNodeWithTag("activity-${todays.first().id}").assertExists()
        older.forEach { compose.onNodeWithTag("activity-${it.id}").assertDoesNotExist() }
        compose.snapshot("activities-today")
    }

    @Test
    fun `a run opens its analysis with map, charts, splits, zones and effect`() {
        launch()
        val run = sample.sessions.first { it.sport.kind.name == "OUTDOOR_RUNNING" }
        compose.onNodeWithTag("recent-${run.id}").performClick()
        compose.onNodeWithTag("analysis").assertIsDisplayed()
        compose.onNodeWithTag("map").assertIsDisplayed()
        compose.onNodeWithTag("tiles-prompt").assertIsDisplayed()
        compose.snapshot("analysis-run-top")
        listOf("chart-HEART_RATE", "chart-PACE", "chart-CADENCE", "chart-SPEED", "splits", "zones", "effect").forEach { tag ->
            compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
        compose.snapshot("analysis-run-bottom")
    }

    @Test
    fun `a run decoded from the watch's bytes lists under Activities and opens with map, curves, splits and zones`() {
        // The watch's own bytes for a run and its track, through the real decoders. The sample's
        // sport code 1 is not one the catalog maps, so the sport comes out unknown.
        val zone = ProtocolSamples.ZONE
        val sample = ProtocolSamples.run()
        val session = ActivityRecordParser().parse(RecordFixtures.activityRecord(sample), zone)
        val track = GpsRecordParser().parse(RecordFixtures.gpsRecord(sample.gpsTrack!!), zone)
        val run = SessionAssembler.attach(listOf(session), listOf(track)).sessions.single()
        assertEquals(SportKind.UNKNOWN, run.sport.kind)
        assertTrue(run.hasGpsTrack)

        val container = testContainer(sampleMode = false, watch = FakeWatchSource(listOf(run)))
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activity-${run.id}").assertIsDisplayed()
        compose.snapshot("activities-decoded-run")
        compose.onNodeWithTag("activity-${run.id}").performClick()
        compose.onNodeWithTag("analysis").assertIsDisplayed()
        compose.onNodeWithTag("map").assertIsDisplayed()
        compose.snapshot("analysis-decoded-run-top")
        listOf("chart-HEART_RATE", "chart-PACE", "chart-CADENCE", "chart-SPEED", "splits", "zones").forEach { tag ->
            compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
    }

    @Test
    fun `a late yoga session lists as Yoga, and an unknown sport as a plain Workout, never by the time of day`() {
        val yoga = ActivityRecordParser().parse(SyntheticYoga.training, TestClock.zone)
        val later = yoga.startEpochSecond + 600
        val unknown = yoga.copy(id = TrainingSession.idFor(later), startEpochSecond = later, endEpochSecond = null, sport = SportType(77, SportKind.UNKNOWN))
        val container = testContainer(sampleMode = false, watch = FakeWatchSource(listOf(yoga, unknown)))
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activity-${yoga.id}").assertIsDisplayed()
        compose.snapshot("activities-sport-names")

        fun texts(id: String) = compose.onAllNodes(hasAnyAncestor(hasTestTag("activity-$id")), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.map { it.text }
        assertEquals("Yoga", texts(yoga.id).first(), "the title names the sport the watch recorded")
        assertEquals("Wed 18 Nov · 10:18 PM", texts(yoga.id)[1], "the line below does not repeat the sport")
        assertEquals("Workout", texts(unknown.id).first(), "a sport code no version maps reads as a plain workout")
        assertEquals("Wed 18 Nov · 10:28 PM", texts(unknown.id)[1])
        compose.onAllNodes(hasText("Night", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    /** The synthetic run, decoded by the app's own parsers. */
    private fun syntheticRun(): TrainingSession {
        val session = ActivityRecordParser().parse(SyntheticRun.training, TestClock.zone)
        val track = GpsRecordParser().parse(SyntheticRun.gps, TestClock.zone)
        return SessionAssembler.attach(listOf(session), listOf(track)).sessions.single()
    }

    @Test
    fun `a synced run lists under Activities and opens with its map and curves`() {
        val run = syntheticRun()
        val container = testContainer(sampleMode = false, watch = FakeWatchSource(listOf(run)))
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activity-${run.id}").assertIsDisplayed()
        compose.snapshot("activities-synced-run")
        compose.onNodeWithTag("activity-${run.id}").performClick()
        compose.onNodeWithTag("analysis").assertIsDisplayed()
        compose.onNodeWithTag("map").assertIsDisplayed()
        compose.snapshot("analysis-synced-run-top")
        // The bytes carry heart rate, pace and zone times; no cadence or speed series and less than a kilometre.
        listOf("chart-HEART_RATE", "chart-PACE", "zones").forEach { tag ->
            compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
        listOf("chart-CADENCE", "chart-SPEED", "splits").forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        compose.onNodeWithText("Avg 11:51 /km", substring = true).assertExists()
        compose.snapshot("analysis-synced-run-bottom")
    }

    @Test
    fun `sample data says it hides the watch's workouts, and one tap shows them`() {
        val run = syntheticRun()
        val container = testContainer(sampleMode = true, watch = FakeWatchSource(listOf(run)))
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
        compose.onNodeWithText("Invented sessions are shown instead of your 1 workout.").assertIsDisplayed()
        compose.snapshot("home-sample-hides-watch")
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activity-${run.id}").assertDoesNotExist()
        compose.onNodeWithTag("show-watch-data").performClick()
        compose.onNodeWithTag("activity-${run.id}").assertIsDisplayed()
        compose.onNodeWithTag("sample-banner").assertDoesNotExist()
        assertFalse(container.settings.sampleMode.value)
    }

    @Test
    fun `sample data without the watch's workouts keeps its plain note`() {
        launch()
        compose.onNodeWithText("Invented sessions to explore the app. Nothing here comes from your watch.").assertIsDisplayed()
        compose.onNodeWithTag("show-watch-data").assertDoesNotExist()
    }

    @Test
    fun `an indoor session shows its sport image instead of a map`() {
        launch()
        val yoga = sample.sessions.single { it.sport.kind.name == "YOGA" }
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-${yoga.id}"))
        compose.onNodeWithTag("activity-${yoga.id}").performClick()
        compose.onNodeWithTag("header").assertIsDisplayed()
        compose.onNodeWithTag("map").assertDoesNotExist()
        compose.onNodeWithText("Yoga", substring = true).assertExists()
        compose.snapshot("analysis-yoga")
    }

    @Test
    fun `turning sample data off shows empty states`() {
        launch()
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("toggle-sample").performClick()
        compose.onNodeWithTag("tab-home").performClick()
        compose.onNodeWithText("No data yet").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Sample data").fetchSemanticsNodes().isEmpty())
        compose.snapshot("home-empty")
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithText("No activities yet").assertIsDisplayed()
    }

    @Test
    fun `share action offers every export format for a gps run`() {
        launch()
        val run = sample.sessions.first { it.sport.kind.name == "OUTDOOR_RUNNING" }
        compose.onNodeWithTag("recent-${run.id}").performClick()
        compose.onNodeWithTag("share").performClick()
        listOf("FIT", "TCX", "GPX", "JSON_ARCHIVE").forEach { compose.onNodeWithTag("export-$it").assertExists() }
        compose.onNode(hasText("Recommended")).assertExists()
        compose.snapshot("export-sheet")
    }
}
