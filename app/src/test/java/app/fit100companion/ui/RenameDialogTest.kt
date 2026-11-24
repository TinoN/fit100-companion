package app.fit100companion.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.fit100companion.TestClock
import app.fit100companion.model.SessionOverview
import app.fit100companion.ui.activities.ActivitiesViewModel
import app.fit100companion.ui.components.SessionEdit
import app.fit100companion.ui.components.SessionEditing
import app.fit100companion.ui.theme.Fit100CompanionTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The user renames a run: the real rename dialog, handing the name to the activity list's own
 * view model, which stores it in the real database; then the app shows the name everywhere.
 *
 * The dialog opens in front of an empty window, and the app takes over once it closes; that is
 * the only difference from the long press in [SessionEditUiTest]. This class keeps Robolectric's
 * default screen size: on a phone-sized one (w411dp-h891dp) Robolectric never settles while a
 * Material AlertDialog holds a text field, even a bare one with nothing of ours in it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "xxhdpi")
class RenameDialogTest {
    @get:Rule
    val compose = createComposeRule()

    private val fixture = EditFixture()
    private val syncedId = fixture.syncedId

    /** While set, the rename dialog for this session is shown instead of the app. */
    private var renaming by mutableStateOf<SessionOverview?>(null)

    @After
    fun tearDown() = fixture.close()

    private fun overview(id: String) = runBlocking { fixture.repository.observeSessions().first().single { it.id == id } }

    private fun renameThenApp(id: String, dark: Boolean = false) {
        renaming = overview(id)
        val container = fixture.container()
        // The activity list's own view model, as the list's long press uses it.
        val list = ActivitiesViewModel(container.data, TestClock, container.imports)
        compose.setContent {
            Fit100CompanionTheme(darkTheme = dark) {
                val session = renaming
                if (session == null) {
                    CompanionApp(container)
                } else {
                    SessionEditing(
                        session,
                        SessionEdit.RENAME,
                        LocalDate.now(TestClock),
                        onEdit = { if (it == null) renaming = null },
                        onRename = { list.rename(session.id, it) },
                        onDelete = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("rename-dialog").assertIsDisplayed()
    }

    private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForTitle(id: String, title: String?) = compose.waitUntil(5_000) { fixture.title(id) == title }

    private fun openActivities() {
        compose.onNodeWithTag("tab-activities").performClick()
        waitForTag("activities")
    }

    @Test
    fun `renaming names the run on every screen, and a later sync keeps the name`() {
        renameThenApp(syncedId)
        compose.onNodeWithTag("rename-field").assertTextContains("Outdoor run")
        compose.onNodeWithText("Leave empty to use “Outdoor run”.").assertIsDisplayed()
        compose.snapshotScreen("edit-rename-dialog-open")
        compose.onNodeWithTag("rename-field").performTextReplacement("  Canal loop with Anna ")
        compose.snapshotScreen("edit-rename-dialog")
        compose.onNodeWithTag("rename-save").performClick()
        waitForTitle(syncedId, "Canal loop with Anna")

        // The app, from Home to the list and the session itself.
        waitForTag("home")
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("recent-$syncedId"))
        compose.onNodeWithTag("recent-$syncedId").assertTextContains("Canal loop with Anna", substring = true)
        openActivities()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-$syncedId"))
        compose.onNodeWithTag("activity-$syncedId").assertTextContains("Canal loop with Anna", substring = true)
        compose.onNodeWithTag("activity-$syncedId").performClick()
        waitForTag("info")
        compose.onNode(hasText("Canal loop with Anna") and hasAnyAncestor(hasTestTag("info"))).assertIsDisplayed()

        // The watch hands the same run over again: the user's name stays.
        runBlocking { fixture.repository.saveSession(fixture.syncedRun.session, fixture.syncedRun.raw) }
        assertEquals("Canal loop with Anna", fixture.title(syncedId))
    }

    @Test
    fun `an emptied name gives the run its default title back`() {
        runBlocking { fixture.repository.rename(syncedId, "Canal loop") }
        renameThenApp(syncedId)
        compose.onNodeWithTag("rename-field").assertTextContains("Canal loop")
        compose.onNodeWithTag("rename-field").performTextReplacement("")
        compose.onNodeWithTag("rename-save").performClick()
        waitForTitle(syncedId, null)
        openActivities()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-$syncedId"))
        compose.onNodeWithTag("activity-$syncedId").assertTextContains("Outdoor run", substring = true)
    }

    @Test
    fun `typing the default title keeps the default title`() {
        runBlocking { fixture.repository.rename(syncedId, "Canal loop") }
        renameThenApp(syncedId)
        compose.onNodeWithTag("rename-field").performTextReplacement("Outdoor run")
        compose.onNodeWithTag("rename-save").performClick()
        waitForTitle(syncedId, null)
    }

    @Test
    fun `cancelling the rename leaves the name as it was`() {
        renameThenApp(syncedId)
        compose.onNodeWithTag("rename-field").performTextReplacement("Something else")
        compose.onNodeWithText("Cancel").performClick()
        waitForTag("home")
        assertNull(fixture.title(syncedId))
    }

    @Test
    fun `the rename dialog looks right in the dark theme`() {
        renameThenApp(syncedId, dark = true)
        compose.snapshotScreen("edit-rename-dialog-dark")
    }
}
