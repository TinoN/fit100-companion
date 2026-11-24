package app.fit100companion.protocol.sync

import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import app.fit100companion.protocol.parse.DailyRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A Fit100 M with a backlog, synced at 15:57 on 2015-11-18: two days without a sync, two nights
 * worn, two workouts with their tracks not handed over (section 6.5 of `docs/fit100-protocol.md`).
 *
 * The watch is [ScriptedWatch.replaying] with the synthetic backlog ([SyntheticBacklog]): the
 * round's records of 15:57, the second workout a sync at 16:44 receives, the first stored day and
 * night, and further stored days, nights, heart-rate days and two tracks. Each close answer the
 * watch gives is checked byte for byte against the close answers of [SyntheticBacklog].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BacklogReplayTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val now = "2015-11-18T14:57:30Z"

    /** The watch's queues, shared by the syncs of one test, as the watch keeps them between connections. */
    private class Backlog {
        val stored = SyntheticBacklog.storedAt1557()
    }

    private fun backlog() = Backlog()

    private class Synced(val link: FakeWatchLink, val report: SyncReport, val outputs: List<SyncOutput>, val savedAt: List<Int>, val log: SyncLog) {
        val requests: List<String> get() = syncLog(link.requests)

        /** The payloads of the watch's close answers, in order. */
        val closeAnswers: List<ByteArray>
            get() = WireCheck.heard(link.transcript).mapNotNull { (it.message as? WatchMessage.Frame)?.frame }
                .filter { it.frameId == V3Frame.FRAME_ID_SYNC && it.payload[0].toInt() == 1 }.map { it.payload }

        val sessions get() = outputs.filterIsInstance<SyncOutput.Sessions>()
        val storedRecords get() = outputs.filterIsInstance<SyncOutput.Daily>().filter { it.stored }.flatMap { it.records }
    }

    private suspend fun TestScope.sync(backlog: Backlog): Synced {
        val log = SyncLog({ testScheduler.currentTime })
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 514)
        val watch = ScriptedWatch.replaying(link, ScriptedWatch.Round.SYNC_1903).apply {
            announcementAnswer = SyntheticBacklog.announceAnswer1557
            records.clear()
            records += SyntheticBacklog.todayAt1557
            stored += backlog.stored
        }
        val session = WatchSession(link, backgroundScope, SyncLedger(), log, testScheduler.timeSource)
        val info = WatchHandshake(session, Clock.fixed(Instant.parse(now), berlin)).run()
        val outputs = mutableListOf<SyncOutput>()
        val savedAt = mutableListOf<Int>()
        val nowMillis = Instant.parse(now).toEpochMilli()
        // The backlog's round leaves the trial types out; its replay asks what that round asks.
        val report = WatchSync(session, berlin, info.syncPlan.filterNot { it.trial }, nowMillis = { nowMillis }, log = log).run { output ->
            outputs += output
            savedAt += watch.acknowledged.size
        }
        return Synced(link, report, outputs, savedAt, log)
    }

    private fun pairs(code: Int, times: Int, stored: Boolean = false) =
        List(times) { listOf("fetch %02x".format(code), "close %02x".format(code)).map { if (stored) "$it stored" else it } }.flatten()

    @Test
    fun `one sync brings both workouts with their tracks, the past days and the past nights, each saved before its close`() = runTest {
        val backlog = backlog()
        val r = sync(backlog)

        assertTrue(r.report.finished, r.report.summary)
        assertEquals(
            listOf("announce") + pairs(0x08, 1) + pairs(0x04, 2) + pairs(0x05, 2) + pairs(0x07, 1) + pairs(0x03, 1) + pairs(0x01, 1) +
                pairs(0x08, 3, stored = true) + pairs(0x07, 2, stored = true) + pairs(0x03, 3, stored = true) + pairs(0x01, 1, stored = true),
            r.requests,
        )
        assertEquals(22_737L, r.report.dataHeldBytes)

        // Both workouts, each joined with its own track.
        val workouts = r.sessions.single { it.type == SyncDataType.TRAINING && it.sessions.size == 1 && it.sessions.single().session.id == "session-1447684241" }
        assertEquals(1702, workouts.sessions.single().session.summary.durationSeconds)
        val withTracks = r.sessions.filter { it.type == SyncDataType.GPS }.flatMap { it.sessions }.map { it.session }
        assertEquals(listOf("session-1447684241", "session-1447850811"), withTracks.map { it.id })
        assertTrue(withTracks.all { it.gpsTrack != null && it.gpsTrack!!.startEpochSecond == it.startEpochSecond })
        assertTrue(r.sessions.all { it.unmatchedTracks.isEmpty() })

        // The past days and nights, under their own dates.
        assertEquals(listOf("2015-11-15", "2015-11-16", "2015-11-17"), r.report.history.single { it.type == SyncDataType.STEPS }.records)
        assertEquals(listOf("2015-11-16 22:58", "2015-11-17 23:40"), r.report.history.single { it.type == SyncDataType.SLEEP }.records)
        assertEquals(listOf("2015-11-15", "2015-11-16", "2015-11-17"), r.report.history.single { it.type == SyncDataType.HEART_RATE }.records)
        val days = r.storedRecords.filterIsInstance<DailyRecord.Activity>().map { it.day }
        assertEquals(listOf("2015-11-15" to 7710L, "2015-11-16" to 1200L, "2015-11-17" to 2400L), days.map { it.date to it.steps })
        val nights = r.storedRecords.filterIsInstance<DailyRecord.Health>().mapNotNull { h -> h.day.sleep?.let { h.day.date to it.asleepMinutes } }
        assertEquals(listOf("2015-11-17" to 546, "2015-11-18" to 450), nights)
        assertFalse(r.report.moreWaiting)
        assertEquals(listOf(0, 0, 0, 0, 0), listOf(0x04, 0x05, 0x08, 0x07, 0x03).map { backlog.stored.getValue(it).size }, "every record acknowledged")

        // Saved before its close, every record: each fetch's output was handed out while the watch
        // had answered the closes of the fetches before it, and not yet its own.
        assertEquals(r.savedAt.indices.toList(), r.savedAt, "one output per fetch, each before its own close")
        assertEquals(emptyList(), WireCheck.violations(r.link.transcript), "freeze-safety violations")
    }

    @Test
    fun `the replayed watch answers each close byte for byte as the backlog says`() = runTest {
        val r = sync(backlog())
        val closes = r.closeAnswers
        // Round: steps, workout 1, workout 2, track 1, track 2, sleep, heart rate, SpO2; then the stored steps and nights.
        assertContentEquals(SyntheticBacklog.closes1557.getValue(0x08), closes[0], "steps: has next 1, past days wait")
        assertContentEquals(SyntheticBacklog.closes1557.getValue(0x04), closes[1], "the 2015-11-16 workout: has next 1")
        assertContentEquals(SyntheticBacklog.closes1644[1], closes[2], "the 2015-11-18 workout: has next 0, as at 16:44")
        assertContentEquals(SyntheticBacklog.closes1557.getValue(0x03), closes[6], "heart rate: has next 1")
        assertContentEquals(SyntheticBacklog.closes1557.getValue(0x01), closes[7], "SpO2: has next 1")
        assertContentEquals(SyntheticBacklog.closes1644[5], closes[8], "the stored 2015-11-15: has next 1")
        assertContentEquals(SyntheticBacklog.closes1644[6], closes[11], "the stored night of 2015-11-16: has next 1")
    }

    @Test
    fun `a second sync right after brings only today and empty stored answers, nothing twice`() = runTest {
        val backlog = backlog()
        sync(backlog)
        val again = sync(backlog)

        assertTrue(again.report.finished, again.report.summary)
        assertEquals(
            listOf("announce") + pairs(0x08, 1) + pairs(0x04, 1) + pairs(0x05, 1) + pairs(0x07, 1) + pairs(0x03, 1) + pairs(0x01, 1) +
                pairs(0x08, 1, stored = true) + pairs(0x07, 1, stored = true) + pairs(0x03, 1, stored = true) + pairs(0x01, 1, stored = true),
            again.requests,
        )
        assertTrue(again.sessions.all { it.sessions.isEmpty() }, "no workout handed over twice")
        assertTrue(again.storedRecords.all { it == DailyRecord.Empty }, "no stored day handed over twice")
        assertTrue(again.report.history.all { it.outcome == HistoryResult.Outcome.DRAINED && it.records.isEmpty() })
        assertEquals(listOf(0, 0, 0, 0, 0), listOf(0x04, 0x05, 0x08, 0x07, 0x03).map { backlog.stored.getValue(it).size })
        assertEquals(1, backlog.stored.getValue(0x01).size, "one empty SpO2 day per sync: an empty answer ends the type")
        assertEquals(emptyList(), WireCheck.violations(again.link.transcript), "freeze-safety violations")
    }

    @Test
    fun `the log of the sync says what came, with every date`() = runTest {
        val r = sync(backlog())
        val text = r.log.render(berlin)
        listOf(
            "type training: close answered, has next 1: the watch holds more",
            "type training: the close answer said has next 1, so the watch holds more: asking again (1 of at most 8)",
            "type training: close answered, has next 0",
            "record stored steps, 1021 B (type 0x08, today flag 0, 96 item(s), head 36 B, detail 960 B, 2015-11-15): decoded",
            "record stored sleep, 121 B (type 0x07, today flag 0, 28 item(s), head 40 B, detail 56 B, 2015-11-16 22:58): decoded",
            "history: stored steps: 3 record(s) (2015-11-15, 2015-11-16, 2015-11-17) in 3 fetches; the close answer of fetch 3 said has next 0: nothing more stored",
        ).forEach { assertTrue(it in text, "missing '$it' in\n$text") }
    }

    /** The sample run moved to 07:30 on [day] of November 2015, its track with it. */
    private fun workoutOn(day: Int): TrainingSession {
        val run = ProtocolSamples.run()
        val shift = LocalDateTime.of(2015, 11, day, 7, 30).toEpochSecond(ProtocolSamples.ZONE) - run.startEpochSecond
        return run.copy(
            startEpochSecond = run.startEpochSecond + shift,
            endEpochSecond = run.endEpochSecond?.plus(shift),
            gpsTrack = run.gpsTrack?.let { it.copy(startEpochSecond = it.startEpochSecond + shift) },
        )
    }

    @Test
    fun `workouts and tracks of many days beyond the round's follow-ups come in the history phase, each saved before its close`() = runTest {
        // Nine older workouts with their tracks, one a day from 2015-11-05 to -13, queued before
        // the backlog's two: eleven in all, more than the round's one fetch and eight follow-ups.
        val backlog = backlog()
        val older = (5..13).map(::workoutOn)
        backlog.stored.getValue(0x04).addAll(0, older.map(RecordFixtures::activityRecord))
        backlog.stored.getValue(0x05).addAll(0, older.map { RecordFixtures.gpsRecord(it.gpsTrack!!) })
        val r = sync(backlog)

        assertTrue(r.report.finished, r.report.summary)
        assertEquals(
            listOf("announce") + pairs(0x08, 1) + pairs(0x04, 9) + pairs(0x05, 9) + pairs(0x07, 1) + pairs(0x03, 1) + pairs(0x01, 1) +
                pairs(0x08, 3, stored = true) + pairs(0x04, 2) + pairs(0x05, 2) + pairs(0x07, 2, stored = true) + pairs(0x03, 3, stored = true) + pairs(0x01, 1, stored = true),
            r.requests,
            "the round drains nine of each queue; the history phase follows each close answer's has next 1 for the last two",
        )

        val training = r.report.history.single { it.type == SyncDataType.TRAINING }
        assertEquals(HistoryResult.Outcome.DRAINED, training.outcome)
        assertEquals(listOf("2015-11-16 15:30:41", "2015-11-18 13:46:51"), training.records)
        assertEquals("the close answer of fetch 2 said has next 0: nothing more stored", training.reason)
        val gps = r.report.history.single { it.type == SyncDataType.GPS }
        assertEquals(HistoryResult.Outcome.DRAINED, gps.outcome)
        assertEquals(training.records, gps.records)

        // All eleven workouts, every one with its own track, those of the history phase too.
        val withTracks = r.sessions.filter { it.type == SyncDataType.GPS }.flatMap { it.sessions }.map { it.session }
        assertEquals(11, withTracks.map { it.id }.distinct().size, withTracks.map { it.id }.toString())
        assertTrue(withTracks.all { it.hasGpsTrack }, "each with its track")
        assertTrue(r.sessions.all { it.unmatchedTracks.isEmpty() })
        assertEquals(11, withTracks.map { it.startLocal.toLocalDate() }.distinct().size, "one a day, over eleven days")

        assertFalse(r.report.moreWaiting, "nothing is left on the watch")
        assertEquals(listOf(0, 0), listOf(0x04, 0x05).map { backlog.stored.getValue(it).size }, "every workout and track acknowledged")
        assertEquals(r.savedAt.indices.toList(), r.savedAt, "one output per fetch, each before its own close")
        assertEquals(emptyList(), WireCheck.violations(r.link.transcript), "freeze-safety violations")
        val text = r.log.render(berlin)
        listOf(
            "type training: its 8 follow-ups are used up while the watch still holds more; the history phase goes on with the rest",
            "history: stored training: 2 record(s) (2015-11-16 15:30:41, 2015-11-18 13:46:51) in 2 fetches; the close answer of fetch 2 said has next 0: nothing more stored",
        ).forEach { assertTrue(it in text, "missing '$it' in\n$text") }
    }

    @Test
    fun `workout and track queues the round drained are not asked again after it`() = runTest {
        val r = sync(backlog())
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.HEART_RATE, SyncDataType.SPO2), r.report.history.map { it.type })
        assertEquals(mapOf(0x04 to 2, 0x05 to 2), WireCheck.fetchCounts(r.link.transcript).filterKeys { it == 0x04 || it == 0x05 })
    }
}
