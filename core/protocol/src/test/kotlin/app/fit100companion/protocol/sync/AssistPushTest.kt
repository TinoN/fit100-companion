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
 * The GPS assist push's state machine against a scripted watch, on virtual time: the watch's fast
 * file transfer (batches of PRN pieces, one notice after each full batch, none after a partial one),
 * and a clean end at the first missing or refusing answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistPushTest {
    /** A watch that takes the file: it answers every step and counts the bytes it received. */
    private class Watch(
        var startError: Int = 0,
        var grantedPrn: Int = 10,
        var noticeDelay: Long = 40,
        var silentAfterPieces: Int? = null,
        var silentMode: Boolean = false,
        var eventAfterEnd: Boolean = true,
        var silentStatusAfterEnd: Boolean = false,
        var offsetShift: Int = 0,
        var endError: Int = 0,
        var gpsState: Int = 0,
    ) {
        val received = mutableListOf<Byte>()
        var pieces = 0
        var ended = false
    }

    private fun TestScope.setup(watch: Watch, maxWriteSize: Int = 244): Pair<FakeWatchLink, WatchSession> {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize = maxWriteSize)
        link.shortResponder = { packet -> answer(watch, packet) }
        return link to WatchSession(link, backgroundScope, SyncLedger(), null, testScheduler.timeSource)
    }

    private suspend fun FakeWatchLink.answer(watch: Watch, packet: ShortPacket) {
        // A piece is taken as it arrives, so a burst keeps its order; only the answers take time.
        if (packet.command == 0xD1 && packet.key == 0x02) {
            watch.pieces++
            watch.received += packet.payload.drop(1)
            if (watch.pieces % watch.grantedPrn != 0) return
            if (watch.silentAfterPieces?.let { watch.pieces > it } == true) return
            delay(watch.noticeDelay)
            val offset = watch.received.size + watch.offsetShift
            send(ShortPacket(0xD1, 0x02, byteArrayOf(0, 0x11, 0x22, 0x33, 0x44) + ByteArray(4) { (offset ushr (8 * it)).toByte() }))
            return
        }
        delay(40)
        when {
            packet.command == 0x02 && packet.key == 0xA5 ->
                if (!(watch.ended && watch.silentStatusAfterEnd)) send(ShortPacket(0x02, 0xA5, byteArrayOf(watch.gpsState.toByte(), 1, 0)))
            packet.command == 0x03 && packet.key == 0x35 -> if (!watch.silentMode) send(ShortPacket(0x03, 0x35, byteArrayOf(1, 6)))
            packet.command != 0xD1 -> Unit
            packet.key == 0x01 -> send(ShortPacket(0xD1, 0x01, byteArrayOf(watch.startError.toByte())))
            packet.key == 0x05 -> send(ShortPacket(0xD1, 0x05, byteArrayOf(0, watch.grantedPrn.toByte())))
            packet.key == 0x03 -> {
                watch.ended = true
                send(ShortPacket(0xD1, 0x03, byteArrayOf(watch.endError.toByte())))
                if (watch.eventAfterEnd) {
                    delay(750)
                    send(event(0x2c))
                }
            }
        }
    }

    private fun event(key: Int) = ShortPacket.decode(byteArrayOf(0x07, 0x40, key.toByte()) + ByteArray(11))

    /** The keys of a push up to its pieces. */
    private val opening = listOf("02a5", "0335", "0335", "d101", "d105")

    /** 25 pieces of 241 bytes: two full batches of 10 and a partial one of 5. */
    private val file = ByteArray(24 * 241 + 100) { (it * 7).toByte() }

    private fun keys(link: FakeWatchLink) = link.shortRequests.map { "%02x%02x".format(it.command, it.key) }

    @Test
    fun `status, connection mode, start, PRN 10, the pieces, end with the byte sum, the event's echo, status`() = runTest {
        val watch = Watch()
        val (link, session) = setup(watch)
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = session.pushAssistFile(file, "EPO.DAT") { done, total -> progress += done to total }

        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        assertEquals(opening + List(25) { "d102" } + listOf("d103", "0740", "02a5"), keys(link))
        val sent = link.shortRequests.map { it.encode() }
        assertContentEquals(byteArrayOf(0x03, 0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), sent[1])
        assertContentEquals(byteArrayOf(0x03, 0x35, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0), sent[2])
        assertContentEquals(AssistTransfer.start(file.size, "EPO.DAT").encode(), sent[3])
        assertContentEquals(byteArrayOf(0xD1.toByte(), 0x05, 10), sent[4])
        assertContentEquals(AssistTransfer.end(AssistTransfer.byteSum(file)).encode(), sent[30])
        assertContentEquals(file, watch.received.toByteArray(), "the file arrives whole and unchanged")
        assertEquals(listOf(10 to 25, 20 to 25, 25 to 25), progress)
        assertEquals(25, result.piecesSent)
        assertEquals(file.size.toLong(), result.bytesSent)
        assertEquals(10, result.grantedPrn)
        assertTrue(link.chunks.all { it.size <= 244 }, "no write above 244 bytes")
        assertEquals(SessionState.Ready, session.state.value)
    }

    @Test
    fun `a batch goes out at once, the next only after its notice, and the end right after the partial batch`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 900))
        session.pushAssistFile(file, "EPO.DAT")

        val pieces = link.requestTimes.subList(opening.size, opening.size + 25)
        assertEquals(1, pieces.subList(0, 10).distinct().size, "no pause inside a batch")
        assertEquals(1, pieces.subList(10, 20).distinct().size)
        assertEquals(900, pieces[10] - pieces[9], "the second batch waits for the notice and nothing more")
        assertEquals(900, pieces[20] - pieces[19])
        assertEquals(pieces[24], link.requestTimes[opening.size + 25], "no notice is awaited after a partial batch")
        for (i in 1..4) assertTrue(link.requestTimes[i] - link.requestTimes[i - 1] >= 150, "command $i keeps its pause")
    }

    @Test
    fun `a file of full batches only waits for the last notice too`() = runTest {
        val (link, session) = setup(Watch(silentAfterPieces = 10))
        val result = session.pushAssistFile(ByteArray(20 * 241) { 1 }, "EPO.DAT")
        assertEquals(AssistPushOutcome.NO_NOTICE, result.outcome)
        assertEquals(10, result.piecesSent)
        assertTrue("d103" !in keys(link))
    }

    @Test
    fun `a smaller granted PRN is followed`() = runTest {
        val watch = Watch(grantedPrn = 4)
        val (_, session) = setup(watch)
        val progress = mutableListOf<Int>()
        val result = session.pushAssistFile(file, "EPO.DAT") { done, _ -> progress += done }
        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        assertEquals(listOf(4, 8, 12, 16, 20, 24, 25), progress)
        assertContentEquals(file, watch.received.toByteArray())
    }

    @Test
    fun `a granted PRN outside 1 to 10 gets no piece at all`() = runTest {
        for (prn in listOf(0, 11)) {
            val (link, session) = setup(Watch(grantedPrn = prn))
            val result = session.pushAssistFile(file, "EPO.DAT")
            assertEquals(AssistPushOutcome.PRN_UNUSABLE, result.outcome)
            assertEquals(opening, keys(link))
            assertTrue(session.state.value is SessionState.Latched, "nothing more on this session")
        }
    }

    @Test
    fun `an unanswered connection mode ends it before the transfer starts`() = runTest {
        val (link, session) = setup(Watch(silentMode = true))
        assertEquals(AssistPushOutcome.NO_MODE_ANSWER, session.pushAssistFile(file, "EPO.DAT").outcome)
        assertEquals(listOf("02a5", "0335"), keys(link))
    }

    @Test
    fun `a refused start ends it with the watch's error, and nothing else is written`() = runTest {
        val (link, session) = setup(Watch(startError = 22))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.START_REFUSED, result.outcome)
        assertEquals(22, result.watchError)
        assertEquals(listOf("02a5", "0335", "0335", "d101"), keys(link))
    }

    @Test
    fun `a missing notice ends it after 5 s and nothing is resent`() = runTest {
        val (link, session) = setup(Watch(silentAfterPieces = 10))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.NO_NOTICE, result.outcome)
        assertEquals(10, result.piecesSent)
        assertEquals(opening + List(20) { "d102" }, keys(link))
        assertEquals(5_000, testScheduler.currentTime - link.requestTimes.last(), "it waited the notice time and stopped")
    }

    @Test
    fun `a notice with a wrong offset ends it after that batch`() = runTest {
        val (link, session) = setup(Watch(offsetShift = -1))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.NOTICE_REFUSED, result.outcome)
        assertEquals(0, result.piecesSent)
        assertEquals(10, keys(link).count { it == "d102" })
    }

    @Test
    fun `an accepted end stays a success when the watch says nothing afterwards`() = runTest {
        val (link, session) = setup(Watch(eventAfterEnd = false, silentStatusAfterEnd = true))
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        assertEquals(null, result.gpsAfter)
        assertEquals("02a5", keys(link).last())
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
        advanceTimeBy(3_000)
        val written = link.shortRequests.size
        session.abort()
        val outcome = running.await()
        assertTrue(outcome.exceptionOrNull() is ExchangeAbortedException, "the user's stop: ${outcome.exceptionOrNull()}")
        advanceTimeBy(30_000)
        assertEquals(written, link.shortRequests.size, "no write after the stop")
        assertEquals(10, keys(link).count { it == "d102" }, "it stopped part-way through the file")
    }

    @Test
    fun `a dropped link ends it as link lost`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 2_000))
        val running = async { session.pushAssistFile(file, "EPO.DAT") }
        advanceTimeBy(3_000)
        link.drop()
        assertEquals(AssistPushOutcome.LINK_LOST, running.await().outcome)
    }

    @Test
    fun `a watch too slow for the budget is left after one minute`() = runTest {
        val (link, session) = setup(Watch(noticeDelay = 4_900), maxWriteSize = 100)
        val result = session.pushAssistFile(ByteArray(20_000), "EPO.DAT")
        assertEquals(AssistPushOutcome.TOO_SLOW, result.outcome)
        assertTrue(testScheduler.currentTime <= Pacing.ASSIST_BUDGET.inWholeMilliseconds + 5_000)
        assertTrue(result.piecesSent in 110..130, "about one batch every 4.9 s: ${result.piecesSent}")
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
    fun `a watch event during the push is acknowledged before the next batch`() = runTest {
        val watch = Watch()
        val (link, session) = setup(watch)
        val original = link.shortResponder
        var sent = false
        link.shortResponder = { packet ->
            if (!sent && packet.command == 0xD1 && packet.key == 0x02) {
                sent = true
                send(event(0x37))
            }
            original(packet)
        }
        val result = session.pushAssistFile(file, "EPO.DAT")
        assertEquals(AssistPushOutcome.SUCCESS, result.outcome)
        val order = keys(link)
        assertEquals("0740", order[opening.size + 10], "the event's echo comes between the first two batches")
    }
}
