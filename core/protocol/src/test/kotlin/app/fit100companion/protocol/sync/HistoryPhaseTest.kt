package app.fit100companion.protocol.sync

import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.DailyRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The history phase (section 6.5 of `docs/fit100-protocol.md`): after a finished round, on the
 * same connection, each daily type drains the stored days or nights the watch has not handed
 * over, against a scripted watch whose queues behave like a Fit100 M with a backlog: a
 * flag-0 fetch serves the oldest record not acknowledged, the close acknowledges it, and only the
 * close answer says "has next".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryPhaseTest {
    /** The phone's day in these syncs. */
    private val today = LocalDate.of(2015, 11, 15)
    private val nowMillis = today.atTime(18, 0).atZone(ProtocolSamples.ZONE).toInstant().toEpochMilli()

    private val todaySteps = RecordFixtures.dailyRecord(0x08, RecordFixtures.stepsHead(2015, 11, 15, 15), RecordFixtures.stepsItem(40, 1, 30, 2))

    private fun day(date: LocalDate, steps: Int = 100) = RecordFixtures.stepsRecord(date, listOf(RecordFixtures.stepsItem(steps, 2, steps, 5)))
    private fun pulse(date: LocalDate) = RecordFixtures.heartRateRecord(date, listOf(58, 61, 64))
    private fun night(asleep: LocalDateTime) = RecordFixtures.sleepRecord(asleep, listOf(2 to 40, 3 to 60, 4 to 30, 2 to 200))

    private class Setup(val link: FakeWatchLink, val watch: ScriptedWatch, val session: WatchSession) {
        val outputs = mutableListOf<SyncOutput>()

        /** Each stored output with the number of closes the watch had answered when it was saved. */
        val savedAt = mutableListOf<Pair<SyncOutput.Daily, Int>>()

        fun requests() = syncLog(link.requests)
        fun assertGentle() = assertEquals(emptyList(), WireCheck.violations(link.transcript), "freeze-safety violations")
        val storedOutputs: List<SyncOutput.Daily> get() = outputs.filterIsInstance<SyncOutput.Daily>().filter { it.stored }
    }

    private fun TestScope.setup(log: SyncLog? = null): Setup {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 64)
        val watch = ScriptedWatch.on(link).apply { records[0x08] = listOf(todaySteps) }
        return Setup(link, watch, WatchSession(link, backgroundScope, SyncLedger(), log, testScheduler.timeSource))
    }

    private suspend fun Setup.sync(plan: List<SyncDataType> = DEFAULT_SYNC_PLAN, log: SyncLog? = null, save: suspend (SyncOutput) -> Unit = {}): SyncReport =
        WatchSync(session, ProtocolSamples.ZONE, plan, ActivityRecordParser(ProtocolSamples.CATALOG), nowMillis = { nowMillis }, log = log).run { output ->
            save(output)
            outputs += output
            if (output is SyncOutput.Daily && output.stored) savedAt += output to watch.acknowledged.size
        }

    private fun SyncReport.of(type: SyncDataType) = history.single { it.type == type }

    /** True when this request is a stored-day fetch or close of [code]: flag 0 for a daily type. */
    private fun V3Frame.isStored(code: Int) = frameId == V3Frame.FRAME_ID_SYNC && payload[1].toInt() == code && payload[2].toInt() == 0

    private fun stored(code: Int, times: Int = 1) = List(times) { listOf("fetch %02x stored".format(code), "close %02x stored".format(code)) }.flatten()

    private val round = listOf("announce", "fetch 08", "close 08", "fetch 04", "close 04", "fetch 05", "close 05", "fetch 07", "close 07", "fetch 03", "close 03", "fetch 01", "close 01")

    @Test
    fun `each daily type drains its stored days and nights, one per fetch, each saved before its close`() = runTest {
        val s = setup()
        s.watch.stored[0x08] = ArrayDeque(listOf(day(today.minusDays(3)), day(today.minusDays(2)), day(today.minusDays(1))))
        s.watch.stored[0x07] = ArrayDeque(listOf(night(LocalDateTime.of(2015, 11, 13, 23, 10)), night(LocalDateTime.of(2015, 11, 14, 22, 50))))
        s.watch.stored[0x03] = ArrayDeque(listOf(pulse(today.minusDays(2)), pulse(today.minusDays(1))))
        val report = s.sync()

        assertTrue(report.finished, report.summary)
        assertEquals(round + stored(0x08, 3) + stored(0x07, 2) + stored(0x03, 2) + stored(0x01), s.requests())
        assertEquals(listOf("2015-11-12", "2015-11-13", "2015-11-14"), report.of(SyncDataType.STEPS).records)
        assertEquals(listOf("2015-11-13 23:10", "2015-11-14 22:50"), report.of(SyncDataType.SLEEP).records)
        assertEquals(listOf("2015-11-13", "2015-11-14"), report.of(SyncDataType.HEART_RATE).records)
        assertEquals("the close answer of fetch 3 said has next 0: nothing more stored", report.of(SyncDataType.STEPS).reason)
        assertEquals(List(4) { HistoryResult.Outcome.DRAINED }, report.history.map { it.outcome })
        assertFalse(report.moreWaiting)

        // Each record was handed out to be saved while the watch had answered only the closes before it.
        val roundCloses = 6
        assertEquals((0 until 8).map { roundCloses + it }, s.savedAt.map { it.second }, "saved before its close, every one")
        val days = s.storedOutputs.flatMap { it.records }.filterIsInstance<DailyRecord.Activity>().map { it.day.date }
        assertEquals(listOf("2015-11-12", "2015-11-13", "2015-11-14"), days)
        val nights = s.storedOutputs.flatMap { it.records }.filterIsInstance<DailyRecord.Health>().mapNotNull { h -> h.day.sleep?.let { h.day.date } }
        assertEquals(listOf("2015-11-14", "2015-11-15"), nights, "each night under the day it ended")
        assertTrue(s.watch.stored.values.all { it.isEmpty() }, "every stored record acknowledged")
        s.assertGentle()
    }

    @Test
    fun `a stored type ends at an empty answer even when the watch says it holds more, closed as every empty answer is`() = runTest {
        val s = setup()
        val emptySpo2 = RecordFixtures.dailyRecord(0x01, ByteArray(13), ByteArray(0), today = 0)
        s.watch.stored[0x01] = ArrayDeque(listOf(emptySpo2, emptySpo2, emptySpo2))
        val report = s.sync()

        assertEquals(round + stored(0x08) + stored(0x07) + stored(0x03) + stored(0x01), s.requests())
        assertEquals(1 to 1, s.watch.acknowledged.last().let { it.code to it.hasNext }, "the close answer said has next 1")
        assertEquals("fetch 1 brought an empty answer: nothing more stored", report.of(SyncDataType.SPO2).reason)
        assertEquals(2, s.watch.stored.getValue(0x01).size)
        s.assertGentle()
    }

    @Test
    fun `a day the watch serves again, today's running day, or a date that cannot be read is saved, closed, and ends the type`() = runTest {
        val s = setup()
        val twice = day(today.minusDays(2))
        s.watch.stored[0x08] = ArrayDeque(listOf(twice, twice, day(today.minusDays(1))))
        s.watch.stored[0x03] = ArrayDeque(listOf(pulse(today.minusDays(1)), pulse(today), pulse(today.minusDays(5))))
        // A night that ended this morning is a stored night like any other; one that ends tomorrow is no night yet.
        s.watch.stored[0x07] = ArrayDeque(listOf(night(LocalDateTime.of(2015, 11, 14, 23, 0)), night(LocalDateTime.of(2015, 11, 15, 23, 30)), night(LocalDateTime.of(2015, 11, 10, 23, 0))))
        val unreadable = RecordFixtures.minuteSeriesRecord(0x01, 2015, 13, 1, 0, byteArrayOf(30, 97))
        s.watch.stored[0x01] = ArrayDeque(listOf(unreadable, RecordFixtures.minuteSeriesRecord(0x01, 2015, 11, 14, 0, byteArrayOf(30, 97))))
        val report = s.sync()

        assertEquals(round + stored(0x08, 2) + stored(0x07, 2) + stored(0x03, 2) + stored(0x01), s.requests())
        assertEquals("fetch 2 brought 2015-11-13 again: the watch repeats itself", report.of(SyncDataType.STEPS).reason)
        assertEquals("fetch 2 brought 2015-11-15 23:30, the running day: the stored sleep end here", report.of(SyncDataType.SLEEP).reason)
        assertEquals(listOf("2015-11-14 23:00", "2015-11-15 23:30"), report.of(SyncDataType.SLEEP).records)
        assertEquals("fetch 2 brought 2015-11-15, the running day: the stored heart rate end here", report.of(SyncDataType.HEART_RATE).reason)
        assertEquals("fetch 1 brought a record whose date cannot be read", report.of(SyncDataType.SPO2).reason)
        assertEquals(1, s.storedOutputs.single { it.type == SyncDataType.SPO2 }.failures.size, "the unreadable record is kept raw")
        assertEquals(listOf(1, 1, 1, 1), s.watch.stored.values.map { it.size }, "what was served was acknowledged; nothing more was asked")
        assertFalse(report.moreWaiting)
        s.assertGentle()
    }

    @Test
    fun `at most 14 stored records per type and sync, and the rest stays on the watch for the next sync`() = runTest {
        val s = setup()
        s.watch.stored[0x08] = ArrayDeque((20 downTo 1).map { day(today.minusDays(it.toLong())) })
        val report = s.sync()

        assertEquals(HistoryResult.Outcome.CAPPED, report.of(SyncDataType.STEPS).outcome)
        assertEquals(Pacing.MAX_STORED_RECORDS, report.of(SyncDataType.STEPS).records.size)
        assertEquals(HistoryResult.Outcome.DRAINED, report.of(SyncDataType.SLEEP).outcome, "the cap of one type does not end the others")
        assertTrue(report.moreWaiting)
        assertEquals(6, s.watch.stored.getValue(0x08).size, "not fetched, so not acknowledged")
        s.assertGentle()

        val next = setup().apply { watch.stored[0x08] = s.watch.stored.getValue(0x08) }
        val second = next.sync()
        assertEquals((6 downTo 1).map { today.minusDays(it.toLong()).toString() }, second.of(SyncDataType.STEPS).records)
        assertFalse(second.moreWaiting)
    }

    @Test
    fun `a stored fetch left unanswered gets one blind close and the settle, and two such silences in a row end the phase`() = runTest {
        val one = setup()
        one.watch.silentStored += 0x08
        one.watch.stored[0x07] = ArrayDeque(listOf(night(LocalDateTime.of(2015, 11, 14, 23, 0))))
        val report = one.sync()
        assertEquals(round + stored(0x08) + stored(0x07) + stored(0x03) + stored(0x01), one.requests())
        assertEquals(HistoryResult.Outcome.SILENT, report.of(SyncDataType.STEPS).outcome)
        assertEquals(listOf("2015-11-14 23:00"), report.of(SyncDataType.SLEEP).records)
        one.assertGentle()

        val two = setup()
        two.watch.silentStored += setOf(0x08, 0x07)
        val ended = two.sync()
        assertEquals(round + stored(0x08) + stored(0x07), two.requests())
        assertEquals(listOf(HistoryResult.Outcome.SILENT, HistoryResult.Outcome.SILENT, HistoryResult.Outcome.NOT_RUN, HistoryResult.Outcome.NOT_RUN), ended.history.map { it.outcome })
        assertEquals("the watch left two types in a row unanswered", ended.of(SyncDataType.SPO2).reason)
        assertTrue(ended.moreWaiting)
        two.assertGentle()
    }

    @Test
    fun `an incomplete stored record is kept raw and not closed, so the watch keeps it, and the phase ends`() = runTest {
        val s = setup()
        val big = RecordFixtures.stepsRecord(today.minusDays(1), (1..40).map { RecordFixtures.stepsItem(it, 1, it, 1) })
        s.watch.stored[0x08] = ArrayDeque(listOf(big))
        // The watch sends the first frame of the stored day only.
        s.link.responder = { request ->
            if (request.frameId == V3Frame.FRAME_ID_SYNC && request.payload[0].toInt() == 0 && request.payload[1].toInt() == 0x08 && request.payload[2].toInt() == 0) {
                send(RecordFixtures.framesFor(big, contentPerFrame = 150, firstSequence = request.sequence).first(), chunkSize = 64)
            } else {
                s.watch.answer(request)
            }
        }
        val report = s.sync()

        assertEquals(round + listOf("fetch 08 stored"), s.requests(), "no close on doubt, and nothing after it")
        assertEquals(HistoryResult.Outcome.FAILED, report.of(SyncDataType.STEPS).outcome)
        assertTrue("incomplete" in report.of(SyncDataType.STEPS).reason!!, report.of(SyncDataType.STEPS).reason)
        assertEquals(1, s.storedOutputs.single().failures.size, "what arrived is kept raw")
        assertEquals(listOf(HistoryResult.Outcome.NOT_RUN), report.history.drop(1).map { it.outcome }.distinct())
        assertTrue(report.moreWaiting)
        s.assertGentle()
    }

    @Test
    fun `a stored answer that takes longer than its 60 s is saved as far as it came and not closed`() = runTest {
        val s = setup()
        val long = RecordFixtures.stepsRecord(today.minusDays(1), (1..464).map { RecordFixtures.stepsItem(it % 60_000, 0, 1, 1) })
        s.watch.stored[0x08] = ArrayDeque(listOf(long))
        // The stored day comes one frame every 2 s: 31 frames outlast the fetch's 60 s.
        s.link.responder = { request ->
            if (request.isStored(0x08) && request.payload[0].toInt() == 0) {
                RecordFixtures.framesFor(long, contentPerFrame = 150, firstSequence = request.sequence).forEach {
                    delay(2_000)
                    send(it, chunkSize = 64)
                }
            } else {
                s.watch.answer(request)
            }
        }
        val report = s.sync()

        assertEquals(HistoryResult.Outcome.FAILED, report.of(SyncDataType.STEPS).outcome)
        assertTrue("longer than ${Pacing.TYPE_BUDGET}" in report.of(SyncDataType.STEPS).reason!!, report.of(SyncDataType.STEPS).reason)
        assertEquals(round + listOf("fetch 08 stored"), s.requests())
        assertEquals(1, s.watch.stored.getValue(0x08).size, "the watch keeps it")
    }

    @Test
    fun `no stored fetch starts once the phase's 5 minutes are used up`() = runTest {
        val s = setup()
        s.watch.stored[0x08] = ArrayDeque((14 downTo 1).map { day(today.minusDays(it.toLong())) })
        // Each stored day takes about 23.5 s: its answer after 14 s, its close answer after 9 s, and the pauses.
        s.link.responder = { request ->
            if (request.isStored(0x08)) delay(if (request.payload[0].toInt() == 0) 14_000 else 9_000)
            s.watch.answer(request)
        }
        val report = s.sync()

        val steps = report.of(SyncDataType.STEPS)
        assertEquals(HistoryResult.Outcome.OUT_OF_TIME, steps.outcome)
        assertTrue(steps.fetches in 9 until Pacing.MAX_STORED_RECORDS, "fetches: ${steps.fetches}")
        assertEquals(List(3) { HistoryResult.Outcome.NOT_RUN }, report.history.drop(1).map { it.outcome })
        assertTrue(report.moreWaiting)
        assertEquals(14 - steps.fetches, s.watch.stored.getValue(0x08).size)
        s.assertGentle()
    }

    @Test
    fun `Stop during a stored fetch writes at most one close, and nothing follows`() = runTest {
        val s = setup()
        s.watch.silentStored += 0x08
        val running = async { s.sync() }
        // Stop while the stored steps wait for their first frame.
        while (s.requests().lastOrNull() != "fetch 08 stored") advanceTimeBy(100)
        advanceTimeBy(1_000)
        assertEquals("fetch 08 stored", s.requests().last())
        s.session.abort()
        val report = running.await()

        assertEquals(round + stored(0x08), s.requests(), "the one closing write, with the stored fetch's flag 0, and nothing after it")
        assertEquals(HistoryResult.Outcome.STOPPED, report.of(SyncDataType.STEPS).outcome)
        assertTrue(report.historyStoppedByUser)
        assertEquals(listOf(HistoryResult.Outcome.NOT_RUN), report.history.drop(1).map { it.outcome }.distinct())
        assertTrue(report.finished, "the round itself was complete")
    }

    @Test
    fun `a stored day that could not be saved is not closed, so the watch keeps it`() = runTest {
        val s = setup()
        s.watch.stored[0x08] = ArrayDeque(listOf(day(today.minusDays(1))))
        val report = s.sync { output -> if (output is SyncOutput.Daily && output.stored) error("disk full") }

        assertEquals(round + listOf("fetch 08 stored"), s.requests())
        assertEquals(HistoryResult.Outcome.FAILED, report.of(SyncDataType.STEPS).outcome)
        assertTrue("saving failed: IllegalStateException: disk full" in report.of(SyncDataType.STEPS).reason!!)
        assertEquals(1, s.watch.stored.getValue(0x08).size)
    }

    @Test
    fun `Stop during a stored fetch whose records could not be saved writes no close at all`() = runTest {
        val s = setup()
        s.watch.stored[0x08] = ArrayDeque(listOf(day(today.minusDays(1))))
        s.watch.frameDelayMillis = 1_000
        // The stored day comes in several frames, the first of them a second after its fetch.
        s.watch.contentPerFrame = 10
        val running = async { s.sync { output -> if (output is SyncOutput.Daily && output.stored) error("disk full") } }
        while (s.requests().lastOrNull() != "fetch 08 stored") advanceTimeBy(100)
        advanceTimeBy(1_200)
        s.session.abort()
        val report = running.await()

        assertEquals(round + "fetch 08 stored", s.requests(), "what arrived could not be saved, so not even the one closing write")
        assertEquals(HistoryResult.Outcome.STOPPED, report.of(SyncDataType.STEPS).outcome)
        assertEquals(1, s.watch.stored.getValue(0x08).size, "the watch keeps the day")
    }

    @Test
    fun `the log names every stored record, its date and why the type asked no more`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val s = setup(log)
        s.watch.stored[0x08] = ArrayDeque(listOf(day(today.minusDays(2)), day(today.minusDays(1))))
        val report = s.sync(log = log)
        val text = log.render(ProtocolSamples.ZONE)

        listOf(
            "history: the round is complete; the stored records follow on this connection: steps, sleep, heart rate, spo2",
            "> fetch stored steps (record 1 of at most 14): frame id 0x0004",
            "payload 5 B: 00 08 00 00 00",
            "record stored steps, ",
            "2015-11-13): decoded",
            "> close stored steps: frame id 0x0004",
            "payload 5 B: 01 08 00 00 00",
            "history: stored steps: close answered, has next 1",
            "history: stored steps: 2 record(s) (2015-11-13, 2015-11-14) in 2 fetches; the close answer of fetch 2 said has next 0: nothing more stored",
        ).forEach { assertTrue(it in text, "missing '$it' in\n$text") }
        assertTrue(assertIs<SyncReport>(report).finished)
    }
}
