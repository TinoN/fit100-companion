package app.fit100companion.protocol.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.SportKind
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.DailyRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The trial types, stress (`0x02`) and pool swims (`0x06`), as the round and the history phase ask
 * them: last, the same shape as the known types (stress like a daily type, swims like workouts),
 * every record saved before its close, and never a second attempt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrialTypesSyncTest {
    private val today = LocalDate.of(2015, 11, 15)
    private val nowMillis = today.atTime(18, 0).atZone(ProtocolSamples.ZONE).toInstant().toEpochMilli()
    private val plan = DEFAULT_SYNC_PLAN + SyncDataType.STRESS + SyncDataType.SWIM

    private fun stress(date: LocalDate, today: Int) =
        RecordFixtures.minuteSeriesRecord(0x02, date.year, date.monthValue, date.dayOfMonth, 480, byteArrayOf(0, 30, 30, 42, 30, 55), today)

    /** A pool swim of one 25 m length on the morning of 2015-11-1[n]; [n] tells two apart. */
    private fun swim(n: Int) = RecordFixtures.swimRecord(LocalDateTime.of(2015, 11, 10 + n, 7, 0), listOf(listOf(25, 30, 18, 48)))

    private class Setup(val link: FakeWatchLink, val watch: ScriptedWatch, val session: WatchSession) {
        val outputs = mutableListOf<SyncOutput>()
        fun requests() = syncLog(link.requests)
        fun assertGentle() = assertEquals(emptyList(), WireCheck.violations(link.transcript), "freeze-safety violations")
    }

    private fun TestScope.setup(): Setup {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = 64)
        return Setup(link, ScriptedWatch.on(link), WatchSession(link, backgroundScope, SyncLedger(), null, testScheduler.timeSource))
    }

    private suspend fun Setup.sync(): SyncReport =
        WatchSync(session, ProtocolSamples.ZONE, plan, ActivityRecordParser(ProtocolSamples.CATALOG), nowMillis = { nowMillis }).run { outputs += it }

    private val known = listOf("announce") + DEFAULT_SYNC_PLAN.flatMap { listOf("fetch %02x".format(it.code), "close %02x".format(it.code)) }

    private fun SyncReport.of(type: SyncDataType) = results.single { it.type == type }

    @Test
    fun `stress and swims come last, today's stress and every stored stress day and swim each saved before its close`() = runTest {
        val s = setup()
        s.watch.records[0x02] = listOf(stress(today, 1))
        s.watch.stored[0x02] = ArrayDeque(listOf(stress(today.minusDays(2), 0), stress(today.minusDays(1), 0)))
        s.watch.stored[0x06] = ArrayDeque(listOf(swim(1), swim(2)))
        val report = s.sync()

        assertTrue(report.finished, report.summary)
        val announced = s.link.requests.first().payload
        assertEquals(listOf(0x08, 0x04, 0x05, 0x07, 0x03, 0x01, 0x02, 0x06), plan.indices.map { announced[it * 5].toInt() })
        assertEquals(
            known + listOf("fetch 02", "close 02") + List(2) { listOf("fetch 06", "close 06") }.flatten() +
                listOf("fetch 08 stored", "close 08 stored", "fetch 07 stored", "close 07 stored", "fetch 03 stored", "close 03 stored", "fetch 01 stored", "close 01 stored") +
                List(2) { listOf("fetch 02 stored", "close 02 stored") }.flatten(),
            s.requests(),
            "swims drain in the round while the close says has next 1, stress days in the history phase",
        )
        assertTrue(s.watch.stored.getValue(0x02).isEmpty() && s.watch.stored.getValue(0x06).isEmpty(), "everything handed over")

        val stress = s.outputs.filterIsInstance<SyncOutput.Daily>().filter { it.type == SyncDataType.STRESS }
        val days = stress.flatMap { it.records }.filterIsInstance<DailyRecord.Health>().map { it.day.date to it.day.stress!!.average }
        assertEquals(listOf("2015-11-15" to 42, "2015-11-13" to 42, "2015-11-14" to 42), days)
        val swims = s.outputs.filterIsInstance<SyncOutput.Sessions>().filter { it.type == SyncDataType.SWIM }
        assertTrue(swims.all { it.failures.isEmpty() })
        val decoded = swims.flatMap { it.sessions }.map { it.session }
        assertEquals(listOf(LocalDateTime.of(2015, 11, 11, 7, 0), LocalDateTime.of(2015, 11, 12, 7, 0)), decoded.map { it.startLocal }, "each swim decoded")
        assertTrue(decoded.all { it.sport.kind == SportKind.POOL_SWIMMING && it.swim!!.lengths == 1 })
        assertTrue(swims.flatMap { it.rawRecords }.all { it.record.kind == RawRecordKind.SWIM && it.sessionId != null }, "each swim's bytes kept with its session")
        s.assertGentle()
    }

    @Test
    fun `a swim the watch sends again ends the drain`() = runTest {
        val s = setup()
        s.watch.queued[0x06] = ArrayDeque(listOf(swim(1), swim(1), swim(2)))
        s.watch.hasNextWhileQueued += 0x06
        val report = s.sync()

        assertTrue(report.finished, report.summary)
        assertEquals(2, s.requests().count { it == "fetch 06" }, "the repeat is saved and closed, and nothing more is asked")
        s.assertGentle()
    }

    @Test
    fun `a trial type the watch leaves unanswered gets its one close and no second attempt`() = runTest {
        val s = setup()
        s.watch.silentFetch += 0x02
        s.watch.silentFetch += 0x06
        val report = s.sync()

        assertEquals(1, s.requests().count { it == "fetch 02" })
        assertEquals(1, s.requests().count { it == "fetch 06" }, "a stalled swim fetch is not asked again, unlike a stalled workout")
        assertTrue(assertIs<TypeResult.Synced>(report.of(SyncDataType.STRESS)).silent)
        assertIs<TypeResult.Failed>(report.of(SyncDataType.SWIM))
        assertTrue(report.history.none { it.type == SyncDataType.STRESS && it.fetches > 0 } || report.history.isEmpty())
        s.assertGentle()
    }

    @Test
    fun `the ledger refuses a second attempt at a trial type and never reopens one`() {
        val ledger = SyncLedger()
        ledger.announced(listOf(SyncDataType.STRESS, SyncDataType.SWIM))
        ledger.fetchWritten(SyncDataType.SWIM, SyncFlag.STORED, ledger.admitFetch(SyncDataType.SWIM, SyncFlag.STORED))
        ledger.broken(SyncDataType.SWIM, SyncFlag.STORED)
        ledger.fetchWritten(SyncDataType.STRESS, SyncFlag.TODAY, ledger.admitFetch(SyncDataType.STRESS, SyncFlag.TODAY))
        ledger.unanswered(SyncDataType.STRESS, SyncFlag.TODAY)
        ledger.firstPassDone()

        assertFailsWith<RequestRefusedException> { ledger.admitFetch(SyncDataType.SWIM, SyncFlag.STORED) }
        assertEquals(false, ledger.reopen(SyncDataType.STRESS))
        assertFailsWith<RequestRefusedException> { ledger.admitFetch(SyncDataType.STRESS, SyncFlag.TODAY) }
    }
}
