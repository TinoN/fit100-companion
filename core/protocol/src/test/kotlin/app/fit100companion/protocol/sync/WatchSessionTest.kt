package app.fit100companion.protocol.sync

import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.link.Fit100Gatt
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The sync's pauses, as [Pacing] sets them. */
private val PAUSE = Pacing.PAUSE.inWholeMilliseconds
private val QUIET = Pacing.QUIET_BEFORE_FETCH.inWholeMilliseconds

/**
 * The freeze-safety rules as properties of [WatchSession]: every test drives the session the way
 * the round does and then looks only at what crossed the wire.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchSessionTest {
    private val steps = RecordFixtures.dailyRecord(
        0x08,
        RecordFixtures.stepsHead(2015, 11, 15, 15),
        (1..40).fold(ByteArray(0)) { acc, i -> acc + RecordFixtures.stepsItem(i, 0, i, 16) },
    )

    private class Rig(val link: FakeWatchLink, val watch: ScriptedWatch, val session: WatchSession, val ledger: SyncLedger) {
        val requests: List<WireCheck.Request> get() = WireCheck.requests(link.transcript)
        val written: List<WireCheck.Request> get() = requests.filter { it.kind != WireCheck.Kind.ACK }
        fun violations() = WireCheck.violations(link.transcript)
    }

    private fun TestScope.rig(maxWriteSize: Int = 64, log: SyncLog? = null): Rig {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime }, maxWriteSize)
        val watch = ScriptedWatch.on(link)
        val ledger = SyncLedger()
        return Rig(link, watch, WatchSession(link, backgroundScope, ledger, log, testScheduler.timeSource), ledger)
    }

    private suspend fun Rig.announce(vararg types: SyncDataType) = session.exchange(SyncRequest.Announce(types.toList()))

    // ---- one request in flight, and the quiet times

    @Test
    fun `each request goes out only after the answer before it is complete, and after its quiet time`() = runTest {
        val r = rig()
        r.watch.records[0x08] = listOf(steps)
        r.session.ask(ConnectCommand.DeviceInfo)
        r.session.ask(ConnectCommand.FeatureTable)
        r.announce(SyncDataType.STEPS)
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))

        assertTrue(answer.frames.size > 1, "a record over several frames")
        assertEquals(emptyList(), r.violations())
        val heard = WireCheck.heard(r.link.transcript)
        val (fetch, close) = r.written.takeLast(2)
        val announceAnswer = heard.last { it.at < fetch.at }.at
        assertTrue(fetch.at - announceAnswer >= QUIET, "the quiet before a fetch")
        val lastDataFrame = heard.last { it.at < close.at }.at
        assertTrue(close.at - lastDataFrame in PAUSE until 3_000, "the answer is complete with its record's declared size, then the pause")
        assertEquals(SessionState.Ready, r.session.state.value)
    }

    @Test
    fun `a second request while one is in flight is rejected and never sent`() = runTest {
        val r = rig()
        r.watch.silentShort += 0x02 to 0x01
        val first = async { r.session.ask(ConnectCommand.DeviceInfo) }
        runCurrent()
        assertFailsWith<ExchangeBusyException> { r.session.ask(ConnectCommand.FeatureTable) }
        assertNull(first.await(), "the first one is passed over after its answer time")
        assertEquals(listOf(0x02 to 0x01), r.link.shortRequests.map { it.command to it.key }, "the rejected one was never written")
    }

    @Test
    fun `requests are cut at 244 bytes even when the link carries more, and at the link's size when it carries less`() = runTest {
        val wide = rig(maxWriteSize = 514)
        assertEquals(Fit100Gatt.MAX_WRITE_PIECE, wide.session.pieceSize)
        val narrow = rig(maxWriteSize = 20)
        assertEquals(20, narrow.session.pieceSize)
        narrow.announce(*DEFAULT_SYNC_PLAN.toTypedArray())
        assertTrue(narrow.link.chunks.size > 1 && narrow.link.chunks.all { it.size <= 20 }, "the 114-byte announcement in pieces")
        assertEquals(114, narrow.link.requests.single().encode().size)
        assertEquals(emptyList(), narrow.violations())
    }

    // ---- only documented requests, each at its place

    @Test
    fun `a connect command goes out once per connection and only before the round`() = runTest {
        val r = rig()
        r.session.ask(ConnectCommand.Battery)
        r.session.reset()
        val twice = assertFailsWith<RequestRefusedException> { r.session.ask(ConnectCommand.Battery) }
        assertTrue("already sent" in twice.message!!)
        assertIs<SessionState.Latched>(r.session.state.value, "a refused request latches the session")
        assertTrue(r.session.reset())
        r.announce(SyncDataType.STEPS)
        assertFailsWith<RequestRefusedException> { r.session.ask(ConnectCommand.DeviceInfo) }
        assertEquals(1, r.link.shortRequests.size, "nothing refused was written")
    }

    @Test
    fun `the round is announced once, first, and fetch and close come in pairs for announced types`() = runTest {
        val r = rig()
        suspend fun refused(request: SyncRequest) {
            assertFailsWith<RequestRefusedException> { r.session.exchange(request) }
            assertTrue(r.session.reset())
        }
        refused(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        r.announce(SyncDataType.STEPS, SyncDataType.TRAINING)
        refused(SyncRequest.Announce(listOf(SyncDataType.STEPS)))
        refused(SyncRequest.Fetch(SyncDataType.SPO2, SyncDataType.SPO2.roundFlag))
        refused(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        refused(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag))
        refused(SyncRequest.Close(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag))
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(listOf("announce", "fetch 08", "close 08"), syncLog(r.link.requests))
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `a type asked once is never asked again in the same sync`() = runTest {
        val r = rig()
        r.watch.records[0x08] = listOf(steps)
        r.announce(SyncDataType.STEPS)
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        val again = assertFailsWith<RequestRefusedException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) }
        assertTrue("already asked once" in again.message!!)
        assertEquals(1, WireCheck.fetchCounts(r.link.transcript)[0x08])
    }

    @Test
    fun `every request byte is the documented one`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS, SyncDataType.TRAINING)
        r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag))
        r.session.exchange(SyncRequest.Close(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag))
        val (announce, fetch, close) = r.link.requests
        assertEquals(V3Frame.FRAME_ID_SYNC_TYPES, announce.frameId)
        assertContentEquals(byteArrayOf(0x08, 0, 0, 0, 0, 0x04) + ByteArray(94), announce.payload)
        assertContentEquals(byteArrayOf(0x00, 0x04, 0x00, 0, 0), fetch.payload, "training: code 0x04, today flag 0")
        assertContentEquals(byteArrayOf(0x01, 0x04, 0x00, 0, 0), close.payload)
        assertEquals(listOf(0, 1, 2), r.link.requests.map { it.sequence }, "the sequence starts at 0 and counts every frame")
    }

    // ---- watch events, for the whole connection

    @Test
    fun `an event that arrives between two exchanges is acknowledged before the next request`() = runTest {
        val r = rig()
        r.watch.eventAfterAnnounce = byteArrayOf(0x07, 0x40, 0x37) + ByteArray(11)
        r.announce(SyncDataType.STEPS)
        advanceTimeBy(2_000) // the event arrives while no exchange runs
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))

        assertEquals(1, r.session.acknowledgedEvents)
        val requests = r.requests
        assertEquals(listOf(WireCheck.Kind.ANNOUNCE, WireCheck.Kind.ACK, WireCheck.Kind.FETCH), requests.map { it.kind })
        assertContentEquals(byteArrayOf(0x01), requests[1].packet!!.payload, "Hub's acknowledgement, 07 40 01")
        assertTrue(requests[2].at - requests[1].at >= PAUSE, "the pause after the acknowledgement")
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `an event that arrives inside an answer is acknowledged after it, never inside the watch's stream`() = runTest {
        val r = rig()
        r.watch.records[0x08] = listOf(steps)
        r.announce(SyncDataType.STEPS)
        r.link.responder = { frame ->
            if (frame.payload[0].toInt() == 0) {
                val pieces = V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)).encode()
                sendBytes(pieces.copyOfRange(0, 100), chunkSize = 50)
                send(ShortPacket(0x07, 0x40, byteArrayOf(0x18) + ByteArray(11)))
                sendBytes(byteArrayOf(V3Frame.COMMAND.toByte()) + pieces.copyOfRange(100, pieces.size), chunkSize = 50)
            } else {
                r.watch.answer(frame)
            }
        }
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(1, answer.frames.size, "the event did not disturb the frame")
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(listOf(WireCheck.Kind.ANNOUNCE, WireCheck.Kind.FETCH, WireCheck.Kind.ACK, WireCheck.Kind.CLOSE), r.requests.map { it.kind })
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `an event during an unanswered connect command is acknowledged before the next one`() = runTest {
        val r = rig()
        r.watch.silentShort += 0x02 to 0x01
        r.watch.eventDuringConnect = byteArrayOf(0x07, 0x40, 0x18) + ByteArray(11)
        assertNull(r.session.ask(ConnectCommand.DeviceInfo))
        r.session.ask(ConnectCommand.FeatureTable)
        assertEquals(listOf(WireCheck.Kind.CONNECT, WireCheck.Kind.ACK, WireCheck.Kind.CONNECT), r.requests.map { it.kind })
        assertEquals(emptyList(), r.violations())
    }

    // ---- never into the watch's stream

    @Test
    fun `nothing is written while the watch is still sending a frame`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        // A late frame the watch sends slowly between two exchanges.
        val late = V3Frame(V3Frame.FRAME_ID_SYNC, 7, ByteArray(120)).encode()
        r.link.sendBytes(late.copyOfRange(0, 40), chunkSize = 40)
        launch {
            delay(1_400)
            r.link.sendBytes(byteArrayOf(V3Frame.COMMAND.toByte()) + late.copyOfRange(40, late.size), chunkSize = 200)
        }
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        val fetch = r.written.last()
        val lastLatePiece = r.link.transcript.last { !it.fromPhone && it.atMillis <= fetch.at }.atMillis
        assertTrue(fetch.at >= lastLatePiece + 750, "the fetch waited for the frame to end, then the pause")
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `an event heard while the session waits out the watch's stream is acknowledged before the request`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        val late = V3Frame(V3Frame.FRAME_ID_SYNC, 7, ByteArray(120)).encode()
        r.link.sendBytes(late.copyOfRange(0, 40), chunkSize = 40)
        launch {
            delay(2_000)
            r.link.send(ShortPacket(0x07, 0x40, byteArrayOf(0x37) + ByteArray(11)))
            delay(500)
            r.link.sendBytes(byteArrayOf(V3Frame.COMMAND.toByte()) + late.copyOfRange(40, late.size), chunkSize = 200)
        }
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(listOf(WireCheck.Kind.ANNOUNCE, WireCheck.Kind.ACK, WireCheck.Kind.FETCH), r.requests.map { it.kind })
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `the complete frames of a fetch cut short are kept for saving`() = runTest {
        val r = rig()
        // One byte more than the header declares: the answer can only end by 3 s of quiet.
        r.watch.records[0x08] = listOf(steps + byteArrayOf(0))
        r.announce(SyncDataType.STEPS)
        val running = async { runCatching { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) } }
        advanceTimeBy(1_500 + 1_000) // the answer is in; its 3 s of quiet are not over
        r.session.abort()
        assertIs<ExchangeAbortedException>(running.await().exceptionOrNull())
        assertEquals(3, r.session.takeUnfinishedAnswer().size)
        assertEquals(emptyList(), r.session.takeUnfinishedAnswer(), "taken once")
    }

    @Test
    fun `a frame the watch leaves unfinished is dropped after 3 s of quiet, before the next write`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        r.link.sendBytes(V3Frame(V3Frame.FRAME_ID_SYNC, 7, ByteArray(120)).encode().copyOfRange(0, 40), chunkSize = 40)
        val started = testScheduler.currentTime
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertTrue(r.written.last().at - started >= 3_000)
    }

    @Test
    fun `a watch that keeps sending is not written to at all`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        val flood = launch {
            while (true) {
                r.link.send(V3Frame(V3Frame.FRAME_ID_SYNC, 9, ByteArray(10)))
                delay(500)
            }
        }
        assertFailsWith<WatchStillSendingException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) }
        flood.cancel()
        assertEquals(1, r.link.requests.size, "only the announcement went out")
        assertEquals(SyncLedger.State.NOT_ASKED, r.ledger.state(SyncDataType.STEPS), "a fetch never written was never asked")
    }

    // ---- latched, aborted, lost

    @Test
    fun `a latched session writes nothing until reset, except the one close of the open type`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x04
        r.announce(SyncDataType.TRAINING, SyncDataType.STEPS)
        val stall = assertFailsWith<ExchangeTimeoutException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag)) }
        assertEquals(0, stall.framesReceived)
        assertEquals(SyncLedger.State.STALLED, r.ledger.state(SyncDataType.TRAINING), "silence about workouts is a stall")
        assertIs<SessionState.Latched>(r.session.state.value)
        assertFailsWith<SessionLatchedException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) }

        assertTrue(r.session.closeOut())
        assertFalse(r.session.closeOut(), "the type is closed: no second close")
        r.session.settle()
        assertTrue(r.session.reset())
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))

        assertEquals(listOf("announce", "fetch 04", "close 04", "fetch 08"), syncLog(r.link.requests))
        val (close, fetch) = r.written.takeLast(2)
        assertTrue(fetch.at - close.end >= 4_000 + QUIET, "4 s of silence after the stall, then the quiet before a fetch")
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `silence about a daily type means it recorded none`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x07
        r.announce(SyncDataType.SLEEP)
        assertFailsWith<ExchangeTimeoutException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.SLEEP, SyncDataType.SLEEP.roundFlag)) }
        assertEquals(SyncLedger.State.NONE_RECORDED, r.ledger.state(SyncDataType.SLEEP))
        assertEquals(15_000, testScheduler.currentTime - r.written.last().end, "it waited the whole fetch answer time")
    }

    @Test
    fun `abort stops the running exchange at once, the one close follows, then nothing`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x04
        r.announce(SyncDataType.TRAINING)
        val running = async { runCatching { r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag)) } }
        advanceTimeBy(5_000)
        val stoppedAt = testScheduler.currentTime
        r.session.abort()
        assertIs<ExchangeAbortedException>(running.await().exceptionOrNull())
        assertEquals(stoppedAt, testScheduler.currentTime, "at once, not after the answer time")
        assertTrue(r.session.closeOut())
        assertFalse(r.session.reset(), "a stopped session is never reset")
        assertFailsWith<SessionLatchedException> { r.session.ask(ConnectCommand.Battery) }
        assertEquals(listOf("announce", "fetch 04", "close 04"), syncLog(r.link.requests))
        assertEquals(SyncLedger.State.STOPPED, r.ledger.state(SyncDataType.TRAINING))
    }

    @Test
    fun `abort during the quiet time prevents the request`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        val fetch = async { runCatching { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) } }
        advanceTimeBy(QUIET / 2)
        r.session.abort()
        assertIs<ExchangeAbortedException>(fetch.await().exceptionOrNull())
        assertFalse(r.session.closeOut(), "no type was opened, so there is nothing to close")
        assertEquals(listOf("announce"), syncLog(r.link.requests))
    }

    @Test
    fun `cancelling the caller latches the session`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x04
        r.announce(SyncDataType.TRAINING)
        val job = launch { r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag)) }
        advanceTimeBy(3_000)
        job.cancel()
        job.join()
        assertIs<SessionState.Latched>(r.session.state.value)
        assertEquals(SyncLedger.State.STALLED, r.ledger.state(SyncDataType.TRAINING), "a fetch cut short is a stall")
    }

    @Test
    fun `a lost link fails the running exchange at once and drops everything with it`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x04
        r.announce(SyncDataType.TRAINING, SyncDataType.STEPS)
        val running = async { runCatching { r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncDataType.TRAINING.roundFlag)) } }
        advanceTimeBy(QUIET + 500) // the fetch is out and waits for its answer
        r.link.send(ShortPacket(0x07, 0x40, byteArrayOf(0x18) + ByteArray(11)))
        r.link.drop()
        runCurrent()
        assertIs<LinkLostException>(running.await().exceptionOrNull())
        assertTrue(testScheduler.currentTime - r.written.last().end < 1_000, "at once, not after the answer time")
        assertTrue(r.session.linkLost)
        assertFalse(r.session.closeOut(), "nothing is written on a lost link, not even the close")
        assertFalse(r.session.reset())
        assertEquals(0, r.session.acknowledgedEvents, "the pending event went with the link")
        assertEquals(2, r.link.requests.size)
    }

    @Test
    fun `a failing write is a lost link`() = runTest {
        val r = rig()
        r.link.writeFailure = IOException("gatt write failed")
        assertFailsWith<LinkLostException> { r.session.ask(ConnectCommand.DeviceInfo) }
        assertTrue(r.session.linkLost)
    }

    @Test
    fun `a write the stack never accepts times out`() = runTest {
        val r = rig()
        r.link.writesHang = true
        assertFailsWith<WriteTimeoutException> { r.session.ask(ConnectCommand.DeviceInfo) }
        assertEquals(5_000, testScheduler.currentTime)
    }

    @Test
    fun `a closed session refuses everything`() = runTest {
        val r = rig()
        r.session.close()
        assertEquals(SessionState.Closed, r.session.state.value)
        assertFailsWith<SessionClosedException> { r.session.ask(ConnectCommand.DeviceInfo) }
        assertFalse(r.session.closeOut())
        assertEquals(0, r.link.chunks.size)
    }

    // ---- answers

    @Test
    fun `an unanswered connect command is passed over after 3 s and the session stays usable`() = runTest {
        val r = rig()
        r.watch.silentShort += 0x02 to 0x01
        assertNull(r.session.ask(ConnectCommand.DeviceInfo))
        assertEquals(3_000, testScheduler.currentTime)
        assertEquals(SessionState.Ready, r.session.state.value)
        val features = r.session.ask(ConnectCommand.FeatureTable)
        assertContentEquals(r.watch.featureTable, features!!.payload)
    }

    @Test
    fun `after a corrupt piece the session listens until the watch is quiet before it reports the failure`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        r.link.responder = { frame ->
            sendBytes(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)).encode().also { it[30] = (it[30] + 1).toByte() })
            delay(1_000)
            send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)))
        }
        val started = testScheduler.currentTime
        assertFailsWith<CorruptAnswerException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) }
        assertTrue(testScheduler.currentTime - started >= QUIET + 1_000 + 3_000, "waited for the stream to end, then the quiet time")
        assertEquals(SyncLedger.State.STALLED, r.ledger.state(SyncDataType.STEPS))
    }

    @Test
    fun `answers to another type or operation are not taken for the answer`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        r.link.responder = { frame ->
            delay(50)
            send(RecordFixtures.closeAnswer(0x08, 1, frame.sequence)) // a close answer, not data
            send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, RecordFixtures.dailyRecord(0x03, ByteArray(0), ByteArray(0)).copyOfRange(11, 25)))
            send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)))
        }
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(1, answer.frames.size)
        assertEquals(2, answer.ignoredMessages)
    }

    // ---- the end of a fetch answer: its record's declared size, else the watch's silence

    private fun SyncLog.lines(): List<String> = entries().map { it.text }.filter { it.startsWith("= ") }

    @Test
    fun `a record over several frames ends its answer with its last frame, by the size its header declares`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val r = rig(log = log)
        r.watch.records[0x08] = listOf(steps)
        r.announce(SyncDataType.STEPS)
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertTrue(answer.frames.size > 1, "a record over several frames")
        val record = app.fit100companion.protocol.parse.SyncRecordAssembler().apply { answer.frames.forEach(::accept) }.finish().single()
        assertTrue(record.complete)
        assertContentEquals(steps.copyOfRange(25, steps.size), record.bytes.copyOfRange(25, record.bytes.size), "the whole record, not just its first frame")
        val lastFrame = WireCheck.heard(r.link.transcript).last().at
        assertEquals(lastFrame, testScheduler.currentTime, "the answer ended with its last frame, no quiet window")
        val line = log.lines().single()
        assertTrue(Regex("""= fetch steps: complete by length at \+\d+ ms \(declared end ${steps.size}, collected ${steps.size}\); the answer ends here""").matches(line), line)
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(emptyList(), r.violations())
    }

    @Test
    fun `a record shorter than its header declares waits for more, and ends by the quiet window`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val r = rig(log = log)
        r.announce(SyncDataType.STEPS)
        val declaresMore = steps.copyOf().also { it[20] = (it[20] + 1).toByte() }
        r.link.responder = { frame -> send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, declaresMore.copyOfRange(11, declaresMore.size))) }
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(1, answer.frames.size, "the frame is still the answer")
        val lastFrame = WireCheck.heard(r.link.transcript).last().at
        assertEquals(3_000, testScheduler.currentTime - lastFrame, "the answer ended by 3 s of quiet")
        val line = log.lines().single()
        assertTrue("not complete by length (the record is shorter than its header declares; declared end ${steps.size + 1}, collected ${steps.size})" in line, line)
        assertTrue(line.endsWith("ended by 3s of quiet"), line)
    }

    @Test
    fun `an answer too short to hold the record header ends by the quiet window`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val r = rig(log = log)
        r.announce(SyncDataType.STEPS)
        r.link.responder = { frame -> send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, byteArrayOf(0x00, 0x08, 0x01))) }
        assertEquals(1, r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)).frames.size)
        assertEquals(3_000, testScheduler.currentTime - WireCheck.heard(r.link.transcript).last().at)
        val line = log.lines().single()
        assertTrue("not complete by length (a frame of 14 record bytes cannot hold the record header; declared end unknown, collected 0)" in line, line)
    }

    @Test
    fun `a record longer than its header declares ends by the quiet window`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val r = rig(log = log)
        r.watch.records[0x08] = listOf(steps + byteArrayOf(0))
        r.announce(SyncDataType.STEPS)
        r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(3_000, testScheduler.currentTime - WireCheck.heard(r.link.transcript).last().at)
        assertTrue("the record holds more bytes than its header declares" in log.lines().single())
    }

    @Test
    fun `a corrupt piece before the record is complete keeps the session listening until the watch is quiet`() = runTest {
        val r = rig()
        r.announce(SyncDataType.STEPS)
        r.link.responder = { frame ->
            sendBytes(byteArrayOf(V3Frame.COMMAND.toByte(), 0x01, 0x02))
            send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)))
        }
        val started = testScheduler.currentTime
        assertFailsWith<CorruptAnswerException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag)) }
        assertTrue(testScheduler.currentTime - WireCheck.heard(r.link.transcript).last().at >= 3_000, "a complete record does not end an answer that had a corrupt piece")
        assertTrue(testScheduler.currentTime - started >= QUIET + 3_000)
    }

    @Test
    fun `a late frame after an answer complete by length is not collected, is logged, and nothing is written into it`() = runTest {
        val log = SyncLog({ testScheduler.currentTime })
        val r = rig(log = log)
        r.announce(SyncDataType.STEPS)
        val late = V3Frame(V3Frame.FRAME_ID_SYNC, 0, RecordFixtures.dailyRecord(0x08, ByteArray(0), ByteArray(0)).copyOfRange(11, 25)).encode()
        r.link.responder = { frame ->
            if (frame.payload[0].toInt() == 0) {
                send(V3Frame(V3Frame.FRAME_ID_SYNC, frame.sequence, steps.copyOfRange(11, steps.size)))
                delay(100)
                // The late frame comes slowly: its second half 2 s after its first.
                sendBytes(late.copyOfRange(0, 20), chunkSize = 20)
                delay(2_000)
                sendBytes(byteArrayOf(V3Frame.COMMAND.toByte()) + late.copyOfRange(20, late.size), chunkSize = 64)
            } else {
                r.watch.answer(frame)
            }
        }
        val answer = r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))
        assertEquals(1, answer.frames.size, "the answer ended with its complete record")
        r.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncDataType.STEPS.roundFlag))

        val close = r.written.last()
        val lateEnd = r.link.transcript.last { !it.fromPhone && it.atMillis < close.at }.atMillis
        assertTrue(close.at >= lateEnd + 3_000 + PAUSE, "the close waited for the late frame to end, then 3 s of quiet, then the pause")
        assertEquals(emptyList(), r.violations(), "nothing was written while the late frame was open")
        val (complete, lateNote) = log.lines()
        assertTrue("complete by length" in complete, complete)
        assertTrue(Regex("""= fetch steps: a frame piece arrived \d+ ms after the answer was complete by length; not collected, and nothing is written until the watch is quiet""").matches(lateNote), lateNote)
    }

    // ---- the flag of a request, and "has next"

    @Test
    fun `has next is read from the close answer, never from the data answer`() = runTest {
        val r = rig()
        // The data answer says 1 where the watch always writes 0; its close answer says 0.
        r.watch.records[0x04] = listOf(RecordFixtures.dailyRecord(0x04, ByteArray(112), ByteArray(0), today = 0, hasNext = true))
        r.announce(SyncDataType.TRAINING)
        r.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncFlag.STORED))
        r.session.exchange(SyncRequest.Close(SyncDataType.TRAINING, SyncFlag.STORED))
        assertEquals(SyncLedger.State.SETTLED, r.ledger.state(SyncDataType.TRAINING))

        val s = rig()
        s.watch.records[0x04] = listOf(RecordFixtures.dailyRecord(0x04, ByteArray(112), ByteArray(0), today = 0))
        s.watch.hasNextWhileQueued += 0x04
        s.watch.queued[0x04] = ArrayDeque(listOf(RecordFixtures.dailyRecord(0x04, ByteArray(112), ByteArray(0), today = 0), RecordFixtures.dailyRecord(0x04, ByteArray(112), ByteArray(0), today = 0)))
        s.announce(SyncDataType.TRAINING)
        s.session.exchange(SyncRequest.Fetch(SyncDataType.TRAINING, SyncFlag.STORED))
        assertEquals(SyncLedger.State.SETTLED, s.ledger.state(SyncDataType.TRAINING), "the data answer alone admits nothing more")
        s.session.exchange(SyncRequest.Close(SyncDataType.TRAINING, SyncFlag.STORED))
        assertEquals(SyncLedger.State.MORE_WAITING, s.ledger.state(SyncDataType.TRAINING), "the close answer said has next 1")
    }

    @Test
    fun `a close goes out only with the flag of its fetch, and the one closing write keeps that flag`() = runTest {
        val r = rig()
        r.watch.silentFetch += 0x08
        r.announce(SyncDataType.STEPS)
        r.ledger.roundEnded()
        val stall = assertFailsWith<ExchangeTimeoutException> { r.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncFlag.STORED)) }
        assertEquals(0, stall.framesReceived)
        assertTrue(r.session.closeOut())
        val close = r.written.last()
        assertEquals(WireCheck.Kind.CLOSE, close.kind)
        assertContentEquals(byteArrayOf(1, 0x08, 0, 0, 0), close.frame!!.payload, "the stored fetch's close carries flag 0")

        val s = rig()
        s.watch.records[0x08] = listOf(steps)
        s.announce(SyncDataType.STEPS)
        s.session.exchange(SyncRequest.Fetch(SyncDataType.STEPS, SyncFlag.TODAY))
        val refused = assertFailsWith<RequestRefusedException> { s.session.exchange(SyncRequest.Close(SyncDataType.STEPS, SyncFlag.STORED)) }
        assertTrue("is open" in refused.message!!, refused.message)
        assertEquals(listOf("announce", "fetch 08"), syncLog(s.link.requests), "the refused close was never written")
    }
}
