package app.fit100companion.protocol.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.SampleSessions
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.DailyRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The sync's pauses, as [Pacing] sets them. */
private val PAUSE = Pacing.PAUSE.inWholeMilliseconds
private val QUIET = Pacing.QUIET_BEFORE_FETCH.inWholeMilliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSyncTest {
    private val run = ProtocolSamples.run()
    private val treadmill = SampleSessions.treadmillRun()
    private val steps = RecordFixtures.dailyRecord(
        0x08,
        RecordFixtures.stepsHead(2015, 11, 14, 15),
        RecordFixtures.stepsItem(40, 1, 30, 2) + RecordFixtures.stepsItem(66, 2, 48, 3),
    )
    private val spo2 = RecordFixtures.minuteSeriesRecord(0x01, 2015, 11, 14, 60, byteArrayOf(30, 97, 30, 95))

    private class Setup(val link: FakeWatchLink, val watch: ScriptedWatch, val session: WatchSession, val outputs: MutableList<SyncOutput>) {
        /** The connection was gentle by every rule of the reference. */
        fun assertGentle() = assertEquals(emptyList(), WireCheck.violations(link.transcript), "freeze-safety violations")
    }

    private fun TestScope.setup(log: SyncLog? = null, ledger: SyncLedger = SyncLedger()): Setup {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 64)
        val watch = ScriptedWatch.on(link)
        return Setup(link, watch, WatchSession(link, backgroundScope, ledger, log, testScheduler.timeSource), mutableListOf())
    }

    /** A recovery that opens a fresh scripted watch for every reconnect, set up by [configure], with the sync's ledger. */
    private fun TestScope.recovery(first: Setup, opened: MutableList<Setup>, configure: (ScriptedWatch) -> Unit) = SyncRecovery {
        val previous = opened.lastOrNull() ?: first
        previous.session.close()
        setup(ledger = first.session.ledger).also { configure(it.watch); opened += it }.session
    }

    private fun sync(
        s: Setup,
        plan: List<SyncDataType> = DEFAULT_SYNC_PLAN,
        recovery: SyncRecovery? = null,
        log: SyncLog? = null,
    ) = WatchSync(s.session, ProtocolSamples.ZONE, plan, ActivityRecordParser(ProtocolSamples.CATALOG), nowMillis = { 42L }, recovery = recovery, log = log)

    /** Every request of every connection of a sync, each counted once per type. */
    private fun fetchCounts(vararg setups: Setup) = WireCheck.fetchCounts(*setups.map { it.link.transcript }.toTypedArray())

    private fun SyncReport.result(type: SyncDataType) = results.single { it.type == type }

    private fun fetchAndClose(vararg codes: Int) = codes.flatMap { listOf("fetch %02x".format(it), "close %02x".format(it)) }

    /** The history phase's stored-day fetch and close of each code, `00 <code> 00 00 00` and `01 <code> 00 00 00`. */
    private fun stored(vararg codes: Int) = codes.flatMap { listOf("fetch %02x stored".format(it), "close %02x stored".format(it)) }

    /** The daily codes of the default plan, in plan order: the history phase's types. */
    private val dailyCodes = DEFAULT_SYNC_PLAN.filter { it.daily }.map { it.code }.toIntArray()

    /** A plan of workouts and tracks only: no daily type, so no history phase. */
    private val workouts = listOf(SyncDataType.TRAINING, SyncDataType.GPS)

    /** [session] moved [days] days earlier, its track with it. */
    private fun earlier(session: app.fit100companion.model.TrainingSession, days: Long) = session.copy(
        startEpochSecond = session.startEpochSecond - days * 86_400,
        endEpochSecond = session.endEpochSecond?.minus(days * 86_400),
        gpsTrack = session.gpsTrack?.let { it.copy(startEpochSecond = it.startEpochSecond - days * 86_400) },
    )

    @Test
    fun `a full round announces, then fetches and closes each type one after the other`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.records[0x01] = listOf(spo2)
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        s.watch.records[0x05] = listOf(RecordFixtures.gpsRecord(run.gpsTrack!!))
        val progress = mutableListOf<SyncProgress>()
        val report = sync(s).run({ progress += it }) { s.outputs += it }

        assertTrue(report.finished)
        assertEquals(DEFAULT_SYNC_PLAN, report.synced)
        assertEquals(DEFAULT_SYNC_PLAN, progress.filterIsInstance<SyncProgress.Round>().map { it.type })
        assertEquals(DEFAULT_SYNC_PLAN.filter { it.daily }.map { SyncProgress.History(it, 0) }, progress.filterIsInstance<SyncProgress.History>())
        assertEquals(0, report.reconnects)
        assertEquals(
            listOf("announce") + fetchAndClose(*DEFAULT_SYNC_PLAN.map { it.code }.toIntArray()) + stored(*dailyCodes),
            syncLog(s.link.requests),
            "the round, then each daily type's stored days, here none",
        )
        val announced = s.link.requests.first().payload
        assertEquals(listOf(0x08, 0x04, 0x05, 0x07, 0x03, 0x01), (0 until DEFAULT_SYNC_PLAN.size).map { announced[it * 5].toInt() }, "sleep is announced as 0x07")

        val daily = s.outputs.filterIsInstance<SyncOutput.Daily>().filter { !it.stored }.associateBy { it.type }
        assertEquals(106, assertIs<DailyRecord.Activity>(daily.getValue(SyncDataType.STEPS).records.single()).day.steps)
        assertEquals(95, assertIs<DailyRecord.Health>(daily.getValue(SyncDataType.SPO2).records.single()).day.spo2!!.latestPercent)
        assertEquals(listOf(DailyRecord.Empty), daily.getValue(SyncDataType.SLEEP).records, "an empty answer is not a failure")
        assertContentEquals(steps.copyOfRange(25, steps.size), daily.getValue(SyncDataType.STEPS).raw.single().bytes.copyOfRange(25, steps.size))

        val training = s.outputs.filterIsInstance<SyncOutput.Sessions>().single { it.type == SyncDataType.TRAINING }
        assertEquals(listOf(run.copy(gpsTrack = null)), training.sessions.map { it.session })
        val gps = s.outputs.filterIsInstance<SyncOutput.Sessions>().single { it.type == SyncDataType.GPS }
        assertEquals(listOf(run), gps.sessions.map { it.session }, "the run again, now with its track")
        assertEquals(listOf(RawRecordKind.ACTIVITY, RawRecordKind.GPS), gps.sessions.single().raw.map { it.kind })
        assertTrue(s.outputs.all { it.failures.isEmpty() })

        assertEquals(DEFAULT_SYNC_PLAN.associate { it.code to 1 }, fetchCounts(s), "each type asked exactly once in the round")
        assertEquals(dailyCodes.associateWith { 1 }, WireCheck.storedFetchCounts(s.link.transcript), "each daily type's stored days asked once: the watch had none")
        assertEquals(List(4) { HistoryResult.Outcome.DRAINED }, report.history.map { it.outcome })
        assertFalse(report.moreWaiting)
        assertEquals(1862L, report.dataHeldBytes, "the data-held indicator of the announcement answer")
        s.assertGentle()
    }

    @Test
    fun `the workouts and their tracks are asked for right after steps`() {
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.GPS), DEFAULT_SYNC_PLAN.take(3))
    }

    @Test
    fun `exchanges never overlap and keep the quiet times`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        sync(s, listOf(SyncDataType.STEPS, SyncDataType.SPO2)).run { }
        val gaps = s.link.requestTimes.zipWithNext { a, b -> b - a }
        assertTrue(gaps.all { it >= PAUSE }, "every request at least the pause after the previous: $gaps")
        s.assertGentle()
    }

    @Test
    fun `a sleep the watch never answers is closed once, settled as none, and the workouts after it still sync`() = runTest {
        val s = setup()
        // The order of the earlier build, where sleep came before the workouts.
        val oldOrder = listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.HEART_RATE, SyncDataType.SPO2, SyncDataType.TRAINING, SyncDataType.GPS)
        s.watch.records[0x08] = listOf(steps)
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        s.watch.records[0x05] = listOf(RecordFixtures.gpsRecord(run.gpsTrack!!))
        s.watch.silentFetch += 0x07
        val report = sync(s, oldOrder).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        val sleep = assertIs<TypeResult.Synced>(report.result(SyncDataType.SLEEP))
        assertTrue(sleep.empty && sleep.silent)
        assertEquals(1, sleep.attempts)
        assertEquals(
            listOf("announce") + fetchAndClose(0x08, 0x07, 0x03, 0x01, 0x04, 0x05) + stored(0x08, 0x07, 0x03, 0x01),
            syncLog(s.link.requests),
            "the silent type gets one close and is not asked again in the round",
        )
        assertEquals(HistoryResult.Outcome.SILENT, report.history.single { it.type == SyncDataType.SLEEP }.outcome)
        assertEquals(HistoryResult.Outcome.DRAINED, report.history.single { it.type == SyncDataType.HEART_RATE }.outcome, "one silence does not end the phase")
        assertEquals(listOf(run), s.outputs.filterIsInstance<SyncOutput.Sessions>().single { it.type == SyncDataType.GPS }.sessions.map { it.session })
        assertEquals(SessionState.Ready, s.session.state.value)
        s.assertGentle()
    }

    @Test
    fun `empty workouts and tracks are asked once with flag 0, and a silent sleep is not asked again in the round`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.silentFetch += 0x07
        val opened = mutableListOf<Setup>()
        val report = sync(s, recovery = recovery(s, opened) { }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(0, report.reconnects)
        assertTrue(opened.isEmpty(), "no fresh connection for types the watch holds none of")
        assertEquals(listOf("announce") + fetchAndClose(0x08, 0x04, 0x05, 0x07, 0x03, 0x01) + stored(*dailyCodes), syncLog(s.link.requests))
        assertTrue(s.link.requests.none { it.frameId == V3Frame.FRAME_ID_SYNC && it.payload[1].toInt() in setOf(0x04, 0x05) && it.payload[2].toInt() != 0 }, "never flag 1 for workouts or tracks")
        assertTrue(report.results.filter { it.type != SyncDataType.STEPS }.all { assertIs<TypeResult.Synced>(it).empty })
        assertTrue("sleep: not answered (nothing within 15s; one blind close)" in report.summary, report.summary)
        assertFalse("the watch sent none" in report.line(report.result(SyncDataType.SLEEP)), "an unanswered type is never reported as none recorded")
    }

    @Test
    fun `a type that stalls mid-transfer still gets a reconnect and a second attempt`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        val night = RecordFixtures.sleepRecord(java.time.LocalDateTime.of(2015, 11, 13, 23, 0), List(300) { 2 to 1 }, today = 1)
        // The first frame of the night arrives, then the link drops.
        s.link.responder = { request ->
            if (request.frameId == V3Frame.FRAME_ID_SYNC && request.payload[0].toInt() == 0 && request.payload[1].toInt() == 0x07) {
                send(RecordFixtures.framesFor(night, contentPerFrame = 150).first(), chunkSize = 64)
                drop()
            } else {
                s.watch.answer(request)
            }
        }
        val opened = mutableListOf<Setup>()
        val report = sync(s, recovery = recovery(s, opened) { it.records[0x07] = listOf(night) }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(2, report.reconnects, "one to go on after the lost link, one for the second attempt")
        assertEquals(listOf("announce") + fetchAndClose(0x03, 0x01), syncLog(opened[0].link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x07), syncLog(opened[1].link.requests), "no stored days after a round that needed fresh connections")
        val sleep = assertIs<TypeResult.Synced>(report.result(SyncDataType.SLEEP))
        assertEquals(2, sleep.attempts)
        assertFalse(sleep.empty)
        assertTrue(report.history.all { it.outcome == HistoryResult.Outcome.NOT_RUN && it.reason == "the round needed a fresh connection" }, report.history.toString())
        assertTrue(report.moreWaiting, "the stored days wait for the next sync")
    }

    @Test
    fun `when the watch stops answering after a silent type, that type gets its second attempt too`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.silentFetch += setOf(0x07, 0x03)
        val opened = mutableListOf<Setup>()
        val report = sync(s, recovery = recovery(s, opened) { }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(2, report.reconnects)
        assertEquals(listOf("announce") + fetchAndClose(0x01), syncLog(opened[0].link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x07, 0x03), syncLog(opened[1].link.requests))
        assertEquals(2, report.result(SyncDataType.SLEEP).attempts)
        assertFalse(assertIs<TypeResult.Synced>(report.result(SyncDataType.SLEEP)).silent)
    }

    @Test
    fun `stalls in a row are met with a fresh connection and the stalled types get a second attempt`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        // The first connection stops answering after steps.
        s.watch.silentFetch += setOf(0x04, 0x05, 0x07, 0x03, 0x01)
        val opened = mutableListOf<Setup>()
        val report = sync(s, recovery = recovery(s, opened) { it.records[0x04] = listOf(RecordFixtures.activityRecord(treadmill)) }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(2, report.reconnects)
        assertEquals(listOf("announce") + fetchAndClose(0x08, 0x04, 0x05), syncLog(s.link.requests), "two stalls, then nothing more on this link")
        assertEquals(listOf("announce") + fetchAndClose(0x07, 0x03, 0x01), syncLog(opened[0].link.requests), "the rest on a fresh connection")
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x05), syncLog(opened[1].link.requests), "one more attempt at each stalled type")
        assertEquals(mapOf(0x08 to 1, 0x04 to 2, 0x05 to 2, 0x07 to 1, 0x03 to 1, 0x01 to 1), fetchCounts(s, *opened.toTypedArray()))
        (listOf(s) + opened).forEach { it.assertGentle() }
        assertEquals(SyncDataType.entries.filter { it in DEFAULT_SYNC_PLAN }.toSet(), report.synced.toSet())
        assertEquals(2, report.result(SyncDataType.TRAINING).attempts)
        assertEquals(listOf(treadmill), s.outputs.filterIsInstance<SyncOutput.Sessions>().single { it.type == SyncDataType.TRAINING }.sessions.map { it.session })
    }

    @Test
    fun `a lost link is recovered, and tracks that came before their workouts are joined once the workouts arrive`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.link.responder = { request ->
            if (request.frameId == V3Frame.FRAME_ID_SYNC && request.payload[0].toInt() == 0 && request.payload[1].toInt() == 0x04) drop() else s.watch.answer(request)
        }
        val opened = mutableListOf<Setup>()
        val report = sync(s, recovery = recovery(s, opened) {
            it.records[0x04] = listOf(RecordFixtures.activityRecord(run))
            it.records[0x05] = listOf(RecordFixtures.gpsRecord(run.gpsTrack!!))
        }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce", "fetch 08", "close 08", "fetch 04"), syncLog(s.link.requests), "no close on a link that is gone")
        assertEquals(listOf("announce") + fetchAndClose(0x05, 0x07, 0x03, 0x01), syncLog(opened[0].link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x04), syncLog(opened[1].link.requests))
        val early = s.outputs.filterIsInstance<SyncOutput.Sessions>().first { it.type == SyncDataType.GPS }
        assertEquals(1, early.unmatchedTracks.size, "the track waits for its workout")
        val late = s.outputs.last()
        assertIs<SyncOutput.Sessions>(late)
        assertEquals(SyncDataType.GPS, late.type)
        assertEquals(listOf(run), late.sessions.map { it.session }, "the run with its track")
    }

    @Test
    fun `without a way to reconnect a lost link ends the sync and the rest is reported as not reached`() = runTest {
        val s = setup()
        s.link.responder = { request -> if (request.frameId == 0x0005) send(V3Frame(0x0005, 0, byteArrayOf(0))) else drop() }
        val report = sync(s).run { s.outputs += it }
        assertTrue("link lost" in report.result(SyncDataType.STEPS).let { assertIs<TypeResult.Failed>(it).reason })
        assertTrue(report.results.drop(1).all { it is TypeResult.NotReached })
        assertTrue("cannot reconnect" in report.stopReason!!)
        assertEquals(2, s.link.requests.size)
    }

    @Test
    fun `an unconfirmed close keeps the data and the sync goes on`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.silentClose += 0x08
        val report = sync(s, listOf(SyncDataType.STEPS, SyncDataType.SLEEP)).run { s.outputs += it }
        val stepsResult = assertIs<TypeResult.Synced>(report.result(SyncDataType.STEPS))
        assertFalse(stepsResult.closeConfirmed)
        assertTrue(report.finished)
        // The stored steps' close goes unconfirmed too: no close on doubt, the history phase ends there.
        assertEquals(listOf("announce") + fetchAndClose(0x08, 0x07) + stored(0x08), syncLog(s.link.requests))
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.STEPS), s.outputs.map { it.type })
        assertEquals(listOf(HistoryResult.Outcome.FAILED, HistoryResult.Outcome.NOT_RUN), report.history.map { it.outcome })
    }

    @Test
    fun `an unanswered announcement stops before any fetch`() = runTest {
        val s = setup()
        s.watch.answerAnnouncement = false
        val report = sync(s).run { s.outputs += it }
        assertTrue(report.results.all { it is TypeResult.NotReached })
        assertTrue("start of the sync" in report.stopReason!!)
        assertEquals(listOf("announce"), syncLog(s.link.requests))
    }

    @Test
    fun `a type that keeps the link busy past its budget is cut off, closed once the watch is quiet, and the next type follows`() = runTest {
        val s = setup()
        s.watch.frameDelayMillis = 2_000
        // 31 frames, one every 2 s: the stream outlasts the budget and ends a few seconds after it.
        s.watch.queued[0x08] = ArrayDeque(listOf(longSteps(464)))
        val report = sync(s, listOf(SyncDataType.STEPS, SyncDataType.SLEEP)).run { s.outputs += it }
        assertEquals(listOf("announce") + fetchAndClose(0x08, 0x07, 0x08) + stored(0x08, 0x07), syncLog(s.link.requests), "the cut type gets its one more attempt at the end")
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.STEPS), s.outputs.filter { (it as? SyncOutput.Daily)?.stored != true }.map { it.type })
        assertTrue("announces" in s.outputs.first().failures.single().reason, "what arrived of the cut answer is kept raw: ${s.outputs.first().failures.single().reason}")
        assertEquals(2, report.result(SyncDataType.STEPS).attempts)
        s.assertGentle()
    }

    @Test
    fun `a type whose answer never ends cannot be closed, so the round goes on over a fresh connection`() = runTest {
        val s = setup()
        s.watch.frameDelayMillis = 2_000
        s.watch.queued[0x08] = ArrayDeque(listOf(longSteps(1_500)))
        val opened = mutableListOf<Setup>()
        val report = sync(s, listOf(SyncDataType.STEPS, SyncDataType.SLEEP), recovery = recovery(s, opened) { it.records[0x08] = listOf(steps) }).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce", "fetch 08"), syncLog(s.link.requests), "nothing written into a stream that never pauses, not even the close")
        assertEquals(listOf("announce") + fetchAndClose(0x07), syncLog(opened[0].link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x08), syncLog(opened[1].link.requests), "the cut type's one more attempt")
        (listOf(s) + opened).forEach { it.assertGentle() }
    }

    @Test
    fun `a workout that arrived before the user stopped is saved before the one close`() = runTest {
        val s = setup()
        // One byte more than the header declares: the answer can only end by 3 s of quiet.
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run) + byteArrayOf(0))
        val round = async { sync(s, workouts).run { s.outputs += it } }
        // The answer is in after 1.5 s of quiet and 20 ms; the user stops during the 3 s that complete it.
        advanceTimeBy(1_500 + 20 + 1_000)
        s.session.abort()
        val report = round.await()

        assertTrue(report.stoppedByUser)
        assertEquals(listOf(run.copy(gpsTrack = null)), s.outputs.filterIsInstance<SyncOutput.Sessions>().flatMap { it.sessions }.map { it.session })
        assertEquals(listOf("announce", "fetch 04", "close 04"), syncLog(s.link.requests), "saved, then the one closing write")
        assertTrue("were saved" in assertIs<TypeResult.Failed>(report.result(SyncDataType.TRAINING)).reason)
        s.assertGentle()
    }

    @Test
    fun `every record is saved before the close that hands it over`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.records[0x01] = listOf(spo2)
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        s.watch.records[0x05] = listOf(RecordFixtures.gpsRecord(run.gpsTrack!!))
        // What had been written to the watch when each output was saved.
        val writtenAtSave = mutableListOf<List<String>>()
        val report = sync(s).run { output ->
            writtenAtSave += syncLog(s.link.requests)
            s.outputs += output
        }

        assertTrue(report.finished, report.summary)
        assertEquals(DEFAULT_SYNC_PLAN.size + dailyCodes.size, writtenAtSave.size, "one save per fetch: each type of the round, then each daily type's empty stored answer")
        writtenAtSave.forEach { written ->
            assertTrue(written.last().startsWith("fetch "), "saved while its fetch was the last request, before its close: $written")
        }
        val log = syncLog(s.link.requests)
        log.withIndex().filter { it.value.startsWith("close ") }.forEach { (i, close) ->
            assertEquals(close.replace("close ", "fetch "), log[i - 1], "a close follows its own fetch, whose record was saved in between")
            assertTrue(writtenAtSave.any { it.size == i }, "the record of '$close' was saved before it went out")
        }
        s.assertGentle()
    }

    @Test
    fun `a record that could not be saved is not closed, and the sync ends before anything else is written`() = runTest {
        val s = setup()
        s.watch.records[0x08] = listOf(steps)
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        val report = sync(s).run { output ->
            if (output.type == SyncDataType.TRAINING) error("disk full")
            s.outputs += output
        }

        assertFalse(report.finished)
        assertEquals(listOf("announce") + fetchAndClose(0x08) + "fetch 04", syncLog(s.link.requests), "no close for the workout, and nothing after it")
        val failed = assertIs<TypeResult.Failed>(report.result(SyncDataType.TRAINING))
        assertTrue("failed: IllegalStateException: disk full; not closed, so the watch keeps it" in failed.reason, failed.reason)
        assertTrue(report.history.all { it.outcome == HistoryResult.Outcome.NOT_RUN }, "no history phase after a failed save")
        assertTrue(report.results.drop(2).all { it is TypeResult.NotReached })
    }

    @Test
    fun `a workout that arrived before the user stopped and could not be saved gets no close at all`() = runTest {
        val s = setup()
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        val round = async { sync(s, workouts).run { error("disk full") } }
        advanceTimeBy(1_500 + 20 + 1_000)
        s.session.abort()
        val report = round.await()

        assertFalse(report.finished)
        assertEquals(listOf("announce", "fetch 04"), syncLog(s.link.requests), "not even the one closing write of a stop")
        assertTrue("disk full" in assertIs<TypeResult.Failed>(report.result(SyncDataType.TRAINING)).reason)
    }

    @Test
    fun `a link lost while the watch settles after a stall is met with a fresh connection`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x04
        val opened = mutableListOf<Setup>()
        val round = async { sync(s, listOf(SyncDataType.TRAINING, SyncDataType.STEPS), recovery = recovery(s, opened) { it.records[0x08] = listOf(steps) }).run { s.outputs += it } }
        advanceTimeBy(1_500 + 15_000 + 750 + 1_000) // inside the 4 s after the blind close
        s.link.drop()
        val report = round.await()

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce", "fetch 04", "close 04"), syncLog(s.link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x08), syncLog(opened[0].link.requests))
        assertEquals(listOf("announce") + fetchAndClose(0x04), syncLog(opened[1].link.requests), "the stalled type's one more attempt")
    }

    @Test
    fun `a silent sleep whose closing write the lost link prevented gets its one more attempt`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x07
        val opened = mutableListOf<Setup>()
        val round = async { sync(s, listOf(SyncDataType.SLEEP, SyncDataType.STEPS), recovery = recovery(s, opened) { it.records[0x08] = listOf(steps) }).run { s.outputs += it } }
        advanceTimeBy(QUIET + 15_000 + PAUSE / 2) // inside the pause before the blind close
        s.link.drop()
        val report = round.await()

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce", "fetch 07"), syncLog(s.link.requests), "no close on a lost link")
        assertEquals(listOf("announce") + fetchAndClose(0x07), syncLog(opened[1].link.requests))
        assertEquals(2, report.result(SyncDataType.SLEEP).attempts)
    }

    @Test
    fun `a type the first pass could not ask does not keep a stalled type from its one more attempt`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x04
        val opened = mutableListOf<Setup>()
        val round = async { sync(s, workouts, recovery = recovery(s, opened) { it.records[0x04] = listOf(RecordFixtures.activityRecord(run)) }).run { s.outputs += it } }
        advanceTimeBy(QUIET + 15_000 + PAUSE + 4_000 + QUIET / 2) // in the quiet before the GPS fetch
        s.link.drop()
        val report = round.await()

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce", "fetch 04", "close 04"), syncLog(s.link.requests), "GPS was never written")
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x05), syncLog(opened.last().link.requests))
        assertEquals(2, report.result(SyncDataType.TRAINING).attempts)
    }

    @Test
    fun `each workout fetch has its own 60 s, so a queue of slow answers is not cut short`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val s = setup(log)
        // Each workout takes about 21 s: its answer after 8 s, 3 s to complete it, its close answer
        // after 8 s more. Three would not fit into one 60 s shared by the whole drain.
        s.watch.frameDelayMillis = 8_000
        s.watch.contentPerFrame = Int.MAX_VALUE
        val queue = List(6) { i -> earlier(run, i + 1L).copy(gpsTrack = null) }
        s.watch.stored[0x04] = ArrayDeque(queue.map(RecordFixtures::activityRecord))
        val report = sync(s, listOf(SyncDataType.TRAINING), log = log).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(mapOf(0x04 to 6), fetchCounts(s))
        assertEquals(queue.map { it.startEpochSecond }, s.outputs.filterIsInstance<SyncOutput.Sessions>().flatMap { it.sessions }.map { it.session.startEpochSecond })
        assertFalse(report.moreWaiting)
        assertTrue(s.watch.stored.getValue(0x04).isEmpty(), "every workout acknowledged")
        s.assertGentle()
    }

    /** A steps record of [items] items, which the scripted watch sends in frames of 150 content bytes. */
    private fun longSteps(items: Int) =
        RecordFixtures.dailyRecord(0x08, RecordFixtures.stepsHead(2015, 11, 14, 15), (1..items).fold(ByteArray(0)) { acc, i -> acc + RecordFixtures.stepsItem(i % 60_000, 0, 1, 16) })

    @Test
    fun `aborting stops the round and closes the running type`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x08
        val round = async { sync(s).run { s.outputs += it } }
        advanceTimeBy(5_000)
        s.session.abort()
        val report = round.await()
        assertEquals("stopped by the user", report.stopReason)
        assertTrue(report.stoppedByUser)
        assertEquals(listOf("announce", "fetch 08", "close 08"), syncLog(s.link.requests))
    }

    @Test
    fun `aborting while the watch settles after a stall sends nothing more`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x08
        val round = async { sync(s).run { s.outputs += it } }
        advanceTimeBy(1_500 + 15_000 + 750 + 1_000)
        s.session.abort()
        val report = round.await()
        assertTrue(report.stoppedByUser)
        assertEquals(listOf("announce", "fetch 08", "close 08"), syncLog(s.link.requests))
    }

    @Test
    fun `unreadable training records and unknown layouts are kept raw`() = runTest {
        val s = setup()
        val broken = RecordFixtures.activityRecord(run).also { it[28] = 13 }
        val otherLayout = RecordFixtures.activityRecord(treadmill).also { it[18] = 74 }
        s.watch.stored[0x04] = ArrayDeque(listOf(broken, otherLayout))
        sync(s, listOf(SyncDataType.TRAINING)).run { s.outputs += it }
        val outputs = s.outputs.map { it as SyncOutput.Sessions }
        assertEquals(emptyList(), outputs.flatMap { it.sessions })
        val failures = outputs.flatMap { it.failures }
        assertEquals(2, failures.size)
        assertTrue("invalid start time" in failures[0].reason, failures[0].reason)
        assertEquals("training head of 74 bytes has no known layout", failures[1].reason)
        assertEquals(RawRecordKind.ACTIVITY, failures[1].raw.kind)
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x04), syncLog(s.link.requests), "one record per fetch, the second because the close said the watch holds more")
    }

    @Test
    fun `training answers under the other codes are decoded by their head layout`() = runTest {
        val s = setup()
        s.watch.records[0x04] = listOf(RecordFixtures.realTimeActivityRecord(SampleSessions.yoga(), dataType = 0x0E))
        sync(s, listOf(SyncDataType.TRAINING)).run { s.outputs += it }
        val session = (s.outputs.single() as SyncOutput.Sessions).sessions.single().session
        assertEquals(0x0E, session.recordFormat.dataType)
        assertEquals(SampleSessions.yoga().summary, session.summary)
    }

    @Test
    fun `the data answer's has-next byte is not read, only the close answer's`() = runTest {
        // The data answer carries 1 where the watch always writes 0; the close answer says 0.
        val s = setup()
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run).also { it[24] = 1 })
        val report = sync(s, listOf(SyncDataType.TRAINING)).run { }
        assertEquals(listOf("announce") + fetchAndClose(0x04), syncLog(s.link.requests))
        assertFalse(report.moreWaiting)

        // A daily type whose close says has next 1 is not asked again in the round: its stored
        // days are the history phase's.
        val d = setup()
        d.watch.records[0x08] = listOf(steps)
        d.watch.stored[0x08] = ArrayDeque(listOf(RecordFixtures.stepsRecord(java.time.LocalDate.of(2015, 11, 13), listOf(RecordFixtures.stepsItem(5, 1, 4, 1)))))
        val daily = sync(d, listOf(SyncDataType.STEPS)).run { }
        assertTrue(assertIs<TypeResult.Synced>(daily.result(SyncDataType.STEPS)).moreWaiting, "its close answer said has next 1")
        assertEquals(listOf("announce") + fetchAndClose(0x08) + stored(0x08), syncLog(d.link.requests))
        assertEquals(listOf("2015-11-13"), daily.history.single().records)
        d.assertGentle()
    }

    @Test
    fun `the diagnostic log shows every command, every answer and exactly where and why a type stalled`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val s = setup(log)
        s.watch.records[0x08] = listOf(steps)
        s.watch.silentFetch += 0x04
        val report = sync(s, listOf(SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.HEART_RATE), log = log).run { }
        val text = log.render(ProtocolSamples.ZONE, listOf("header line"))
        val lines = text.lines()

        assertEquals("header line", lines.first())
        assertTrue(lines.any { it.endsWith("sync: plan steps, training, heart rate") }, text)
        assertTrue(lines.any { "> fetch steps: frame id 0x0004" in it && "payload 5 B: 00 08 01 00 00" in it }, text)
        assertTrue(lines.any { "-> write" in it && "33 da ad da ad" in it }, "raw bytes written")
        assertTrue(lines.any { "<- notify" in it }, "raw bytes notified")
        assertTrue(lines.any { "[answer frame 1]" in it }, "decoded answer frames")
        assertTrue(lines.any { "< fetch steps: 1 frame(s)" in it }, text)
        assertTrue(lines.any { "~ fetch training: quiet for 15s" in it }, text)
        assertTrue(lines.any { "x fetch training: 'fetch training' timed out after 0 frame(s)" in it }, text)
        assertTrue(lines.any { "close training (closing write, no answer awaited)" in it }, text)
        assertTrue(lines.any { "type training: stalled" in it }, text)
        assertTrue(lines.any { "recovery: letting the watch settle" in it }, text)
        assertTrue(lines.any { "type heart rate: synced" in it }, "the type after the stall ran")
        assertTrue(lines.any { "> fetch training (one more attempt): frame id 0x0004" in it }, text)
        assertTrue(lines.any { "training: failed after 2 attempt(s)" in it }, text)
        assertTrue(lines.any { "> event acknowledgement" in it } || s.session.acknowledgedEvents == 0)
        assertTrue(lines.any { "type steps: close answered, has next 0" in it }, text)
        assertTrue(lines.any { "history: not run: the round did not finish" in it }, text)
        assertTrue(lines.drop(3).all { Regex("""^\d\d:\d\d:\d\d\.\d{3}  (\+ *\d+ ms| {9})  .+""").matches(it) || it.isEmpty() }, text)
        assertFalse(report.finished)
    }

    @Test
    fun `the empty training and GPS answers the watch sent on 2015-11-15 are recognised, kept raw and logged in full`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val s = setup(log)
        s.watch.records[0x04] = listOf(SyntheticSync.training.record())
        s.watch.records[0x05] = listOf(SyntheticSync.gps.record())
        val report = sync(s, listOf(SyncDataType.TRAINING, SyncDataType.GPS), log = log).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x05), syncLog(s.link.requests), "an empty answer is done: never asked again differently")
        listOf(SyncDataType.TRAINING, SyncDataType.GPS).forEach { type ->
            val result = assertIs<TypeResult.Synced>(report.result(type))
            assertTrue(result.empty, "$type: the watch sent none")
            assertEquals(1, result.records)
        }
        assertEquals("training: synced (the watch sent none); gps: synced (the watch sent none)", report.summary)

        val outputs = s.outputs.filterIsInstance<SyncOutput.Sessions>()
        assertTrue(outputs.all { it.sessions.isEmpty() && it.failures.isEmpty() }, "an empty answer is neither a session nor a failure")
        assertEquals(listOf(1, 1), outputs.map { it.emptyAnswers.size }, "every empty answer is kept raw")
        // The scripted watch echoes the request's sequence; from the operation byte on, the bytes are the watch's.
        val captured = SyntheticSync.training.record()
        assertContentEquals(captured.copyOfRange(11, captured.size), outputs.first().emptyAnswers.single().bytes.copyOfRange(11, captured.size))

        val text = log.render(ProtocolSamples.ZONE)
        assertTrue("record training, 137 B (type 0x04, today flag 0, 0 item(s), head 112 B, detail 0 B): empty" in text, text)
        assertTrue("record gps, 46 B (type 0x05, today flag 0, 0 item(s), head 21 B, detail 0 B): empty" in text, text)
        val full = text.lines().single { it.endsWith("record bytes: " + SyncLog.hex(outputs.first().emptyAnswers.single().bytes, Int.MAX_VALUE)) }
        assertTrue(full.endsWith(SyncLog.hex(captured.copyOfRange(11, captured.size), Int.MAX_VALUE)), "every byte of the training answer")
        assertFalse("asking once more" in text, text)
    }

    @Test
    fun `while the close answer says the watch holds more, workouts are fetched again, each closed first`() = runTest {
        val s = setup()
        s.watch.stored[0x04] = ArrayDeque(listOf(RecordFixtures.activityRecord(run), RecordFixtures.activityRecord(treadmill)))
        val report = sync(s, listOf(SyncDataType.TRAINING)).run { s.outputs += it }

        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x04), syncLog(s.link.requests), "each answer closed before the next fetch")
        assertEquals(listOf(0x04 to 1, 0x04 to 0), s.watch.acknowledged.map { it.code to it.hasNext }, "has next 1 after the first, 0 after the last")
        assertEquals(listOf(run.copy(gpsTrack = null), treadmill), s.outputs.flatMap { (it as SyncOutput.Sessions).sessions }.map { it.session })
        val result = assertIs<TypeResult.Synced>(report.result(SyncDataType.TRAINING))
        assertEquals(2, result.records)
        assertFalse(result.moreWaiting)
        s.assertGentle()
    }

    @Test
    fun `follow-up fetches stop when the watch repeats a workout, when an answer is empty, or at the limit`() = runTest {
        // The watch says has next 1, but serves the workout it already sent: it did not drop it.
        val repeating = setup()
        repeating.watch.hasNextWhileQueued += 0x04
        repeating.watch.queued[0x04] = ArrayDeque(List(3) { RecordFixtures.activityRecord(run) })
        val repeated = sync(repeating, listOf(SyncDataType.TRAINING)).run { }
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x04), syncLog(repeating.link.requests), "the same workout twice ends it, after its close")

        // The watch says has next 1, but its answer is empty.
        val empty = setup()
        empty.watch.hasNextWhileQueued += 0x04
        empty.watch.queued[0x04] = ArrayDeque(listOf(RecordFixtures.activityRecord(run), SyntheticSync.training.record(), RecordFixtures.activityRecord(treadmill)))
        sync(empty, listOf(SyncDataType.TRAINING)).run { }
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x04), syncLog(empty.link.requests), "an empty answer ends it")

        // The round's follow-ups, then the history phase's cap: what is left stays on the watch.
        val endless = setup()
        val asked = 1 + Pacing.MAX_FOLLOW_UPS + Pacing.MAX_STORED_RECORDS
        endless.watch.stored[0x04] = ArrayDeque(List(asked + 2) { i -> RecordFixtures.activityRecord(earlier(run, i + 1L)) })
        val report = sync(endless, listOf(SyncDataType.TRAINING)).run { }
        assertEquals(listOf("announce") + fetchAndClose(*IntArray(asked) { 0x04 }), syncLog(endless.link.requests))
        assertEquals(HistoryResult.Outcome.CAPPED, report.history.single().outcome)
        assertTrue(report.moreWaiting, "the watch still holds more")
        assertEquals(2, endless.watch.stored.getValue(0x04).size, "what was not fetched stays on the watch")
        assertTrue(repeated.finished)
        endless.assertGentle()
    }

    // A plan of workouts and tracks only: no daily type, so no history phase unless the round leaves a queue.

    @Test
    fun `a plan of workouts and tracks asks for nothing else, decodes the workout and joins its track`() = runTest {
        val s = setup()
        s.watch.records[0x04] = listOf(RecordFixtures.activityRecord(run))
        s.watch.records[0x05] = listOf(RecordFixtures.gpsRecord(run.gpsTrack!!))
        val report = sync(s, workouts).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x05), syncLog(s.link.requests))
        assertContentEquals(byteArrayOf(0x04, 0, 0, 0, 0, 0x05) + ByteArray(94), s.link.requests.first().payload, "only the two types are announced")
        assertEquals(mapOf(0x04 to 1, 0x05 to 1), fetchCounts(s))
        assertEquals(emptyList(), report.history)
        val joined = s.outputs.filterIsInstance<SyncOutput.Sessions>().filter { it.type == SyncDataType.GPS }.flatMap { it.sessions }.single().session
        assertEquals(run, joined)
        s.assertGentle()
    }

    @Test
    fun `silence about workouts is a stall, and the tracks are still asked for`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x04
        val report = sync(s, workouts).run { s.outputs += it }

        assertIs<TypeResult.Failed>(report.result(SyncDataType.TRAINING))
        assertEquals(2, report.result(SyncDataType.TRAINING).attempts)
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x05, 0x04), syncLog(s.link.requests), "one more attempt once the tracks had their turn")
        s.assertGentle()
    }

    @Test
    fun `a queue of workouts and their tracks is drained, and each track joins its own workout`() = runTest {
        val s = setup()
        val queue = List(3) { i -> earlier(run, 3L - i) }
        s.watch.stored[0x04] = ArrayDeque(queue.map { RecordFixtures.activityRecord(it) })
        s.watch.stored[0x05] = ArrayDeque(queue.map { RecordFixtures.gpsRecord(it.gpsTrack!!) })
        val report = sync(s, workouts).run { s.outputs += it }

        assertTrue(report.finished, report.summary)
        assertEquals(listOf("announce") + fetchAndClose(0x04, 0x04, 0x04, 0x05, 0x05, 0x05), syncLog(s.link.requests))
        val withTracks = s.outputs.filterIsInstance<SyncOutput.Sessions>().filter { it.type == SyncDataType.GPS }.flatMap { it.sessions }.map { it.session }
        assertEquals(queue.map { it.startEpochSecond }, withTracks.map { it.startEpochSecond })
        assertEquals(queue.map { it.gpsTrack!!.startEpochSecond }, withTracks.map { it.gpsTrack!!.startEpochSecond }, "each workout with its own track")
        assertTrue(s.outputs.filterIsInstance<SyncOutput.Sessions>().all { it.unmatchedTracks.isEmpty() })
        assertEquals(listOf(1, 1, 0, 1, 1, 0), s.watch.acknowledged.map { it.hasNext })
        s.assertGentle()
    }

    @Test
    fun `the size the watch reports in its answer to the announcement is read, reported and noted in the log`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val s = setup(log)
        s.watch.announcementAnswer = SyntheticSync.announceAnswer1811.copyOfRange(12, 17)
        val report = sync(s, listOf(SyncDataType.STEPS), log = log).run { }

        assertTrue("sync: the watch reports 1938 byte(s) of stored data" in log.render(ProtocolSamples.ZONE))
        assertEquals(1938L, report.dataHeldBytes)
    }
}
