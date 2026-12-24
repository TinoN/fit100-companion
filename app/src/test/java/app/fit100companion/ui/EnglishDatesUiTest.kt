package app.fit100companion.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fit100companion.protocol.sync.PhonePreferences
import app.fit100companion.snapshot
import app.fit100companion.testContainer
import app.fit100companion.ui.components.uiLocale
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A German phone: the app's English texts carry English date words, and nothing else changes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "de-rDE-w411dp-h891dp-xxhdpi")
class EnglishDatesUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun launch() {
        val container = testContainer()
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
    }

    /** Waits, since screens and their data arrive a moment after the tap. */
    private fun assertShown(text: String) =
        compose.waitUntil("'$text' is shown", 10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun left(day: String) = compose.onNodeWithTag("day-$day").fetchSemanticsNode().boundsInRoot.left

    private fun assertPhoneStaysGerman() {
        assertEquals("de-DE", Locale.getDefault().toLanguageTag())
        assertEquals("de-DE", PhonePreferences.ofLocale(Locale.getDefault(), uses24HourClock = true).locale.toLanguageTag())
    }

    @Test
    fun `home shows English weekday and month names`() {
        launch()
        assertShown("Sunday")
        assertShown("15 November")
        compose.snapshot("german-home")
        assertPhoneStaysGerman()
    }

    @Test
    fun `the calendar is in English with weeks from Monday`() {
        launch()
        compose.onNodeWithTag("open-calendar").performClick()
        waitForTag("day-2015-11-09")
        compose.onNodeWithText("Sunday, 15 November").assertIsDisplayed()
        assertTrue(left("2015-11-09") < left("2015-11-15"), "Monday comes first")
        compose.onNodeWithTag("calendar-previous").performClick()
        assertShown("October 2015")
        compose.snapshot("german-calendar")
        assertPhoneStaysGerman()
    }

    @Test
    fun `the activity list and its date picker are in English`() {
        launch()
        compose.onNodeWithTag("tab-activities").performClick()
        assertShown("Sat 14 Nov")
        compose.onNodeWithTag("filters").performScrollToNode(hasTestTag("filter-dates"))
        compose.onNodeWithTag("filter-dates").performClick()
        compose.onNodeWithText("Pick dates…").performClick()
        assertShown("Select dates")
        // The picker opens on the real current month.
        assertShown(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).format(LocalDate.now()))
        assertPhoneStaysGerman()
    }

    @Test
    fun `the region keeps the clock and the date order`() {
        assertEquals("en-DE", uiLocale().toLanguageTag())
    }
}
