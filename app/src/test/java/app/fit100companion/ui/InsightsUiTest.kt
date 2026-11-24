package app.fit100companion.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.fit100companion.FakeWatchSource
import app.fit100companion.TestClock
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.insights.GoalRules
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.TrainingSession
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
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.assertEquals

/** The calendar, the goal editor and the VO2max trend, driven through the app like the user would. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class InsightsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone)
    private val goals = InMemoryGoalSettings()

    private fun launch(sampleMode: Boolean = true, dark: Boolean = false, watch: List<TrainingSession> = emptyList()) {
        val container = testContainer(sampleMode, watch = FakeWatchSource(watch), goals = goals)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    private fun sampleOn(date: LocalDate) = sample.sessions.single { it.startLocal.toLocalDate() == date }

    private fun descriptionContains(text: String) = SemanticsMatcher("description contains '$text'") { node ->
        node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { text in it }
    }

    private fun openCalendar() {
        compose.onNodeWithTag("open-calendar").performClick()
        compose.onNodeWithTag("calendar").assertIsDisplayed()
    }

    @Test
    fun `home opens the calendar on this month with workout days marked and today's workout below`() {
        launch()
        openCalendar()
        compose.onNodeWithTag("calendar-month").assertTextContains("November 2015")
        compose.onNodeWithTag("calendar-totals").assertTextContains("12 workouts", substring = true)
        compose.onNodeWithTag("day-2015-11-14").assert(descriptionContains("1 workout")).assert(descriptionContains("daily goals reached"))
        compose.onNodeWithTag("day-2015-11-08").assert(descriptionContains("daily goals reached"))
        compose.onNodeWithTag("day-2015-11-15").assertIsSelected().assert(descriptionContains("Today"))
        compose.onNodeWithTag("day-2015-11-20").assertIsNotEnabled()
        compose.onNodeWithTag("calendar-next").assertIsNotEnabled()
        compose.onNodeWithText("Sunday, 15 November").assertIsDisplayed()
        compose.snapshot("calendar-light")
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("activity-${sampleOn(LocalDate.of(2015, 11, 15)).id}"))
        compose.snapshot("calendar-light-scrolled")
    }

    @Test
    fun `tapping a day shows its workouts, or says it had none`() {
        launch()
        openCalendar()
        val strength = sampleOn(LocalDate.of(2015, 11, 14))
        compose.onNodeWithTag("day-2015-11-14").performClick()
        compose.onNodeWithText("Saturday, 14 November").assertIsDisplayed()
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("activity-${strength.id}"))
        compose.onNodeWithTag("activity-${strength.id}").assertIsDisplayed()

        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("day-2015-11-08"))
        compose.onNodeWithTag("day-2015-11-08").performClick()
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("calendar-no-workouts"))
        compose.onNodeWithTag("calendar-no-workouts").assertIsDisplayed()
    }

    @Test
    fun `a workout opens its analysis from the calendar`() {
        launch()
        openCalendar()
        val run = sampleOn(LocalDate.of(2015, 11, 15))
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("activity-${run.id}"))
        compose.onNodeWithTag("activity-${run.id}").performClick()
        compose.onNodeWithTag("analysis").assertIsDisplayed()
    }

    @Test
    fun `earlier months can be browsed and today is one tap away`() {
        launch()
        openCalendar()
        compose.onNodeWithTag("calendar-previous").performClick()
        compose.onNodeWithTag("calendar-month").assertTextContains("October 2015")
        compose.onNodeWithTag("calendar-next").assertIsEnabled()
        compose.onNodeWithText("Tap a day to see its workouts, meditations and daily goals.").assertIsDisplayed()
        compose.onNodeWithTag("day-2015-10-30").assert(descriptionContains("1 workout")).performClick()
        compose.onNodeWithText("Friday, 30 October").assertIsDisplayed()
        compose.snapshot("calendar-october")
        compose.onNodeWithTag("calendar-today").performClick()
        compose.onNodeWithTag("calendar-month").assertTextContains("November 2015")
        compose.onNodeWithTag("day-2015-11-15").assertIsSelected()
    }

    @Test
    fun `the calendar renders in dark theme`() {
        launch(dark = true)
        openCalendar()
        compose.snapshot("calendar-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h760dp-xhdpi")
    fun `calendar and goals fit a small phone`() {
        launch()
        openCalendar()
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("calendar-day"))
        compose.snapshot("calendar-small")
        compose.onNodeWithTag("calendar-edit-goals").performClick()
        compose.onNodeWithTag("goals-editor").assertIsDisplayed()
        compose.snapshot("goals-small")
    }

    @Test
    fun `goals edited from home are kept and drawn on home`() {
        launch()
        compose.onNodeWithTag("edit-goals").performClick()
        compose.onNodeWithTag("goals-editor").assertIsDisplayed()
        compose.snapshot("goals-light")
        compose.onNodeWithTag("goal-field-steps").performTextReplacement("10000")
        compose.onNodeWithTag("goal-plus-distance").performClick()
        assertEquals(GoalRules.Defaults.copy(steps = 10_000, distanceMeters = 5_500), goals.goals.value)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("goals").assertIsDisplayed()
        compose.onNodeWithText("of 10,000", substring = true).assertIsDisplayed()
        compose.onNodeWithText("of 5.50 km", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a goal out of range is not saved and the field says why`() {
        launch()
        compose.onNodeWithTag("edit-goals").performClick()
        compose.onNodeWithTag("goal-field-calories").performTextReplacement("20")
        compose.onNodeWithTag("goal-support-calories").assertTextContains("Choose 50 to 3,000 kcal. Your goal stays at 400 kcal.")
        assertEquals(400, goals.goals.value.calories)
        compose.onNodeWithTag("goals-editor").performScrollToNode(hasTestTag("goal-field-sleep"))
        compose.onNodeWithTag("goal-field-sleep").performTextReplacement("late")
        compose.onNodeWithTag("goal-support-sleep").assertTextContains("like 7:30", substring = true)
        compose.snapshot("goals-errors")
    }

    @Test
    fun `reset brings back the default goals`() {
        goals.setGoals(GoalRules.Defaults.copy(steps = 14_000, sleepMinutes = 420))
        launch()
        compose.onNodeWithTag("edit-goals").performClick()
        compose.onNodeWithTag("goal-field-steps").assertTextContains("14000")
        compose.onNodeWithTag("goals-editor").performScrollToNode(hasTestTag("goals-reset"))
        compose.onNodeWithTag("goals-reset").assertIsEnabled().performClick()
        assertEquals(GoalRules.Defaults, goals.goals.value)
        compose.onNodeWithTag("goals-reset").assertIsNotEnabled()
        compose.onNodeWithTag("goals-editor").performScrollToNode(hasTestTag("goal-field-steps"))
        compose.onNodeWithTag("goal-field-steps").assertTextContains("8000")
    }

    @Test
    fun `goals open from profile too`() {
        launch()
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("profile-edit-goals"))
        compose.onNodeWithTag("profile-edit-goals").performClick()
        compose.onNodeWithTag("goals-editor").assertIsDisplayed()
    }

    @Test
    fun `the calendar's day card leads to the goal editor`() {
        launch()
        openCalendar()
        compose.onNodeWithTag("calendar").performScrollToNode(hasTestTag("calendar-edit-goals"))
        compose.onNodeWithTag("calendar-edit-goals").performClick()
        compose.onNodeWithTag("goals-editor").assertIsDisplayed()
    }

    @Test
    fun `home shows the VO2max trend of the sample runs`() {
        launch()
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("vo2max"))
        compose.onNodeWithTag("vo2max").assertIsDisplayed()
        compose.onNodeWithTag("vo2max-change").assertTextContains("+3 since 30 Oct")
        compose.onNodeWithTag("vo2max-chart").assert(descriptionContains("from 45 on 30 Oct to 48 on 15 Nov, 4 estimates"))
        compose.snapshot("home-vo2max")
    }

    @Test
    fun `VO2max renders in dark theme`() {
        launch(dark = true)
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("vo2max"))
        compose.snapshot("home-vo2max-dark")
    }

    @Test
    fun `home leaves VO2max out when no workout carries an estimate`() {
        launch(sampleMode = false, watch = listOf(SampleSessions.yoga().copy(id = "yoga")))
        compose.onNodeWithTag("goals").assertIsDisplayed()
        compose.onNodeWithTag("vo2max").assertDoesNotExist()
    }

    @Test
    fun `a single estimate shows without a trend line or change`() {
        launch(sampleMode = false, watch = listOf(SampleSessions.outdoorRun(), SampleSessions.yoga().copy(id = "yoga")))
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("vo2max"))
        compose.onNodeWithTag("vo2max-change").assertDoesNotExist()
        compose.onNodeWithText("One estimate so far", substring = true).assertIsDisplayed()
        compose.snapshot("home-vo2max-single")
    }
}
