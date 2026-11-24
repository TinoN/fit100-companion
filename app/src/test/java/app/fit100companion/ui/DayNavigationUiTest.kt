package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.insights.DashboardDays
import app.fit100companion.sample.SampleData
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** Moving the dashboard between days, driven through the app like the user would, on sample data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DayNavigationUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone)
    private val today = LocalDate.of(2015, 11, 15)

    private fun launch(sampleMode: Boolean = true, dark: Boolean = false) {
        val container = testContainer(sampleMode, watch = FakeWatchSource(), goals = InMemoryGoalSettings())
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    private fun stepsOn(date: LocalDate): String = NumberFormat.getIntegerInstance(Locale.US).format(sample.dailyBetween(date, date).single().steps)

    /** The steps ring's value, as the goals card shows it. */
    private fun assertStepsShown(date: LocalDate) {
        compose.onNode(hasAnyAncestor(hasTestTag("goals")) and hasText(stepsOn(date))).assertIsDisplayed()
    }

    /** The header reads as one: the day's name, then its date. */
    private fun assertHeader(title: String, subtitle: String) {
        compose.onNodeWithTag("day-label").assertIsDisplayed().assertTextEquals(title, subtitle)
    }

    @Test
    fun `home opens on today with today picked in the week and no way forward`() {
        launch()
        assertHeader("Today", "Sunday, 15 November")
        compose.onNodeWithTag("day-next").assertIsNotEnabled()
        compose.onNodeWithTag("day-previous").assertIsEnabled()
        compose.onNodeWithTag("week-day-2015-11-15").assertIsSelected()
        compose.onNodeWithTag("week-day-2015-11-14").assertIsNotSelected()
        compose.onNodeWithTag("week-title").assertTextEquals("Steps this week")
        assertStepsShown(today)
        compose.snapshot("home-day-today")
    }

    @Test
    fun `the arrows move the whole dashboard a day back and forward, and the week follows`() {
        launch()
        compose.onNodeWithTag("day-previous").performClick()
        assertHeader("Yesterday", "Saturday, 14 November")
        assertStepsShown(today.minusDays(1))
        compose.onNodeWithTag("week-day-2015-11-14").assertIsSelected()
        compose.onNodeWithTag("week-day-2015-11-15").assertIsNotSelected()
        compose.onNodeWithTag("day-next").assertIsEnabled()
        compose.onNodeWithTag("home").performScrollToNode(hasText("Max that day", substring = true))
        compose.onNodeWithText("Max that day", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("day-header"))

        compose.onNodeWithTag("day-previous").performClick()
        assertHeader("Friday", "13 November")
        assertStepsShown(today.minusDays(2))
        compose.onNodeWithTag("week-day-2015-11-13").assertIsSelected()
        compose.snapshot("home-day-earlier")

        compose.onNodeWithTag("day-next").performClick()
        compose.onNodeWithTag("day-next").performClick()
        assertHeader("Today", "Sunday, 15 November")
        assertStepsShown(today)
        compose.onNodeWithTag("day-next").assertIsNotEnabled()
        compose.onNodeWithTag("home").performScrollToNode(hasText("Max today", substring = true))
        compose.onNodeWithText("Max today", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("day-header"))
    }

    @Test
    fun `moving past the week turns it over and its title says which week it is`() {
        launch()
        repeat(7) { compose.onNodeWithTag("day-previous").performClick() }
        assertHeader("Sunday", "8 November")
        compose.onNodeWithTag("week-title").assertTextEquals("Steps, 2 to 8 November")
        compose.onNodeWithTag("week-day-2015-11-08").assertIsSelected()
        compose.onNodeWithTag("week-day-2015-11-15").assertDoesNotExist()
        assertStepsShown(today.minusDays(7))
        repeat(7) { compose.onNodeWithTag("day-previous").performClick() }
        compose.onNodeWithTag("week-title").assertTextEquals("Steps, 26 October to 1 November")
        compose.snapshot("home-day-earlier-week")
    }

    @Test
    fun `tapping a day in the week shows it, and tapping the day's name comes back to today`() {
        launch()
        compose.onNodeWithTag("week-day-2015-11-11").performClick()
        assertHeader("Wednesday", "11 November")
        compose.onNodeWithTag("week-day-2015-11-11").assertIsSelected()
        assertStepsShown(LocalDate.of(2015, 11, 11))
        compose.onNodeWithTag("day-label").performClick()
        assertHeader("Today", "Sunday, 15 November")
        compose.onNodeWithTag("week-day-2015-11-15").assertIsSelected()
    }

    @Test
    fun `the first day with data is as far back as the arrow goes`() {
        launch()
        // Sample daily data covers six weeks back from today.
        val first = sample.dailyBetween(today.minusYears(1), today).minOf { LocalDate.parse(it.date) }
        var day = today
        while (day > first) {
            compose.onNodeWithTag("day-previous").assertIsEnabled().performClick()
            day = day.minusDays(1)
        }
        compose.onNodeWithTag("day-previous").assertIsNotEnabled()
        compose.onNodeWithTag("week-day-$first").assertIsSelected()
        val before = first.minusDays(1)
        if (before > DashboardDays(first, today).weekEnd(first).minusDays(7)) {
            compose.onNodeWithTag("week-day-$before").assertIsNotEnabled()
        }
    }

    @Test
    fun `with nothing synced there is no day to move to`() {
        launch(sampleMode = false)
        compose.onNodeWithTag("home-empty").assertIsDisplayed()
        compose.onNodeWithTag("day-previous").assertIsNotEnabled()
        compose.onNodeWithTag("day-next").assertIsNotEnabled()
    }

    @Test
    fun `day navigation renders in dark theme`() {
        launch(dark = true)
        compose.onNodeWithTag("day-previous").performClick()
        compose.onNodeWithTag("day-previous").performClick()
        compose.snapshot("home-day-earlier-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h760dp-xhdpi")
    fun `the day header fits a small phone`() {
        launch()
        compose.onNodeWithTag("week-day-2015-11-11").performClick()
        assertHeader("Wednesday", "11 November")
        compose.onNodeWithTag("day-next").assertIsDisplayed()
        compose.onNodeWithTag("open-calendar").assertIsDisplayed()
        compose.snapshot("home-day-small")
    }
}
