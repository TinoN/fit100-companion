package app.fit100companion.protocol.sync

import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.hex
import app.fit100companion.protocol.parse.ActivityRecordParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A sync of 2015-11-23 at 16:48 (the full plan of eight types), on a fresh connection two minutes
 * after the sync that received the one workout the watch still held. Another app had collected the
 * earlier workouts first (section 10 of `docs/fit100-protocol.md`): the watch's workout, track and
 * pool-swim queues are empty. Each is answered with the watch's empty answer and a close answer
 * saying "has next" 0.
 *
 * What this pins: an empty queue is asked exactly once, with its round flag 0 (which is the stored
 * request already), and never again, neither as a follow-up in the round nor in the history
 * phase, which drains only the daily types. Asking again could not bring a workout back (rule 8).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EmptyWorkoutQueueReplayTest {
    private val today = LocalDate.of(2015, 11, 23)
    private val nowMillis = today.atTime(16, 48, 30).atZone(ProtocolSamples.ZONE).toInstant().toEpochMilli()

    /** The full plan, as the sync log names it: "steps, training, gps, sleep, heart rate, spo2, stress, swim". */
    private val fullPlan = listOf(
        SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.GPS, SyncDataType.SLEEP,
        SyncDataType.HEART_RATE, SyncDataType.SPO2, SyncDataType.STRESS, SyncDataType.SWIM,
    )

    /** The empty pool-swim answer of 16:48 (0x06, flag 0, frame seq 15): a 48-byte head with only its layout byte set, no detail. */
    private val swimEmpty1648 = hex(
        "da ad da ad 01 49 00 04 00 0f 00 00 06 00 00 00 00 00 30 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
            "02 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 " +
            "00 00 00 00 00 00 00 00 00",
    )

    /** The 16:48 empty training and GPS answers are the reference round's ones byte for byte (same sequence numbers). */
    private val trainingEmpty1648 = hex(
        "da ad da ad 01 89 00 04 00 03 00 00 04 00 00 00 00 00 70 00 " + List(117) { "00" }.joinToString(" "),
    )
    private val gpsEmpty1648 = hex("da ad da ad 01 2e 00 04 00 05 00 00 05 00 00 00 00 00 15 00 " + List(26) { "00" }.joinToString(" "))

    /** The three close answers of 16:48, whole frames as notified: "has next" (payload byte 13) 0 each. */
    private val closeAnswers1648 = mapOf(
        0x04 to hex("33 da ad da ad 01 19 00 04 00 04 00 01 04 00 00 00 00 00 70 00 00 00 00 00 00 92 03"),
        0x05 to hex("33 da ad da ad 01 19 00 04 00 06 00 01 05 00 00 00 00 00 15 00 00 00 00 00 00 25 cc"),
        0x06 to hex("33 da ad da ad 01 19 00 04 00 10 00 01 06 00 00 00 00 00 30 00 00 00 00 00 00 60 f7"),
    )

    @Test
    fun `the empty answers of 16-48 are the ones the replay suite already knows`() {
        assertContentEquals(SyntheticRecords.trainingEmpty1720, trainingEmpty1648)
        assertContentEquals(SyntheticRecords.gpsEmpty1720, gpsEmpty1648)
        assertContentEquals(SyntheticSync.closeAnswers.getValue(0x04), closeAnswers1648.getValue(0x04))
        assertContentEquals(SyntheticSync.closeAnswers.getValue(0x05), closeAnswers1648.getValue(0x05))
    }

    @Test
    fun `an empty workout, track and swim queue is asked once with flag 0, and neither followed up nor asked in the history phase`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 514)
        val watch = ScriptedWatch.on(link).apply {
            records[0x08] = listOf(RecordFixtures.stepsRecord(today, listOf(RecordFixtures.stepsItem(5250, 77, 3900, 120)), today = 1))
            records[0x04] = listOf(trainingEmpty1648)
            records[0x05] = listOf(gpsEmpty1648)
            records[0x06] = listOf(swimEmpty1648)
            closeAnswers.putAll(closeAnswers1648)
        }
        val session = WatchSession(link, backgroundScope, SyncLedger(), log, testScheduler.timeSource)
        val outputs = mutableListOf<SyncOutput>()
        val report = WatchSync(session, ProtocolSamples.ZONE, fullPlan, ActivityRecordParser(ProtocolSamples.CATALOG), nowMillis = { nowMillis }, log = log)
            .run { outputs += it }

        assertTrue(report.finished, report.summary)
        val round = listOf("announce") + listOf("08", "04", "05", "07", "03", "01", "02", "06").flatMap { listOf("fetch $it", "close $it") }
        val history = listOf("08", "07", "03", "01", "02").flatMap { listOf("fetch $it stored", "close $it stored") }
        assertEquals(round + history, syncLog(link.requests), "the 16:48 sync, request for request")

        // Each queue asked once, with flag 0, and its close answered "has next" 0.
        assertEquals(mapOf(0x04 to 1, 0x05 to 1, 0x06 to 1), WireCheck.fetchCounts(link.transcript).filterKeys { it in setOf(0x04, 0x05, 0x06) })
        val queueCloses = watch.acknowledged.filter { it.code in setOf(0x04, 0x05, 0x06) }
        assertEquals(listOf(0x04, 0x05, 0x06).map { ScriptedWatch.Acknowledged(it, 0, 0) }, queueCloses)
        assertEquals(emptyMap(), WireCheck.storedFetchCounts(link.transcript).filterKeys { it in setOf(0x04, 0x05, 0x06) })

        for (type in listOf(SyncDataType.TRAINING, SyncDataType.GPS, SyncDataType.SWIM)) {
            val result = assertIs<TypeResult.Synced>(report.results.single { it.type == type })
            assertTrue(result.empty, "$type: the watch held none")
            assertFalse(result.moreWaiting, "$type: the close answer said has next 0")
        }
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.HEART_RATE, SyncDataType.SPO2, SyncDataType.STRESS), report.history.map { it.type })
        assertFalse(report.moreWaiting)
        assertEquals(0, outputs.filterIsInstance<SyncOutput.Sessions>().sumOf { it.sessions.size })

        val lines = log.entries().map { it.text }
        assertTrue("type training: nothing more asked: an empty answer: nothing more stored" in lines, lines.joinToString("\n"))
        assertTrue("history: the round is complete; the stored records follow on this connection: steps, sleep, heart rate, spo2, stress" in lines)
        assertEquals(emptyList(), WireCheck.violations(link.transcript), "freeze-safety violations")
        assertTrue(link.transcript.filter { it.fromPhone }.all { it.bytes.size <= 244 }, "every write at most 244 bytes")
    }
}
