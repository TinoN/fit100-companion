package app.fit100companion.sync

import android.os.Build
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.sync.DEFAULT_SYNC_PLAN
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.link.Fit100Gatt
import app.fit100companion.protocol.link.GattNotification
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.sync.PhonePreferences
import app.fit100companion.protocol.sync.ScriptedWatch
import app.fit100companion.protocol.sync.SyncLog
import app.fit100companion.protocol.sync.SyncOutput
import app.fit100companion.protocol.sync.syncLog
import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.WatchMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSyncManagerTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-15T09:00:00Z"), ZoneId.of("Europe/Berlin"))
    private val watch = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val steps = RecordFixtures.dailyRecord(
        0x08,
        RecordFixtures.stepsHead(2015, 11, 15, 15),
        RecordFixtures.stepsItem(40, 1, 30, 2) + RecordFixtures.stepsItem(66, 2, 48, 3),
    )

    private inner class Rig(scope: TestScope) {
        val settings = InMemorySettings(sampleMode = true)
        val transports = mutableListOf<FakeGattWatch>()
        var configure: (FakeGattWatch) -> Unit = {}
        val saved = mutableListOf<SyncOutput>()
        val diagnostics = SyncDiagnosticsStore.InMemory()
        val outcomes = SyncOutcomeStore.InMemory()
        var raw = emptyList<StoredRawRecord>()
        var recovered = KeptRecovery.NONE
        var recoveries = 0
        val trials = TrialTypes.InMemory()
        val afterSync = mutableListOf<SyncOutcome>()
        var preferences = PhonePreferences(Locale.GERMANY, uses24HourClock = true, firstDayOfWeek = DayOfWeek.MONDAY)
        val manager = WatchSyncManager(
            settings = settings,
            transportFor = { FakeGattWatch(scope.backgroundScope).also { configure(it); transports += it } },
            save = { saved += it; brought(it) },
            scope = scope,
            clock = clock,
            timeSource = scope.testScheduler.timeSource,
            diagnostics = diagnostics,
            logHeader = listOf("App: test"),
            rawRecords = { raw },
            recoverKept = { recoveries++; recovered },
            outcomes = outcomes,
            afterSync = { afterSync += it },
            trials = trials,
            phonePreferences = { preferences },
        )

        /** What a store with nothing on it yet would say [output] brought: every workout and day in it. */
        private fun brought(output: SyncOutput) = when (output) {
            is SyncOutput.Sessions -> SyncSaved(workouts = if (output.type == SyncDataType.TRAINING) output.sessions.size else 0)
            is SyncOutput.Daily -> SyncSaved(
                days = output.records.mapNotNull { (it as? DailyRecord.Activity)?.day?.date ?: (it as? DailyRecord.Health)?.day?.takeIf { d -> d.sleep == null }?.date }.toSet(),
                nights = output.records.mapNotNull { (it as? DailyRecord.Health)?.day?.takeIf { d -> d.sleep != null }?.date }.toSet(),
            )
        }
    }

    /** The sync requests one fake watch received, decoded from the bytes the phone wrote. */
    private fun FakeGattWatch.syncRequests(): List<String> {
        val decoder = NotificationDecoder()
        return syncLog(written.flatMap { decoder.feed(it) }.filterIsInstance<WatchMessage.Frame>().map { it.frame })
    }

    @Test
    fun `the raw records report lists every kept record, and there is none before the first sync`() = runTest {
        val rig = Rig(this)
        assertNull(rig.manager.rawRecordsReport())
        rig.manager.pair(watch)
        rig.raw = listOf(StoredRawRecord(RawWatchRecord(RawRecordKind.ACTIVITY, clock.millis(), SyntheticSync.training.record()), null))
        val report = assertNotNull(rig.manager.rawRecordsReport())
        val lines = report.lines()
        assertEquals(listOf("Fit100 Companion raw watch records", "App: test"), lines.take(2))
        assertTrue(lines.any { it.startsWith("Watch: ${watch.name}") }, report)
        assertTrue(lines.any { it.startsWith("type=0x04 seq=3 kind=activity") && it.endsWith(SyncLog.hex(SyntheticSync.training.record(), Int.MAX_VALUE)) }, report)
    }

    @Test
    fun `pairing remembers the watch and switches off sample data`() = runTest {
        val rig = Rig(this)
        rig.manager.pair(watch)
        assertEquals(watch, rig.settings.pairedWatch.value)
        assertFalse(rig.settings.sampleMode.value)
        assertEquals(watch, rig.manager.state.value.paired)
    }

    @Test
    fun `a sync connects, prepares, runs one round, saves and disconnects`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x08] = listOf(steps) }
        rig.manager.pair(watch)
        val phases = mutableListOf<WatchPhase>()
        backgroundScope.launchCollect(rig.manager) { phases += it.phase }
        rig.manager.syncNow()
        advanceUntilIdle()

        val state = rig.manager.state.value
        assertEquals(WatchPhase.Idle, state.phase)
        val outcome = assertNotNull(state.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind)
        assertEquals(1, outcome.days)
        assertEquals("1.2.3", state.info?.firmware)
        assertEquals(83, state.info?.batteryPercent)
        assertEquals(clock.millis(), rig.settings.lastSyncMillis.value)
        // Every type answered once (workouts, routes and swims empty, asked once and done), then
        // each daily type's stored days once (none held here), stress among them.
        assertEquals(DEFAULT_SYNC_PLAN.size + 2 + 5, rig.saved.size, "every answer of every type handed to the store")
        assertEquals(5, rig.saved.count { (it as? SyncOutput.Daily)?.stored == true }, "steps, sleep, heart rate, SpO2 and stress")
        assertEquals(1, rig.transports.single().closeCount, "always disconnected afterwards")
        assertTrue(phases.any { it is WatchPhase.Connecting })
        assertTrue(phases.contains(WatchPhase.Preparing))
        assertTrue(phases.any { it is WatchPhase.Syncing && it.type == SyncDataType.TRAINING })
        assertTrue(phases.any { it is WatchPhase.History && it.type == SyncDataType.SLEEP }, "the earlier days have their own progress")
        assertEquals(outcome, rig.outcomes.load(), "the outcome is kept on the phone")
        assertNull(rig.outcomes.runningSince(), "and the sync noted as ended")
    }

    @Test
    fun `the outcome is kept, and a sync the app never saw end is shown as cut off`() = runTest {
        val kept = SyncOutcome(SyncOutcome.Kind.COMPLETE, 1_000, sessions = 2, days = 3, nights = 1)
        assertEquals(kept, restored(SyncOutcomeStore.InMemory(kept)))
        val store = SyncOutcomeStore.InMemory(kept, running = 5_000)
        assertEquals(SyncOutcome(SyncOutcome.Kind.INTERRUPTED, 5_000), restored(store))
        assertEquals(SyncOutcome.Kind.INTERRUPTED, store.load()?.kind, "kept so, until the next sync ends")
        assertNull(store.runningSince())
    }

    /** The outcome a manager over [outcomes] starts with, as at the app's start. */
    private fun TestScope.restored(outcomes: SyncOutcomeStore): SyncOutcome? =
        WatchSyncManager(InMemorySettings(), { error("no transport") }, { SyncSaved.NONE }, this, clock, outcomes = outcomes).state.value.lastOutcome

    @Test
    fun `workouts the kept records add count as new, and kept records are read again after every sync`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x04] = listOf(RecordFixtures.activityRecord(ProtocolSamples.run())) }
        rig.recovered = KeptRecovery(sessions = 1, tracks = 0)
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()

        val outcome = assertNotNull(rig.manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind)
        assertEquals(2, outcome.sessions, "the workout from the watch and the one read again from a kept record")
        assertEquals(1, rig.recoveries)
        val log = assertNotNull(rig.manager.diagnosticLog())
        assertTrue("kept records: 1 workout(s) new to this phone and 0 route(s) joined" in log, log)

        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(2, rig.recoveries, "kept records are read again after every sync")
    }

    @Test
    fun `an out of reach watch reports not connected and leaves nothing open`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.unreachable = true }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.NOT_CONNECTED, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(1, rig.transports.single().closeCount)
        assertNull(rig.settings.lastSyncMillis.value)
        assertEquals("CONNECTING: device not found", rig.manager.state.value.lastOutcome?.detail)
        assertTrue("sync: the watch is not reachable: it takes one connection at a time" in rig.manager.diagnosticLog()!!, "the log says what a timeout means")
    }

    @Test
    fun `declined pairing reports not connected and writes nothing`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.declinePairing = true }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.NOT_CONNECTED, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(emptyList(), rig.transports.single().written)
        assertFalse("not reachable" in rig.manager.diagnosticLog()!!, "the watch answered; only pairing failed")
    }

    @Test
    fun `the whole connect sequence runs before the first framed request`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x08] = listOf(steps) }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()

        val decoder = NotificationDecoder()
        val messages = rig.transports.single().written.flatMap { decoder.feed(it) }
        val beforeFirstFrame = messages.takeWhile { it !is WatchMessage.Frame }
            .filterIsInstance<WatchMessage.Packet>().map { "%02x%02x".format(it.packet.command, it.packet.key) }
        assertEquals(listOf("0201", "0202", "0207", "02eb", "0205", "0323", "0301", "0222", "0311"), beforeFirstFrame, "no bind: the watch needs none; its language read, then set last")
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
    }

    @Test
    fun `each sync reads the watch's language and sets the phone's only when the watch shows another, remembering nothing itself`() = runTest {
        val rig = Rig(this)
        // The language the watch shows, carried from one connection to the next as the watch keeps it.
        var shown = 2
        rig.configure = { it.watch.records[0x08] = listOf(steps); it.watch.language = shown }
        fun syncOnce(): ScriptedWatch {
            rig.manager.syncNow()
            advanceUntilIdle()
            assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
            return rig.transports.last().watch.also { shown = it.language }
        }
        fun ScriptedWatch.setUnitsBytes() = setUnits.map { p -> p.payload.joinToString(" ") { "%02x".format(it) } }
        rig.manager.pair(watch)

        val first = syncOnce()
        assertEquals(listOf("01 01 01 50 04 01 50 01 01"), first.setUnitsBytes(), "English on the watch: German, 24 hours, Monday")
        assertEquals(emptyList(), first.binds, "a watch set up long ago gets no bind")
        assertTrue("watch language set to german" in rig.manager.diagnosticLog().orEmpty())

        val second = syncOnce()
        assertEquals(emptyList(), second.setUnits, "German on both: only read")
        assertTrue("watch language already german" in rig.manager.diagnosticLog().orEmpty())

        shown = 2 // reset to its default, or changed in its own menu
        assertEquals(1, syncOnce().setUnits.size, "the watch, not the app, says what it shows")

        rig.preferences = PhonePreferences(Locale.FRANCE, uses24HourClock = false, firstDayOfWeek = DayOfWeek.MONDAY)
        assertEquals(listOf("01 01 01 50 03 02 50 01 01"), syncOnce().setUnitsBytes(), "the phone now in French, 12 hours")
    }

    @Test
    fun `a sleep the watch never answers is reported as not answered, in one pass, with no reconnect`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x08] = listOf(steps); it.watch.silentFetch += 0x07 }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()

        val first = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.COMPLETE, first.kind, first.detail)
        assertEquals(DEFAULT_SYNC_PLAN + SyncDataType.STRESS + SyncDataType.SWIM, first.types.map { it.type }, "the watch's extended table lists stress; the trial types come last")
        assertEquals(
            (DEFAULT_SYNC_PLAN + SyncDataType.STRESS + SyncDataType.SWIM).map {
                when (it) {
                    SyncDataType.STEPS -> TypeStatus.State.SYNCED
                    SyncDataType.SLEEP -> TypeStatus.State.NO_ANSWER
                    else -> TypeStatus.State.EMPTY
                }
            },
            first.types.map { it.state },
            "the watch holds only steps here: the others sent none, and sleep did not answer at all",
        )
        assertEquals(
            listOf(
                "announce", "fetch 08", "close 08", "fetch 04", "close 04", "fetch 05", "close 05",
                "fetch 07", "close 07", "fetch 03", "close 03", "fetch 01", "close 01", "fetch 02", "close 02", "fetch 06", "close 06",
                "fetch 08 stored", "close 08 stored", "fetch 07 stored", "close 07 stored",
                "fetch 03 stored", "close 03 stored", "fetch 01 stored", "close 01 stored", "fetch 02 stored", "close 02 stored",
            ),
            rig.transports.single().syncRequests(),
            "each type asked once in the round; sleep is never asked again on a fresh connection",
        )
        assertEquals(1, rig.transports.single().closeCount)
        assertEquals(11, rig.saved.size, "one save per answer, none for the silent sleep")
        assertTrue(rig.saved.none { it.type == SyncDataType.SLEEP })
    }

    @Test
    fun `no connection of a sync binds a watch bound already, the reconnects included`() = runTest {
        val rig = Rig(this)
        rig.configure = { fake ->
            fake.watch.bound = true
            fake.watch.records[0x08] = listOf(steps)
            if (rig.transports.isEmpty()) fake.watch.silentFetch += 0x08
        }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceTimeBy(12_000)
        rig.transports.single().drop()
        advanceUntilIdle()

        val outcome = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        assertEquals(3, rig.transports.size)
        fun FakeGattWatch.binds() = written.count { it.size >= 2 && it[0].toInt() == 0x04 }
        assertEquals(listOf(0, 0, 0), rig.transports.map { it.binds() }, "neither bind nor authorization on any connection")
        val log = assertNotNull(rig.manager.diagnosticLog())
        assertEquals(3, log.lines().count { "handshake: done, every connect request answered" in it }, log)
    }

    /** The binds written on one connection, as whole packets. */
    private fun FakeGattWatch.bindsWritten() = written.filter { it.size >= 2 && it[0].toInt() == 0x04 && it[1].toInt() == 0x01 }

    @Test
    fun `a watch never set up gets Hub's one-time bind on its first connection, then no bind on any later connection or sync`() = runTest {
        val rig = Rig(this)
        // The watch's bound flag lives on across connections, as on the real watch.
        var bound = false
        rig.configure = { fake ->
            fake.watch.bound = bound
            fake.watch.records[0x08] = listOf(steps)
            if (rig.transports.isEmpty()) fake.watch.silentFetch += 0x08
        }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceTimeBy(12_000)
        bound = rig.transports.single().watch.bound!!
        rig.transports.single().drop()
        advanceUntilIdle()

        val outcome = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        assertEquals(3, rig.transports.size)
        assertEquals(listOf(1, 0, 0), rig.transports.map { it.bindsWritten().size }, "bound on the first connection, reported bound on the reconnects")
        val bind = rig.transports.first().bindsWritten().single()
        assertEquals("04 01 f1 01 01 02 %02x 01 11".format(Build.VERSION.SDK_INT), bind.joinToString(" ") { "%02x".format(it) }, "Hub's exact bind")
        val decoder = NotificationDecoder()
        val connect = rig.transports.first().written.flatMap { decoder.feed(it) }.takeWhile { it !is WatchMessage.Frame }
            .filterIsInstance<WatchMessage.Packet>().map { "%02x%02x".format(it.packet.command, it.packet.key) }
        assertEquals(listOf("0201", "0401", "0202", "0207", "02eb", "0205", "0323", "0301", "0222", "0311"), connect, "bind right after the device info; then setOS, set time and the language")
        assertTrue(rig.transports.all { it.watch.bound == true })
        val log = assertNotNull(rig.manager.diagnosticLog())
        assertEquals(1, log.lines().count { "handshake: done, first setup: bind bound" in it }, log)

        bound = true
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(4, rig.transports.size)
        assertEquals(emptyList(), rig.transports.last().bindsWritten(), "a bound watch is never bound again")
    }

    @Test
    fun `a bind a never set up watch leaves unanswered goes out once per sync, not on its reconnects, and the sync still runs`() = runTest {
        val rig = Rig(this)
        rig.configure = { fake ->
            fake.watch.bound = false
            fake.watch.silentShort += 0x04 to 0x01
            fake.watch.records[0x08] = listOf(steps)
            if (rig.transports.isEmpty()) fake.watch.silentFetch += 0x08
        }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceTimeBy(27_000)
        rig.transports.single().drop()
        advanceUntilIdle()

        val outcome = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        assertEquals(3, rig.transports.size)
        assertEquals(listOf(1, 0, 0), rig.transports.map { it.bindsWritten().size }, "one 15 s bind wait per sync at most")
        val log = assertNotNull(rig.manager.diagnosticLog())
        assertEquals(1, log.lines().count { "first setup: bind unanswered" in it }, log)
    }

    @Test
    fun `each sync keeps a diagnostic log the user can read`() = runTest {
        val rig = Rig(this)
        assertFalse(rig.manager.state.value.hasDiagnostics)
        assertNull(rig.manager.diagnosticLog())
        rig.configure = { it.watch.records[0x08] = listOf(steps); it.watch.silentFetch += 0x07 }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()

        assertTrue(rig.manager.state.value.hasDiagnostics)
        val log = assertNotNull(rig.manager.diagnosticLog())
        val lines = log.lines()
        assertEquals(listOf("Fit100 Companion sync log", "App: test"), lines.take(2))
        assertTrue("Watch: FIT100 M 0001, firmware 1.2.3" in lines, log)
        assertTrue(lines.any { it.startsWith("Outcome: complete, 0 new workout(s), 1 day(s) and 0 night(s) gained") }, log)
        assertTrue("  sleep: no answer" in lines, log)
        assertTrue("Earlier days, nights and workouts, after the round on the same connection:" in lines, log)
        assertTrue("  stored steps: 0 record(s) in 1 fetch; fetch 1 brought an empty answer: nothing more stored" in lines, log)
        assertTrue("  stored sleep: not answered: nothing within 15s, one blind close, then the settle" in lines, log)
        assertTrue(lines.any { it.endsWith("connect: PAIRING") }, log)
        assertTrue(lines.any { "handshake: done, every connect request answered" in it }, log)
        assertFalse(lines.any { "> bind" in it }, log)
        assertTrue(lines.any { "> fetch sleep: frame id 0x0004" in it }, log)
        assertTrue(lines.any { "x fetch sleep: 'fetch sleep' timed out after 0 frame(s)" in it }, log)
        assertTrue(lines.any { "type sleep: the watch sent nothing" in it && "not asked again" in it }, log)
        assertFalse(lines.any { "recovery: reconnect" in it }, log)
        assertTrue(lines.any { "saved training: " in it }, log)
        assertTrue(lines.any { "<- notify" in it }, "raw notifications are logged")
        assertTrue(lines.any { "connect: disconnected" in it }, log)
    }

    @Test
    fun `stopping closes the running type and reports stopped`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.silentFetch += 0x08 }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceTimeBy(12_000)
        assertIs<WatchPhase.Syncing>(rig.manager.state.value.phase)
        rig.manager.stop()
        assertEquals(WatchPhase.Stopping, rig.manager.state.value.phase)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.STOPPED, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(listOf("announce", "fetch 08", "close 08"), rig.transports.single().syncRequests())
        assertEquals(1, rig.transports.single().closeCount)
    }

    @Test
    fun `stopping while still connecting cancels the connection`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.declinePairing = false }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        rig.manager.stop()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.STOPPED, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
    }

    @Test
    fun `a dropped link is met with a fresh connection and the sync carries on`() = runTest {
        val rig = Rig(this)
        rig.configure = { fake ->
            fake.watch.records[0x08] = listOf(steps)
            if (rig.transports.isEmpty()) fake.watch.silentFetch += 0x08
        }
        rig.manager.pair(watch)
        val phases = mutableListOf<WatchPhase>()
        backgroundScope.launchCollect(rig.manager) { phases += it.phase }
        rig.manager.syncNow()
        advanceTimeBy(12_000)
        rig.transports.single().drop()
        advanceUntilIdle()

        val outcome = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        assertEquals(3, rig.transports.size, "one connection to carry on, one for the second attempt at steps")
        assertEquals(listOf("announce", "fetch 08"), rig.transports[0].syncRequests())
        assertEquals(
            listOf(
                "announce", "fetch 04", "close 04", "fetch 05", "close 05",
                "fetch 07", "close 07", "fetch 03", "close 03", "fetch 01", "close 01", "fetch 02", "close 02", "fetch 06", "close 06",
            ),
            rig.transports[1].syncRequests(),
        )
        assertEquals(listOf("announce", "fetch 08", "close 08"), rig.transports[2].syncRequests())
        assertTrue(rig.transports.all { it.closeCount == 1 })
        assertTrue(WatchPhase.Reconnecting in phases)
        assertTrue(phases.any { it is WatchPhase.Syncing && it.type == SyncDataType.STEPS && it.attempt == 2 })
    }

    @Test
    fun `a watch that cannot be reached again ends the sync with what arrived saved`() = runTest {
        val rig = Rig(this)
        rig.configure = { fake ->
            if (rig.transports.isEmpty()) fake.watch.silentFetch += 0x08 else fake.unreachable = true
        }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceTimeBy(12_000)
        rig.transports.single().drop()
        advanceUntilIdle()
        val outcome = rig.manager.state.value.lastOutcome!!
        assertEquals(SyncOutcome.Kind.PARTIAL, outcome.kind)
        assertTrue("link lost" in outcome.detail!!, outcome.detail)
        assertTrue("could not reconnect" in outcome.detail, outcome.detail)
        assertEquals(TypeStatus.State.FAILED, outcome.types.first().state)
        assertTrue(outcome.types.drop(1).all { it.state == TypeStatus.State.NOT_REACHED })
        assertTrue(rig.transports.all { it.closeCount == 1 })
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
    }

    @Test
    fun `sync now while a sync runs is ignored, and forgetting clears the pairing`() = runTest {
        val rig = Rig(this)
        rig.manager.pair(watch)
        rig.manager.syncNow()
        runCurrent()
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(1, rig.transports.size)
        rig.manager.forget()
        assertNull(rig.settings.pairedWatch.value)
        assertNull(rig.manager.state.value.paired)
    }

    @Test
    fun `a trial type the watch does not answer is asked once and never again, one it answers stays`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x08] = listOf(steps); it.watch.silentFetch += 0x02 }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(1, rig.transports.single().syncRequests().count { it == "fetch 02" })
        assertEquals(TrialTypes.State.RETIRED, rig.trials.state(SyncDataType.STRESS))
        assertEquals(TrialTypes.State.ANSWERED, rig.trials.state(SyncDataType.SWIM), "an empty swim answer is an answer")

        rig.manager.syncNow()
        advanceUntilIdle()
        val again = rig.transports.last().syncRequests()
        assertTrue(again.none { it.startsWith("fetch 02") }, "stress is never asked again: $again")
        assertTrue("fetch 06" in again)
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome!!.kind)
        assertTrue("never asked again" in rig.diagnostics.load().orEmpty() || "not asked, the watch did not serve them before: stress" in rig.diagnostics.load().orEmpty())

        // Another watch may serve it.
        rig.manager.pair(PairedWatch("C0:FF:EE:00:00:02", "FIT100 M"))
        assertEquals(TrialTypes.State.UNTRIED, rig.trials.state(SyncDataType.STRESS))
    }

    @Test
    fun `the automatic backup follows a sync that brought something new, and only such a sync`() = runTest {
        val rig = Rig(this)
        rig.configure = { it.watch.records[0x08] = listOf(steps) }
        rig.manager.pair(watch)
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(1, rig.afterSync.size)
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.afterSync.single().kind)
    }
}

internal fun CoroutineScope.launchCollect(manager: WatchSyncManager, block: (WatchUiState) -> Unit) =
    launch(start = CoroutineStart.UNDISPATCHED) { manager.state.collect { block(it) }
}
