package app.fit100companion.protocol.sync

import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.hex
import app.fit100companion.protocol.frame.V3Frame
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The whole connect and sync of the rebuilt layer, offline, against a Fit100 M as the synthetic
 * fixtures of 2015-11-15 describe it: connect answers, records, empty answers and watch events,
 * replayed by [ScriptedWatch.replaying]. The watch holds no stored day, so its close answers say
 * "has next" 0. Sleep is
 * now asked as `0x07` with flag 1, which this replay answers as empty (no night was worn). No
 * Bluetooth hardware is involved; only what crosses the fake link counts, checked by [WireCheck].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyntheticRoundReplayTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    /** Index of the sleep fetch (`00 09 00 00 00`) in [SyntheticSync.phoneWrites1720]; its blind close follows. */
    private val SLEEP_FETCH_WRITE_1720 = 16

    /** Index of the set-time write (`03 01 ...`) in [SyntheticSync.phoneWrites1720]. */
    private val SET_TIME_WRITE_1720 = 8

    private class Replay(val link: FakeWatchLink, val info: WatchInfo, val report: SyncReport, val outputs: List<SyncOutput>, val log: SyncLog) {
        val writes: List<ByteArray> get() = link.transcript.filter { it.fromPhone }.map { it.bytes }
        val requests: List<WireCheck.Request> get() = WireCheck.requests(link.transcript)
        fun result(type: SyncDataType) = report.results.single { it.type == type }
        inline fun <reified T : SyncOutput> output(type: SyncDataType): T = outputs.filterIsInstance<T>().first { it.type == type }
    }

    /** One connection to the replayed watch: the connect sequence, then the round its feature table asks for (or [plan]). */
    private suspend fun TestScope.replay(
        round: ScriptedWatch.Round,
        now: String,
        firstConnectAfterPairing: Boolean = false,
        plan: List<SyncDataType>? = null,
        configure: ScriptedWatch.() -> Unit = {},
    ): Replay {
        val log = SyncLog({ testScheduler.currentTime })
        // A phone with an MTU of 517, so the link itself would carry 514 bytes per write.
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 514)
        ScriptedWatch.replaying(link, round, firstConnectAfterPairing).configure()
        val session = WatchSession(link, backgroundScope, SyncLedger(), log, testScheduler.timeSource)
        val info = WatchHandshake(session, Clock.fixed(Instant.parse(now), berlin)).run()
        val outputs = mutableListOf<SyncOutput>()
        val nowMillis = Instant.parse(now).toEpochMilli()
        // The reference rounds leave the trial types out; their replay asks what they ask.
        val report = WatchSync(session, berlin, plan ?: info.syncPlan.filterNot { it.trial }, nowMillis = { nowMillis }, log = log).run { outputs += it }
        return Replay(link, info, report, outputs, log)
    }

    private fun Replay.assertSafe() {
        assertEquals(emptyList(), WireCheck.violations(link.transcript), "freeze-safety violations")
        assertTrue(writes.all { it.size <= 244 }, "every write at most 244 bytes, although the link carries 514")
        assertEquals(report.results.map { it.type.code }.associateWith { 1 }, WireCheck.fetchCounts(link.transcript), "each type asked exactly once in the round")
        val codes = requests.mapNotNull { it.code }.toSet()
        assertTrue(codes.none { it in setOf(0x02, 0x0D, 0x0E, 0x15) }, "never a type the watch does not serve on this protocol: $codes")
    }

    @Test
    fun `the 17-20 round writes what the confirmed-safe round wrote, sleep asked as 0x07, then only the four stored-day requests`() = runTest {
        val r = replay(ScriptedWatch.Round.SYNC_1720, SyntheticSync.SET_TIME_1720, firstConnectAfterPairing = true)

        // The connect sequence, as the watch answered it.
        assertEquals(
            WatchInfo(
                "1.2.3", 86, SyntheticSync.connectAnswers.getValue(0x02 to 0x02).copyOfRange(2, 20),
                extendedTable = SyntheticSync.connectAnswers.getValue(0x02 to 0x07).copyOfRange(2, 20),
            ),
            r.info,
        )
        assertEquals(DEFAULT_SYNC_PLAN + SyncDataType.STRESS + SyncDataType.SWIM, r.info.syncPlan, "the watch lists stress in its extended table")

        // Every byte the phone wrote is the reference round of 17:20, with sleep asked as 0x07 and flag 1 where
        // it asked 0x09 and flag 0 (same slot, same sequence numbers), and closed with an answer
        // awaited, since the watch now answers it. As Decathlon's Hub connects: no bind and no
        // wait for it (the event that came during that wait now comes during device info), every
        // event acknowledged `07 40 01`, and the clock's zone in hundredths of an hour (UTC+1 =
        // `64 00`). The reference round missed the event after the announcement; it is acknowledged
        // now, before the request after it, which with today's short pauses falls a few requests
        // into the round, so it is taken out here and checked on its own.
        val sleepFetch = V3Frame(V3Frame.FRAME_ID_SYNC, 7, byteArrayOf(0, 0x07, 1, 0, 0)).encode()
        val sleepClose = V3Frame(V3Frame.FRAME_ID_SYNC, 8, byteArrayOf(1, 0x07, 1, 0, 0)).encode()
        val ack = hex("07 40 01")
        val reference = SyntheticSync.phoneWrites1720
        val round = reference.toMutableList().apply {
            set(SLEEP_FETCH_WRITE_1720, sleepFetch)
            set(SLEEP_FETCH_WRITE_1720 + 1, sleepClose)
            set(SET_TIME_WRITE_1720, reference[SET_TIME_WRITE_1720].copyOf().also { it[14] = 0x64; it[15] = 0 })
            assertEquals("04 01 02 02 01 03", SyncLog.hex(removeAt(0)), "the bind")
            assertEquals("07 40 18 00 00 00 00 00 00 00 00 00 00 00", SyncLog.hex(removeAt(0)), "its event's echo")
            add(1, ack)
        }
        // The bind is gone and one acknowledgement moved, so the announcement is one write earlier.
        val announceWrite = SyntheticSync.ANNOUNCE_WRITE_1720 - 1
        val writes = r.writes.toMutableList()
        val announceAck = (announceWrite + 1 until writes.size).first { writes[it].contentEquals(ack) }
        assertTrue(announceAck < round.size, "the event after the announcement is acknowledged within the round")
        writes.removeAt(announceAck)
        val written = writes.take(round.size)
        round.zip(written).forEachIndexed { i, (want, wrote) ->
            if (i == announceWrite) {
                assertEquals(114, wrote.size, "the announcement")
                val announced = want.copyOf().also { it[27] = 0x07 }
                assertContentEquals(announced, wrote.copyOf(want.size), "the 40 bytes of the announcement the log kept, sleep's slot now 0x07")
            } else {
                assertContentEquals(want, wrote, "write $i: ${SyncLog.hex(want)}")
            }
        }

        // Then the history phase: each daily type's stored days once, each answered empty, so each
        // closed once and asked no more. Nothing else.
        val stored = writes.drop(round.size)
        assertEquals(
            listOf("00 08 00 00 00", "01 08 00 00 00", "00 07 00 00 00", "01 07 00 00 00", "00 03 00 00 00", "01 03 00 00 00", "00 01 00 00 00", "01 01 00 00 00"),
            stored.map { SyncLog.hex(it.copyOfRange(12, 17)) },
        )
        assertEquals((13..20).toList(), stored.map { (it[10].toInt() and 0xFF) or ((it[11].toInt() and 0xFF) shl 8) }, "the running sequence")
        assertEquals(listOf(HistoryResult.Outcome.DRAINED), r.report.history.map { it.outcome }.distinct())
        assertTrue(r.report.history.all { it.reason == "fetch 1 brought an empty answer: nothing more stored" }, r.report.history.toString())
        assertEquals(false, r.report.moreWaiting)
        r.assertSafe()
    }

    @Test
    fun `the 17-20 round syncs every type, with data decoded, empty answers done and sleep silence taken as none recorded`() = runTest {
        val r = replay(ScriptedWatch.Round.SYNC_1720, SyntheticSync.SET_TIME_1720, firstConnectAfterPairing = true)

        assertTrue(r.report.finished, r.report.summary)
        assertEquals(
            "steps: synced (1 record(s)); training: synced (the watch sent none); gps: synced (the watch sent none); " +
                "sleep: synced (the watch sent none); heart rate: synced (1 record(s)); spo2: synced (the watch sent none)",
            r.report.summary,
        )
        assertEquals(1862L, r.report.dataHeldBytes)
        assertEquals(0, r.report.reconnects)

        val steps = assertIs<DailyRecord.Activity>(r.output<SyncOutput.Daily>(SyncDataType.STEPS).records.single()).day
        assertEquals("2015-11-15", steps.date)
        assertEquals(6187, steps.steps, "the day total the head carries (h8..11 = 0x182b)")
        assertIs<DailyRecord.Health>(r.output<SyncOutput.Daily>(SyncDataType.HEART_RATE).records.single())
        listOf(SyncDataType.TRAINING, SyncDataType.GPS).forEach { type ->
            val empty = r.output<SyncOutput.Sessions>(type)
            assertTrue(empty.sessions.isEmpty() && empty.failures.isEmpty(), "$type: an empty answer is neither a session nor a failure")
            assertEquals(1, empty.emptyAnswers.size, "$type: kept raw as evidence")
        }
        assertEquals(listOf(DailyRecord.Empty), r.output<SyncOutput.Daily>(SyncDataType.SPO2).records)
        assertTrue(assertIs<TypeResult.Synced>(r.result(SyncDataType.SLEEP)).empty, "no night worn: an empty answer")

        // The records handed out are the fixture's, byte for byte, sequence numbers included:
        // the rebuilt round numbers its requests exactly as the reference round did.
        assertContentEquals(SyntheticRecords.steps1720, r.output<SyncOutput.Daily>(SyncDataType.STEPS).raw.single().bytes)
        assertContentEquals(SyntheticRecords.trainingEmpty1720, r.output<SyncOutput.Sessions>(SyncDataType.TRAINING).emptyAnswers.single().bytes)
        assertContentEquals(SyntheticRecords.gpsEmpty1720, r.output<SyncOutput.Sessions>(SyncDataType.GPS).emptyAnswers.single().bytes)
        assertContentEquals(SyntheticRecords.heartRate1720, r.output<SyncOutput.Daily>(SyncDataType.HEART_RATE).raw.single().bytes)
        assertContentEquals(SyntheticRecords.spo2Empty1720, r.output<SyncOutput.Daily>(SyncDataType.SPO2).raw.single().bytes)
        r.assertSafe()
    }

    @Test
    fun `the 19-03 round hands over the workout and its track, decoded into session-1447609989`() = runTest {
        val r = replay(ScriptedWatch.Round.SYNC_1903, "2015-11-15T18:03:00Z")

        assertTrue(r.report.finished, r.report.summary)
        assertEquals(1938L, r.report.dataHeldBytes)
        val training = r.output<SyncOutput.Sessions>(SyncDataType.TRAINING)
        val workout = training.sessions.single()
        assertContentEquals(SyntheticRun.training, workout.raw.single().bytes, "the 485-byte record, as the watch sent it")
        with(workout.session) {
            assertEquals("session-1447609989", id)
            assertEquals(LocalDateTime.of(2015, 11, 15, 18, 53, 9), startLocal)
            assertEquals(577, summary.durationSeconds)
            assertEquals(812, summary.distanceMeters)
            assertEquals(1094, summary.steps)
            assertEquals(38, summary.calories)
            assertEquals(Triple(121, 133, 82), summary.heartRate.let { Triple(it.avg, it.max, it.min) })
            assertEquals(116, series.heartRate.values.size)
            assertEquals(116, series.pace.values.size)
            assertTrue(decodeGaps.isEmpty(), decodeGaps.toString())
        }

        val joined = r.output<SyncOutput.Sessions>(SyncDataType.GPS).sessions.single()
        assertEquals("session-1447609989", joined.session.id)
        val track = joined.session.gpsTrack!!
        assertEquals(290, track.points.size)
        assertEquals(2, track.intervalSeconds)
        assertContentEquals(SyntheticRun.gps, joined.raw.last().bytes, "the 1500-byte record, as the watch sent it")
        assertEquals(workout.session.copy(gpsTrack = track), joined.session, "the same session, now with its track")

        assertTrue(assertIs<TypeResult.Synced>(r.result(SyncDataType.SLEEP)).empty, "no night worn: an empty answer, not a stall")
        assertTrue(assertIs<TypeResult.Synced>(r.result(SyncDataType.SPO2)).empty)
        r.assertSafe()
    }

    @Test
    fun `the event after the announcement is acknowledged before the next request, and the round is faster than the reference one`() = runTest {
        val r = replay(ScriptedWatch.Round.SYNC_1720, SyntheticSync.SET_TIME_1720, firstConnectAfterPairing = true)
        val kinds = r.requests.map { it.kind }
        assertEquals(WireCheck.Kind.ACK, kinds[1], "the event of the first connect after pairing is acknowledged right after device info")
        val announce = r.requests.first { it.kind == WireCheck.Kind.ANNOUNCE }
        val event = WireCheck.heard(r.link.transcript).first { it.isEvent && it.order > announce.order }
        val ack = r.requests.first { it.kind == WireCheck.Kind.ACK && it.order > event.order }
        val next = r.requests.first { it.kind != WireCheck.Kind.ACK && it.order > event.order }
        assertTrue(ack.order < next.order, "the event is acknowledged before the request after it")

        // The reference 17:20 connection ran from the bind (17:20:28.236) to the last close
        // (17:21:29.778): 61.5 s, with a 6 s bind wait, 15 s waited out for the unanswered sleep
        // code 0x09 and no acknowledgement of the announcement's event. The code before this
        // rebuild asked again with flag 1 after the empty training and GPS answers, two more
        // fetch-and-close pairs of about 5.5 s each. The rebuilt round asks nothing twice, sends no
        // bind (3 s faster than with the 3 s bind wait it had before) and gets sleep answered; each
        // acknowledgement, followed by the pause the watch needs after one, costs under 0.75 s.
        // The history phase follows: four empty stored answers, each in a second or so.
        val round = r.requests.last { !it.stored && it.kind == WireCheck.Kind.CLOSE }
        val duration = round.end - r.requests.first().at
        assertTrue(duration < 61_542 - 15_000 - 3_000, "the connect and the round took $duration ms")
        val history = r.requests.last().end - round.end
        assertTrue(history < 4 * 6_000, "the history phase took $history ms")
    }

    @Test
    fun `the replay log carries every request, answer, silence and acknowledgement`() = runTest {
        val r = replay(ScriptedWatch.Round.SYNC_1903, "2015-11-15T18:03:00Z")
        val text = r.log.render(berlin)
        listOf(
            "> device info: packet 02 01",
            "> event acknowledgement: 07 40 01, for packet 07 40: 37 00 00 00",
            "sync: the watch reports 1938 byte(s) of stored data",
            "> fetch sleep: frame id 0x0004 seq 7, payload 5 B: 00 07 01 00 00",
            "type training: close answered, has next 0",
            "history: the round is complete; the stored records follow on this connection: steps, sleep, heart rate, spo2",
            "> fetch stored steps (record 1 of at most 14): frame id 0x0004",
            "history: stored steps: 0 record(s) in 1 fetch; fetch 1 brought an empty answer: nothing more stored",
            "record training, 485 B",
            "record gps, 1500 B",
            "decoded: track of 290 point(s), one every 2 s",
        ).forEach { assertTrue(it in text, "missing '$it' in\n$text") }
        assertTrue("record bytes: " + SyncLog.hex(SyntheticRun.training, Int.MAX_VALUE) in text, "every byte of the training answer")
    }
}
