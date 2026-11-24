package app.fit100companion.protocol.sync

import app.fit100companion.protocol.assist.AssistPushOutcome
import app.fit100companion.protocol.assist.AssistTransfer
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The GPS assist push's state machine against a scripted watch, on virtual time: one piece at a
 * time, each only after the notice for the one before, every write a step of its own with the
 * pause before it, and a clean end at the first missing or refusing answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistPushTest {
    /** A watch that takes the file: it answers every step and counts the bytes it received. */
    private class Watch(
        var startError: Int = 0,
        var grantedPrn: Int = 1,
        var noticeDelay: Long = 40,
        var silentAfterPieces: Int? = null,
        var offsetShift: Int = 0,
        var endError: Int = 0,
        var gpsState: Int = 0,
    ) {
        val received = mutableListOf<Byte>()
        var pieces = 0
    }

    private fun TestScope.setup(watch: Watch, maxWriteSize: Int = 244): Pair<FakeWatchLink, WatchSession> {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = maxWriteSize)
        link.shortResponder = { packet -> answer(watch, packet) }
        return link to WatchSession(link, backgroundScope, SyncLedger(), null, testScheduler.timeSource)
    }

    private suspend fun FakeWatchLink.answer(watch: Watch, packet: ShortPacket) {
        delay(40)
        when {
            packet.command == 0x02 && packet.key == 0xA5 -> send(ShortPacket(0x02, 0xA5, byteArrayOf(watch.gpsState.toByte(), 1, 0)))
            packet.command != 0xD1 -> Unit
            packet.key == 0x01 -> send(ShortPacket(0xD1, 0x01, byteArrayOf(watch.startError.toByte())))
            packet.key == 0x05 -> send(ShortPacket(0xD1, 0x05, byteArrayOf(0, watch.grantedPrn.toByte())))
            packet.key == 0x02 -> {
                watch.pieces++
                if (watch.silentAfterPieces?.let { watch.pieces > it } == true) return
                watch.received += packet.payload.drop(1)
                delay(watch.noticeDelay)
                val offset = watch.received.size + watch.offsetShift
                send(ShortPacket(0xD1, 0x02, byteArrayOf(0, 0x11, 0x22, 0x33, 0x44) + ByteArray(4) { (offset ushr (8 * it)).toByte() }))
            }
            packet.key == 0x03 -> send(ShortPacket(0xD1, 0x03, byteArrayOf(watch.endError.toByte())))
        }
    }

    private val file = ByteArray(1000) { (it * 7).toByte() }

    private fun keys(link: FakeWatchLink) = link.shortRequests.map { "%02x%02x".format(it.command, it.key) }

    @Test
    fun `status, start, PRN 1, each piece after its notice, end with the byte sum, status again`() = runTest {
        val watch = Watch()
        val (link, session) = setup(watch)
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = session.pushAssistFile(file, "EPO.DAT") { done, total -> progress += done to total }

        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        assertEquals(listOf("02a5", "d101", "d105") + List(5) { "d102" } + listOf("d103", "02a5"), keys(link), "1000 bytes in pieces of 241")
        assertContentEquals(AssistTransfer.start(1000, "EPO.DAT").encode(), link.shortRequests[1].encode())
        assertContentEquals(AssistTransfer.prn(1).encode(), link.shortRequests[2].encode())
        assertContentEquals(AssistTransfer.end(AssistTransfer.byteSum(file)).encode(), link.shortRequests[8].encode())
        assertContentEquals(file, watch.received.toByteArray(), "the file arrives whole and unchanged")
        assertEquals((1..5).map { it to 5 }, progress)
        assertEquals(5, result.piecesSent)
        assertEquals(1000L, result.bytesSent)
        assertEquals(1, result.grantedPrn)
        assertTrue(link.chunks.all { it.size <= 244 }, "no write above 244 bytes")
        assertEquals(SessionState.Ready, session.state.value)
    }

    @Test
    fun `never a burst - each piece goes out only after the notice for the one before, and the pause after it`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 900))
        session.pushAssistFile(file, "EPO.DAT")

        val times = link.requestTimes
        for (i in 1 until times.size) assertTrue(times[i] - times[i - 1] >= 750, "write ${i + 1} only ${times[i] - times[i - 1]} ms after the one before")
        val pieceTimes = link.shortRequests.withIndex().filter { it.value.key == 0x02 && it.value.command == 0xD1 }.map { times[it.index] }
        // Each notice comes 40 + 900 ms after its piece; the next piece waits for it and then the pause.
        for (i in 1 until pieceTimes.size) assertTrue(pieceTimes[i] - pieceTimes[i - 1] >= 940 + 750, "piece ${i + 1} came before the notice and pause")
    }

    @Test
    fun `a watch that grants another PRN gets no piece at all`() = runTest {
        val (link, session) = setup(Watch(grantedPrn = 10))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.PRN_NOT_ONE, result.outcome)
        assertEquals(listOf("02a5", "d101", "d105"), keys(link))
        assertTrue(session.state.value is SessionState.Latched, "nothing more on this session")
    }

    @Test
    fun `a refused start ends it with the watch's error, and nothing else is written`() = runTest {
        val (link, session) = setup(Watch(startError = 22))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.START_REFUSED, result.outcome)
        assertEquals(22, result.watchError)
        assertEquals(listOf("02a5", "d101"), keys(link))
    }

    @Test
    fun `a missing notice ends it after 5 s and nothing is resent`() = runTest {
        val (link, session) = setup(Watch(silentAfterPieces = 2))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.NO_NOTICE, result.outcome)
        assertEquals(2, result.piecesSent)
        assertEquals(listOf("02a5", "d101", "d105", "d102", "d102", "d102"), keys(link))
        assertEquals(5_000, testScheduler.currentTime - link.requestTimes.last(), "it waited the notice time and stopped")
    }

    @Test
    fun `a notice with a wrong offset ends it`() = runTest {
        val (link, session) = setup(Watch(offsetShift = -1))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.NOTICE_REFUSED, result.outcome)
        assertEquals(0, result.piecesSent)
        assertEquals(1, keys(link).count { it == "d102" })
    }

    @Test
    fun `a refused end is reported, after every piece arrived`() = runTest {
        val watch = Watch(endError = 11)
        val (_, session) = setup(watch)
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.END_REFUSED, result.outcome)
        assertEquals(11, result.watchError)
        assertContentEquals(file, watch.received.toByteArray())
    }

    @Test
    fun `the automatic push stops before the start when the GPS is not at rest`() = runTest {
        val (link, session) = setup(Watch(gpsState = 2))
        val result = session.pushAssistFile(file, "EPO.DAT", idleGpsState = 0)
        assertEquals(AssistPushOutcome.GPS_IN_USE, result.outcome)
        assertEquals(listOf("02a5"), keys(link), "only the status was asked")
    }

    @Test
    fun `a stop ends it at once, mid-file, and nothing follows`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 2_000))
        val running = async { runCatching { session.pushAssistFile(file, "EPO.DAT") } }
        advanceTimeBy(7_000)
        val written = link.shortRequests.size
        session.abort()
        val outcome = running.await()
        assertTrue(outcome.exceptionOrNull() is ExchangeAbortedException, "the user's stop: ${outcome.exceptionOrNull()}")
        advanceTimeBy(30_000)
        assertEquals(written, link.shortRequests.size, "no write after the stop")
        assertTrue(keys(link).count { it == "d102" } in 1..4, "it stopped part-way through the file")
    }

    @Test
    fun `a dropped link ends it as link lost`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 2_000))
        val running = async { session.pushAssistFile(file, "EPO.DAT") }
        advanceTimeBy(7_000)
        link.drop()
        assertEquals(AssistPushOutcome.LINK_LOST, running.await().outcome)
    }

    @Test
    fun `a watch too slow for the budget is left after 10 minutes`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 4_900), maxWriteSize = 100)
        val result = session.pushAssistFile(ByteArray(20_000), "EPO.DAT")
        assertEquals(AssistPushOutcome.TOO_SLOW, result.outcome)
        assertTrue(testScheduler.currentTime <= Pacing.ASSIST_BUDGET.inWholeMilliseconds + 10_000)
        assertTrue(result.piecesSent in 90..120, "about one piece every 5.7 s: ${result.piecesSent}")
        assertEquals(result.piecesSent, keys(link).count { it == "d102" })
    }

    @Test
    fun `a link with tiny writes is not used`() = runTest {
        val (link, session) = setup(Watch(), maxWriteSize = 40)
        assertEquals(AssistPushOutcome.LINK_TOO_NARROW, session.pushAssistFile(file, "EPO.DAT").outcome)
        assertTrue(link.shortRequests.isEmpty())
    }

    @Test
    fun `once per connection, never after a sync round began on it, and never with a V2 probe`() = runTest {
        val (link, session) = setup(Watch())
        session.pushAssistFile(file, "EPO.DAT")
        assertFailsWith<RequestRefusedException> { session.pushAssistFile(file, "EPO.DAT") }

        val (other, syncing) = setup(Watch())
        other.responder = { frame -> send(V3Frame(frame.frameId, frame.sequence, byteArrayOf(0x46, 7, 0, 0, 0))) }
        syncing.exchange(SyncRequest.Announce(listOf(SyncDataType.STEPS)))
        assertFailsWith<RequestRefusedException> { syncing.pushAssistFile(file, "EPO.DAT") }
        assertTrue(other.shortRequests.isEmpty())
        assertTrue(link.shortRequests.isNotEmpty())
    }

    @Test
    fun `a watch event during the push is acknowledged before the next piece`() = runTest {
        val watch = Watch()
        val (link, session) = setup(watch)
        val original = link.shortResponder
        var sent = false
        link.shortResponder = { packet ->
            original(packet)
            if (!sent && packet.command == 0xD1 && packet.key == 0x02) {
                sent = true
                send(ShortPacket.decode(byteArrayOf(0x07, 0x40, 0x37) + ByteArray(11)))
            }
        }
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        val order = keys(link)
        assertEquals("0740", order[order.indexOfFirst { it == "d102" } + 1], "the event's echo comes right after the first piece's notice")
    }
}
