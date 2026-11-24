package app.fit100companion.sync

import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** One run of the daily automatic sync: only when turned on, never over a running sync, then the 48-hour reminder. */
class DailySyncTest {
    private val now = Instant.parse("2015-11-20T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val hour = 3_600_000L

    /** A watch whose sync takes a minute and, when [works], ends complete. */
    private class Watch(private val scope: CoroutineScope, private val settings: InMemorySettings, private val at: Long) : WatchController {
        val mutable = MutableStateFlow(WatchUiState(paired = settings.pairedWatch.value))
        override val state: StateFlow<WatchUiState> = mutable
        var syncs = 0
        var stops = 0
        var works = true

        override fun syncNow() {
            syncs++
            mutable.update { it.copy(phase = WatchPhase.Preparing) }
            scope.launch {
                delay(60_000)
                if (works) settings.setLastSync(at)
                mutable.update { it.copy(phase = WatchPhase.Idle) }
            }
        }

        override fun stop() {
            stops++
        }

        override fun pair(watch: PairedWatch) = Unit
        override fun forget() = Unit
        override fun diagnosticLog(): String? = null
        override suspend fun rawRecordsReport(): String? = null
    }

    private class Reminder : SyncReminder {
        val shown = mutableListOf<Long?>()
        var cleared = 0

        override fun show(lastSyncMillis: Long?) {
            shown += lastSyncMillis
        }

        override fun clear() {
            cleared++
        }
    }

    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M")

    @Test
    fun `off by default, nothing is synced and nothing reminded`() = runTest {
        val settings = InMemorySettings(sampleMode = false, pairedWatch = paired, lastSyncMillis = now.toEpochMilli() - 100 * hour)
        val watch = Watch(backgroundScope, settings, now.toEpochMilli())
        val reminder = Reminder()
        assertEquals(false, settings.dailySync.value)
        assertEquals(DailySync.Result.OFF, DailySync(settings, watch, clock, reminder) { true }.run())
        assertEquals(0, watch.syncs)
        assertEquals(emptyList(), reminder.shown)
    }

    @Test
    fun `turned on, it runs the sync and waits for its end, and a sync that worked takes the reminder back`() = runTest {
        val settings = InMemorySettings(sampleMode = false, pairedWatch = paired, lastSyncMillis = now.toEpochMilli() - 60 * hour, dailySync = true)
        val watch = Watch(backgroundScope, settings, now.toEpochMilli())
        val reminder = Reminder()
        assertEquals(DailySync.Result.SYNCED, DailySync(settings, watch, clock, reminder) { true }.run())
        assertEquals(1, watch.syncs)
        assertEquals(1, reminder.cleared)
        assertEquals(emptyList(), reminder.shown)
    }

    @Test
    fun `when no sync worked for two days, the user is reminded`() = runTest {
        val last = now.toEpochMilli() - 48 * hour
        val settings = InMemorySettings(sampleMode = false, pairedWatch = paired, lastSyncMillis = last, dailySync = true)
        val watch = Watch(backgroundScope, settings, now.toEpochMilli()).apply { works = false }
        val reminder = Reminder()
        DailySync(settings, watch, clock, reminder) { true }.run()
        assertEquals(listOf<Long?>(last), reminder.shown)
    }

    @Test
    fun `never over a running sync, and not without Bluetooth, but the reminder still follows the last sync`() = runTest {
        val settings = InMemorySettings(sampleMode = false, pairedWatch = paired, lastSyncMillis = now.toEpochMilli() - 50 * hour, dailySync = true)
        val watch = Watch(backgroundScope, settings, now.toEpochMilli())
        val reminder = Reminder()
        assertEquals(DailySync.Result.SKIPPED, DailySync(settings, watch, clock, reminder) { false }.run())
        watch.mutable.update { it.copy(phase = WatchPhase.Preparing) }
        assertEquals(DailySync.Result.SKIPPED, DailySync(settings, watch, clock, reminder) { true }.run())
        assertEquals(0, watch.syncs)
        assertEquals(2, reminder.shown.size)
    }

    @Test
    fun `without a paired watch there is nothing to sync`() = runTest {
        val settings = InMemorySettings(sampleMode = true, dailySync = true)
        val watch = Watch(backgroundScope, settings, now.toEpochMilli())
        assertEquals(DailySync.Result.NO_WATCH, DailySync(settings, watch, clock, Reminder()) { true }.run())
    }
}
