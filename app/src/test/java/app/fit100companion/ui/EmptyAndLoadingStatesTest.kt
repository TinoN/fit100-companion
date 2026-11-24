package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.activities.ActivitiesContent
import app.fit100companion.ui.analysis.AnalysisContent
import app.fit100companion.ui.analysis.AnalysisUiState
import app.fit100companion.ui.analysis.Selection
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** What the screens show before there is anything to show, and while their data is on its way. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class EmptyAndLoadingStatesTest {
    @get:Rule
    val compose = createComposeRule()

    private fun launchEmpty(dark: Boolean = false) {
        val container = testContainer(sampleMode = false)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    @Test
    fun `with nothing synced, home says what will appear and leads to Profile`() {
        launchEmpty()
        compose.onNodeWithTag("home-empty").assertIsDisplayed()
        compose.onNodeWithText("No data yet").assertIsDisplayed()
        compose.snapshot("state-home-empty")
        compose.onNodeWithText("Open Profile").performClick()
        compose.onNodeWithTag("profile").assertIsDisplayed()
    }

    @Test
    fun `with no activities, the list says how they get there and still offers the import`() {
        launchEmpty()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activities-empty").assertIsDisplayed()
        compose.onNodeWithText("No activities yet").assertIsDisplayed()
        compose.onNodeWithTag("import").assertIsEnabled()
        compose.snapshot("state-activities-empty")
    }

    @Test
    fun `empty states look right in the dark theme`() {
        launchEmpty(dark = true)
        compose.snapshot("state-home-empty-dark")
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activities-empty").assertIsDisplayed()
        compose.snapshot("state-activities-empty-dark")
    }

    @Test
    fun `while the list loads, its title and the import are already there`() {
        compose.setContent {
            Fit100CompanionTheme {
                ActivitiesContent(state = null, onOpenSession = {}, onOpenSettings = {}, onToggleSport = {}, onAllSports = {}, onDates = {}, onReset = {})
            }
        }
        compose.onNodeWithText("Activities").assertIsDisplayed()
        compose.onNodeWithTag("import").assertIsEnabled()
        compose.onNodeWithTag("loading").assertIsDisplayed()
        // The spinner shows only once loading takes a noticeable moment.
        compose.onNodeWithContentDescription("Loading").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Loading").assertIsDisplayed()
        compose.snapshot("state-activities-loading")
    }

    @Test
    fun `a session that is gone says so and leads back`() {
        var back = 0
        showAnalysis(AnalysisUiState.NotFound, onBack = { back++ })
        compose.onNodeWithTag("analysis-not-found").assertIsDisplayed()
        compose.onNodeWithText("Activity not found").assertIsDisplayed()
        compose.onNodeWithTag("more").assertDoesNotExist()
        compose.snapshot("state-analysis-not-found")
        compose.onNodeWithTag("empty-action").performClick()
        assertEquals(1, back)
    }

    @Test
    fun `a session on its way shows its place and a spinner`() {
        showAnalysis(AnalysisUiState.Loading)
        compose.onNodeWithTag("analysis-loading").assertIsDisplayed()
        compose.onNodeWithTag("share").assertDoesNotExist()
        compose.snapshot("state-analysis-loading")
    }

    @Test
    fun `a session that is gone looks right in the dark theme`() {
        showAnalysis(AnalysisUiState.NotFound, dark = true)
        compose.snapshot("state-analysis-not-found-dark")
    }

    private fun showAnalysis(state: AnalysisUiState, dark: Boolean = false, onBack: () -> Unit = {}) {
        compose.setContent {
            Fit100CompanionTheme(darkTheme = dark) {
                AnalysisContent(
                    state = state,
                    selection = Selection(),
                    tilesEnabled = false,
                    onBack = onBack,
                    onSelectMoment = {},
                    onToggleSplit = {},
                    onClearSelection = {},
                    onEnableTiles = {},
                    exportFormats = { emptyList() },
                    onExport = {},
                )
            }
        }
    }
}
