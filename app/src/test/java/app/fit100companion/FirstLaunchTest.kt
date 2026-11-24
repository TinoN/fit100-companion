package app.fit100companion

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.PreferenceSettings
import app.fit100companion.sample.SampleData
import app.fit100companion.ui.CompanionApp
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock
import java.time.LocalDateTime
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The first start after a fresh install, as the user met it: no database file yet, every setting
 * at its default, so sample data is on until a watch is paired, on the day such a start stopped
 * the app as it opened. Only the watch, the gong and Do Not Disturb are stood in for.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class FirstLaunchTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Wednesday 18 November 2015, 15:09 in Berlin: a fresh install stopped as it opened. */
    private val crashDay: Clock = Clock.fixed(LocalDateTime.of(2015, 11, 18, 15, 9).atZone(TestZone).toInstant(), TestZone)

    private lateinit var db: CompanionDatabase
    private lateinit var settings: PreferenceSettings

    @Before
    fun freshInstall() {
        assertFalse(context.getDatabasePath(CompanionDatabase.FILE_NAME).exists(), "a fresh install has no database yet")
        db = CompanionDatabase.open(context)
        settings = PreferenceSettings(context)
        val container = databaseContainer(db, settings, clock = crashDay)
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
    }

    @After
    fun close() = db.close()

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `a fresh install opens on Home with sample data, and the sample run that stopped it shows every kilometre`() {
        assertTrue(settings.sampleMode.value, "sample data until a watch is paired")
        waitForTag("goals")
        compose.onNodeWithText("Sample data").assertIsDisplayed()
        compose.snapshot("first-launch-home")

        // The 5 km treadmill run of six days before: its last kilometre ends with the run.
        val treadmill = SampleData.ID_PREFIX + LocalDateTime.of(2015, 11, 12, 7, 30).atZone(TestZone).toEpochSecond()
        compose.onNodeWithTag("tab-activities").performClick()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-$treadmill"))
        compose.onNodeWithTag("activity-$treadmill").performClick()
        waitForTag("analysis")
        compose.onNodeWithTag("analysis").performScrollToNode(hasTestTag("split-5"))
        compose.onNodeWithTag("split-5").assertIsDisplayed()
        compose.onNodeWithTag("split-6").assertDoesNotExist()
    }

    @Test
    fun `with sample data off, every screen opens on the empty database`() {
        waitForTag("goals")
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNodeWithTag("toggle-sample").performClick()
        assertFalse(settings.sampleMode.value)

        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("export-all"))
        waitForTag("export-empty")
        compose.onNodeWithText("Nothing on this phone to export yet.").assertIsDisplayed()
        compose.onNodeWithTag("profile").performScrollToNode(hasTestTag("backup-count"))
        compose.onNodeWithTag("backup-count").assertTextContains("0 trainings")

        compose.onNodeWithTag("tab-home").performClick()
        waitForTag("home-empty")
        compose.onNodeWithText("No data yet").assertIsDisplayed()
        compose.onNodeWithTag("open-calendar").performClick()
        waitForTag("calendar-totals")
        compose.onNodeWithTag("calendar-totals").assertTextContains("No activities this month")
        compose.onNodeWithTag("calendar-previous").performClick()
        compose.onNodeWithTag("calendar-totals").assertTextContains("No activities this month")
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithTag("tab-activities").performClick()
        waitForTag("activities-empty")

        compose.onNodeWithTag("tab-meditate").performClick()
        waitForTag("meditation-stats-week")
        compose.onNodeWithTag("meditation-stats-week").assertTextContains("0 min", substring = true).assertTextContains("0 sits", substring = true)
        compose.onNodeWithTag("meditation-stats-total").assertTextContains("0 min", substring = true).assertTextContains("0 sits", substring = true)
        compose.onNodeWithTag("meditation-stats-streak").assertTextContains("0 days", substring = true)
        assertTrue(compose.onAllNodesWithText("Sample data").fetchSemanticsNodes().isEmpty())
    }
}
