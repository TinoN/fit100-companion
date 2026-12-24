package app.fit100companion.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.databaseContainer
import app.fit100companion.AppContainer
import app.fit100companion.TestClock
import app.fit100companion.TestZone
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.TrainingRepository
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.sync.KeptRecordReplay
import app.fit100companion.sample.SampleData
import app.fit100companion.snapshot
import app.fit100companion.sync.SyncStore
import app.fit100companion.ui.theme.Fit100CompanionTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The user renames and deletes activities, from a long press in the list and from the session
 * screen. Real database and real screens, with the synthetic run from the watch, kept records
 * and all; nothing is faked but the watch connection, which these steps never use.
 * The rename dialog itself is driven in [RenameDialogTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SessionEditUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val fixture = EditFixture()
    private val repository get() = fixture.repository
    private val syncedRun = fixture.syncedRun
    private val syncedId = fixture.syncedId
    private val olderRun = fixture.olderRun
    private val imported = fixture.imported

    @After
    fun tearDown() = fixture.close()

    private fun launch(sampleMode: Boolean = false, dark: Boolean = false) {
        val container = fixture.container(sampleMode)
        compose.setContent { Fit100CompanionTheme(darkTheme = dark) { CompanionApp(container) } }
    }

    private fun waitForTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForNoTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    private fun openActivities() {
        compose.onNodeWithTag("tab-activities").performClick()
        waitForTag("activity-$syncedId")
    }

    /** The analysis reads the run from the database, so it appears a moment after the tap. */
    private fun openSession(id: String) {
        compose.onNodeWithTag("activity-$id").performClick()
        waitForTag("info")
    }

    private fun title(id: String) = fixture.title(id)

    @Test
    fun `a long press on the user's run offers renaming and deleting it`() {
        launch()
        openActivities()
        compose.snapshot("edit-activities-list")
        compose.onNodeWithTag("activity-$syncedId")
            .assert(SemanticsMatcher("long press named") { it.config.getOrNull(SemanticsActions.OnLongClick)?.label == "Select, rename or delete" })
        compose.onNodeWithTag("activity-$syncedId").performTouchInput { longClick() }
        compose.onNodeWithTag("session-actions").assertIsDisplayed()
        compose.onNode(hasText("Outdoor run") and hasAnyAncestor(hasTestTag("session-actions"))).assertIsDisplayed()
        compose.onNode(hasText("Sun 15 Nov · 6:53 PM") and hasAnyAncestor(hasTestTag("session-actions"))).assertIsDisplayed()
        compose.onNodeWithTag("action-rename").assertIsDisplayed()
        compose.onNodeWithTag("action-delete").assertIsDisplayed()
        compose.snapshot("edit-actions-sheet")
    }

    @Test
    fun `deleting from the list asks first, then removes the run with its kept records for good`() {
        launch()
        openActivities()
        compose.onNodeWithTag("activity-$syncedId").performTouchInput { longClick() }
        compose.onNodeWithTag("action-delete").performClick()
        compose.onNodeWithTag("delete-dialog").assertIsDisplayed()
        compose.onNodeWithText("cannot be synced again", substring = true).assertIsDisplayed()
        compose.snapshotScreen("edit-delete-dialog")

        // Cancelling changes nothing.
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("delete-dialog").assertDoesNotExist()
        compose.onNodeWithTag("activity-$syncedId").assertIsDisplayed()
        assertEquals(2, runBlocking { repository.rawRecordsFor(syncedId) }.size)

        compose.onNodeWithTag("activity-$syncedId").performTouchInput { longClick() }
        compose.onNodeWithTag("action-delete").performClick()
        compose.onNodeWithTag("delete-confirm").performClick()
        waitForNoTag("activity-$syncedId")
        compose.onNodeWithTag("activity-${olderRun.id}").assertIsDisplayed()
        compose.onNodeWithTag("activity-${imported.id}").assertExists()
        compose.snapshot("edit-deleted-from-list")

        assertNull(runBlocking { repository.session(syncedId) })
        assertTrue(runBlocking { repository.rawRecordsFor(syncedId) }.isEmpty())
        assertEquals(setOf(olderRun.id, imported.id), runBlocking { repository.sessionIds() })
        assertEquals(
            listOf(RawRecordKind.ACTIVITY to olderRun.id, RawRecordKind.DAILY to null),
            runBlocking { repository.allRawRecords() }.map { it.record.kind to it.sessionId },
        )
        // Reading the kept records again, as at every start and after every sync, does not bring it back.
        runBlocking { SyncStore(repository).recoverKept(TestZone) }
        assertEquals(setOf(olderRun.id, imported.id), runBlocking { repository.sessionIds() })
    }

    @Test
    fun `the session screen offers renaming and deleting, and deleting returns to the list without the run`() {
        launch()
        openActivities()
        openSession(syncedId)
        compose.snapshot("edit-session-top")

        // Scrolled down, the top bar carries the name.
        compose.onNodeWithTag("top-bar-title").assertDoesNotExist()
        compose.onNodeWithTag("analysis").performScrollToIndex(4)
        compose.onNodeWithTag("top-bar-title").assertIsDisplayed().assertTextContains("Outdoor run")
        compose.snapshot("edit-session-scrolled")

        compose.onNodeWithTag("more").performClick()
        compose.onNodeWithTag("action-rename").assertIsDisplayed()
        compose.onNodeWithTag("action-delete").assertIsDisplayed()
        compose.snapshotScreen("edit-session-menu")
        compose.onNodeWithTag("action-delete").performClick()
        compose.onNodeWithTag("delete-confirm").performClick()

        // Back on the list, which no longer has it.
        waitForTag("activities")
        waitForNoTag("activity-$syncedId")
        compose.onNodeWithTag("activity-${olderRun.id}").assertIsDisplayed()
        assertNull(runBlocking { repository.session(syncedId) })
        assertTrue(runBlocking { repository.rawRecordsFor(syncedId) }.isEmpty())
    }

    @Test
    fun `an imported run's delete dialog says the file can be imported again`() {
        launch()
        openActivities()
        compose.onNodeWithTag("activities").performScrollToNode(hasTestTag("activity-${imported.id}"))
        compose.onNodeWithTag("activity-${imported.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("action-delete").performClick()
        compose.onNodeWithText("import its file again", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("delete-confirm").performClick()
        waitForNoTag("activity-${imported.id}")
        assertEquals(setOf(syncedId, olderRun.id), runBlocking { repository.sessionIds() })
    }

    @Test
    fun `renaming and deleting look right in the dark theme`() {
        launch(dark = true)
        openActivities()
        compose.snapshot("edit-activities-list-dark")
        compose.onNodeWithTag("activity-$syncedId").performTouchInput { longClick() }
        compose.snapshot("edit-actions-sheet-dark")
        compose.onNodeWithTag("action-delete").performClick()
        compose.snapshotScreen("edit-delete-dialog-dark")
        compose.onNodeWithText("Cancel").performClick()
        openSession(syncedId)
        compose.snapshot("edit-session-dark")
        compose.onNodeWithTag("more").performClick()
        compose.snapshotScreen("edit-session-menu-dark")
    }

    @Test
    fun `sample sessions offer no rename or delete`() {
        launch(sampleMode = true)
        compose.onNodeWithTag("tab-activities").performClick()
        val sample = SampleData.generate(LocalDateTime.now(TestClock), TestClock.zone).sessions.maxBy { it.startEpochSecond }
        waitForTag("activity-${sample.id}")
        // Without actions to offer, a long press just opens the session.
        compose.onNodeWithTag("activity-${sample.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("session-actions").assertDoesNotExist()
        waitForTag("info")
        compose.onNodeWithTag("share").assertIsDisplayed()
        compose.onNodeWithTag("more").assertDoesNotExist()
        assertEquals(3, runBlocking { repository.sessionIds() }.size)
    }
}

/**
 * The phone's data for the edit tests, in a real in-memory database: the synthetic run
 * from the watch with its two kept records, an older run with one, an imported run, and a day's
 * raw record that belongs to no session.
 */
class EditFixture {
    val db: CompanionDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CompanionDatabase::class.java).build()
    val repository = TrainingRepository(db)

    /** The synthetic workout and route, as the sync saved them: session plus raw records. */
    val syncedRun = KeptRecordReplay(TestZone).replay(
        listOf(
            RawWatchRecord(RawRecordKind.ACTIVITY, SyntheticRun.TRAINING_RECEIVED_AT, SyntheticRun.training),
            RawWatchRecord(RawRecordKind.GPS, SyntheticRun.GPS_RECEIVED_AT, SyntheticRun.gps),
        ),
    ).sessions.single()
    val syncedId = syncedRun.session.id
    val olderRun = SampleSessions.outdoorRun()
    val imported = SampleSessions.outdoorRun().let {
        it.copy(id = TrainingSession.importedIdFor(it.startEpochSecond - 86_400), startEpochSecond = it.startEpochSecond - 86_400, origin = SessionOrigin.gpx("Decathlon"))
    }

    init {
        runBlocking {
            repository.saveSession(syncedRun.session, syncedRun.raw)
            repository.saveSession(olderRun, listOf(RawWatchRecord(RawRecordKind.ACTIVITY, 1_000, ByteArray(112) { it.toByte() })))
            repository.addImported(imported)
            repository.saveUnparsed(listOf(RawWatchRecord(RawRecordKind.DAILY, 2_000, ByteArray(20) { 7 })))
        }
    }

    /** The app's objects around this database; only the watch connection and the file picker are stood in for. */
    fun container(sampleMode: Boolean = false): AppContainer {
        return databaseContainer(db, InMemorySettings(sampleMode = sampleMode))
    }

    fun title(id: String) = runBlocking { repository.session(id)?.title }

    fun close() = db.close()
}

/**
 * Saves the whole screen as a PNG under build/snapshots, with every window on it, such as a dialog
 * and its scrim, or a menu, drawn where it sits. [snapshot] sees only the app's own window.
 */
fun ComposeContentTestRule.snapshotScreen(name: String) {
    waitForIdle()
    val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
    val names = global.javaClass.getMethod("getViewRootNames").invoke(global) as Array<*>
    val windows = names.map { global.javaClass.getMethod("getRootView", String::class.java).invoke(global, it) as View }
    val screen = windows.first()
    val bitmap = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    windows.forEachIndexed { i, window ->
        val params = window.layoutParams as? WindowManager.LayoutParams
        if (i > 0 && params != null && params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
            canvas.drawColor(android.graphics.Color.argb((params.dimAmount * 255).toInt(), 0, 0, 0))
        }
        val gravity = params?.gravity ?: 0
        val x = if (gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL) (screen.width - window.width) / 2 else params?.x ?: 0
        val y = if (gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.CENTER_VERTICAL) (screen.height - window.height) / 2 else params?.y ?: 0
        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        window.draw(canvas)
        canvas.restore()
    }
    val dir = File("build/snapshots").apply { mkdirs() }
    File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
