package app.fit100companion.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.sync.PreferenceSyncOutcomeStore
import app.fit100companion.sync.SyncOutcome
import app.fit100companion.sync.TypeStatus
import app.fit100companion.protocol.sync.SyncDataType
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `the switches of the retired history test are removed from a phone that ran it`() {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("history_test", true).putBoolean("trial_sleep_07", false).putBoolean("trial_past_day_steps", true).putBoolean("map_tiles", true).commit()
        val settings = PreferenceSettings(context)
        assertEquals(setOf("map_tiles"), prefs.all.keys, "only the user's own settings stay")
        assertTrue(settings.mapTiles.value)
    }

    @Test
    fun `a fresh install has no GPS assist address, and one set is kept across a restart`() {
        val settings = PreferenceSettings(context)
        assertNull(settings.assistBaseUrl.value, "the app ships without a download address")
        settings.setAssistBaseUrl("https://assist.example.org/files/")
        assertEquals("https://assist.example.org/files/", settings.assistBaseUrl.value)
        assertEquals("https://assist.example.org/files/", PreferenceSettings(context).assistBaseUrl.value)
    }

    @Test
    fun `the last sync's outcome is kept across a restart, and a sync never seen to end is noted`() {
        val store = PreferenceSyncOutcomeStore(context)
        assertNull(store.load())
        assertNull(store.runningSince())
        val outcome = SyncOutcome(
            SyncOutcome.Kind.COMPLETE, 1_000, sessions = 2, days = 3, nights = 1, moreWaiting = true,
            types = listOf(TypeStatus(SyncDataType.SLEEP, TypeStatus.State.NO_ANSWER)),
        )
        store.save(outcome)
        store.started(2_000)
        val restarted = PreferenceSyncOutcomeStore(context)
        assertEquals(outcome, restarted.load())
        assertEquals(2_000L, restarted.runningSince())
        restarted.finished()
        assertNull(PreferenceSyncOutcomeStore(context).runningSince())
    }

    @Test
    fun `an outcome this version cannot read is no outcome`() {
        context.getSharedPreferences("sync_outcome", Context.MODE_PRIVATE).edit().putString("last", "{\"kind\":\"FROM_THE_FUTURE\"}").commit()
        assertNull(PreferenceSyncOutcomeStore(context).load())
        assertFalse(PreferenceSyncOutcomeStore(context).runningSince() != null)
    }
}
