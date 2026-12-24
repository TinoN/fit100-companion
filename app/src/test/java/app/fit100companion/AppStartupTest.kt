package app.fit100companion

import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.TrainingRepository
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.sync.KeptRecordReplay
import app.fit100companion.sync.WatchPhase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Starts the real app with its production wiring: database, Bluetooth, the sync manager and the start-up reading of kept records. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AppStartupTest {
    @Test
    fun `the app starts with its real wiring, unpaired and in sample mode`() {
        withRunningApp {
            val container = ApplicationProvider.getApplicationContext<Fit100App>().container
            assertTrue(container.settings.sampleMode.value, "sample data until a watch is paired")
            assertNull(container.watch.state.value.paired)
            container.watch.syncNow()
            assertEquals(WatchPhase.Idle, container.watch.state.value.phase, "nothing to sync without a paired watch")
        }
    }

    @Test
    fun `at start the app brings back a saved workout whose session is gone, from its kept records`() {
        // The phone as an earlier version may have left it: the watch's records of a run are
        // kept and linked to their session, but the session row is missing.
        val context = ApplicationProvider.getApplicationContext<Fit100App>()
        val kept = listOf(
            RawWatchRecord(RawRecordKind.ACTIVITY, SyntheticRun.TRAINING_RECEIVED_AT, SyntheticRun.training),
            RawWatchRecord(RawRecordKind.GPS, SyntheticRun.GPS_RECEIVED_AT, SyntheticRun.gps),
        )
        val run = KeptRecordReplay(ZoneId.of("Europe/Berlin")).replay(kept).sessions.single()
        CompanionDatabase.open(context).run {
            runBlocking {
                TrainingRepository(this@run).saveSession(run.session, run.raw)
                sessions().delete(run.session.id)
            }
            close()
        }

        withRunningApp {
            val container = context.container
            container.settings.setSampleMode(false)
            val listed = runBlocking { withTimeout(10_000) { container.data.sessions().first { it.isNotEmpty() } } }
            assertEquals(listOf("session-1447609989"), listed.map { it.id })
            assertTrue(listed.single().hasGps)
        }
    }

    /**
     * Opens the app's screen for [block] and destroys it afterwards. A screen only finished keeps
     * its composition, loading spinner and all, and that animates again as soon as a later test in
     * the same JVM draws a frame, so the later test's main looper never comes to rest.
     */
    private fun withRunningApp(block: () -> Unit) {
        Robolectric.buildActivity(MainActivity::class.java).use {
            it.setup()
            block()
        }
    }
}
