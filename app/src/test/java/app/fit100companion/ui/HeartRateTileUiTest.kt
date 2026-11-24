package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.FakeWatchSource
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.model.DailyHealth
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The heart-rate tile on the dashboard: the watch's own resting heart rate and the day's curve. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class HeartRateTileUiTest {
    @get:Rule
    val compose = createComposeRule()

    /** The synthetic heart-rate day of 2015-11-18 (621 items), as the test's today. */
    private val realDay = (DailyRecordParser().parse(SyntheticBacklog.heartRate1557) as DailyRecord.Health).day.heartRate!!

    private fun launch(dark: Boolean = false) {
        val days = listOf(DailyHealth("2015-11-15", heartRate = realDay))
        val container = testContainer(false, watch = FakeWatchSource(healthDays = days), goals = InMemoryGoalSettings())
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("health-hr"))
    }

    @Test
    fun `the tile shows the watch's own resting heart rate, not one of ours, and the day's curve`() {
        launch()
        // The watch says 58 in its head, never one of the readings or an estimate from them.
        compose.onNodeWithTag("health-hr").assertIsDisplayed()
        // The resting value first, then the week's resting average, both the watch's own 58.
        compose.onAllNodes(hasAnyAncestor(hasTestTag("health-hr")) and hasText("58", substring = true)).onFirst().assertIsDisplayed()
        compose.onNodeWithTag("health-hr-curve", useUnmergedTree = true).assertIsDisplayed()
        compose.snapshot("home-heart-rate-curve")
    }

    @Test
    fun `the tile renders in dark theme`() {
        launch(dark = true)
        compose.onNodeWithTag("health-hr-curve", useUnmergedTree = true).assertIsDisplayed()
        compose.snapshot("home-heart-rate-curve-dark")
    }
}
