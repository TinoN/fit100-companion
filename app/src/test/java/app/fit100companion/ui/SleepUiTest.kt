package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.FakeWatchSource
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.model.DailyHealth
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.components.formatMinuteOfDay
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sleep tile on the dashboard and the Sleep screen it opens, driven through the app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SleepUiTest {
    @get:Rule
    val compose = createComposeRule()

    /** The synthetic night of 2015-11-16 (asleep 22:58, awake 08:04, 28 stages), as the night to the test's today. */
    private val syntheticNight = (DailyRecordParser().parse(SyntheticBacklog.storedNight1116) as DailyRecord.Health).day.sleep!!

    private fun launch(healthDays: List<DailyHealth>, sampleMode: Boolean = false, dark: Boolean = false) {
        val container = testContainer(sampleMode, watch = FakeWatchSource(healthDays = healthDays), goals = InMemoryGoalSettings())
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    private fun openSleep() {
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-sleep"))
        compose.onNodeWithTag("health-sleep").performClick()
        compose.onNodeWithTag("sleep").assertIsDisplayed()
    }

    @Test
    fun `without a night the sleep tile is still there and says how a night gets there`() {
        launch(listOf(DailyHealth("2015-11-15")))
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-sleep"))
        // The tile is one button: its words are read together.
        compose.onNodeWithTag("health-sleep").assertIsDisplayed().assertTextContains("No night synced yet").assertTextContains("Wear your watch at night, then sync in the morning.")
        compose.snapshot("home-sleep-none")

        compose.onNodeWithTag("health-sleep").performClick()
        compose.onNodeWithTag("sleep-none").assertIsDisplayed()
        compose.onNodeWithText("No night for this morning").assertIsDisplayed()
        compose.onNodeWithTag("sleep-week-average").assertTextContains("No nights synced")
        compose.onNodeWithTag("sleep-previous").assertIsNotEnabled()
        compose.snapshot("sleep-none")
    }

    @Test
    fun `the Sleep screen shows the night, its stages through the night, and the week with its average`() {
        launch(
            listOf(
                DailyHealth("2015-11-13", sleep = syntheticNight.copy(stages = emptyList(), lightMinutes = 300)),
                DailyHealth("2015-11-15", sleep = syntheticNight),
            ),
        )
        openSleep()
        compose.onNodeWithText("Last night").assertIsDisplayed()
        compose.onNodeWithTag("sleep-date", useUnmergedTree = true).assertTextContains("Morning of Sunday, 15 November")
        compose.onNodeWithTag("sleep-window").assertTextContains("${formatMinuteOfDay(22 * 60 + 58)} to ${formatMinuteOfDay(8 * 60 + 4)}")
        compose.onNodeWithTag("sleep-hypnogram").assertIsDisplayed()
        // The watch's own score, average heart rate asleep and wake count of that night.
        compose.onNodeWithTag("sleep-score").assertTextContains("Sleep score: 81")
        compose.onNodeWithTag("sleep-heart-rate").assertTextContains("Average heart rate asleep: 53 bpm")
        compose.onNodeWithTag("sleep-wake-count").assertTextContains("Woke 0 times")
        compose.snapshot("sleep-night-facts")
        compose.onNodeWithTag("sleep").performScrollToNode(hasTestTag("sleep-week"))
        compose.onNodeWithTag("sleep-week-average").assertTextContains("Average 8 h 20 min")
        compose.onNodeWithTag("sleep-week-day-2015-11-15").assertIsSelected()
        compose.onNodeWithTag("sleep-next").assertIsNotEnabled()
        compose.snapshot("sleep-night-stages")

        // The night before is one kept without stages: its shares as one bar.
        compose.onNodeWithTag("sleep-week-day-2015-11-13").performClick()
        compose.onNodeWithTag("sleep-date", useUnmergedTree = true).assertTextContains("Morning of Friday, 13 November")
        compose.onNodeWithTag("sleep-hypnogram").assertDoesNotExist()
        compose.onNodeWithTag("sleep-stage-light").assertTextContains("5 h")
        compose.onNodeWithTag("sleep-previous").assertIsNotEnabled()
        compose.onNodeWithTag("sleep-next").assertIsEnabled().performClick()
        compose.onNodeWithTag("sleep-none").assertIsDisplayed()
    }

    @Test
    fun `the Sleep screen renders in dark theme on sample data`() {
        launch(emptyList(), sampleMode = true, dark = true)
        openSleep()
        compose.onNodeWithTag("sleep-night").assertIsDisplayed()
        compose.snapshot("sleep-sample-dark")
    }
}
