package app.fit100companion.protocol.sync

import app.fit100companion.protocol.assist.AssistPushOutcome
import app.fit100companion.protocol.assist.AssistPushResult
import app.fit100companion.protocol.assist.AssistTransfer
import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import app.fit100companion.protocol.link.Fit100Gatt
import app.fit100companion.protocol.parse.DeclaredRecordSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What a [WatchSession] is doing. */
sealed interface SessionState {
    /** The previous step is complete; the next request may go out once its quiet time has passed. */
    data object Ready : SessionState

    /** One request is in flight; every other request is rejected until its answer is handled. */
    data class InFlight(val label: String) : SessionState

    /** A failure or a stop latched the session: nothing more is sent until [WatchSession.reset]. */
    data class Latched(val reason: String) : SessionState

    data object Closed : SessionState
}

/** The answer to one framed request. */
class V3Response(
    val frames: List<V3Frame>,
    /** Frames that did not answer the request, and short packets, heard during the exchange. */
    val ignoredMessages: Int,
)

/**
 * One connection's conversation with the watch, and the single place where anything is written
 * to it. The freeze-safety rules of `docs/fit100-protocol.md` (section 1.3) are how this class
 * works, not conventions for its callers:
 *
 * - **One request in flight** (rule 3): every request passes one gate. A second request while one
 *   runs is rejected, never queued. A request's bytes and sequence number are only made inside
 *   the gate, after the previous answer is complete (or its answer time ran out) and the quiet
 *   time has passed: [Pacing.PAUSE] after every step, [Pacing.QUIET_BEFORE_FETCH] before a fetch,
 *   [Pacing.SETTLE_AFTER_STALL] of silence after a stall.
 * - **Only documented requests** (rules 2, 8, 10): the gate takes [ConnectCommand]s and
 *   [SyncRequest]s, which can only express the connect sequence and the sync round. Each connect
 *   command goes out at most once per connection and only before the announcement; the
 *   announcement comes once, first; a fetch only for an announced type, one record open at a
 *   time, and only when the sync's [SyncLedger] admits it (stored-day fetches only after the round,
 *   each further one only while the last close answer said "has next" 1, within the caps); a close
 *   only for the open record, with the flag of its fetch. Besides the sync, the GPS assist push
 *   ([pushAssistFile]) runs at most once on a connection of its own, never after a sync round
 *   began on it.
 * - **Small writes** (rule 13): every request is cut into pieces of at most
 *   [Fit100Gatt.MAX_WRITE_PIECE] bytes, and a larger piece is refused.
 * - **Never into the watch's stream** (rule 5): nothing is written while the watch is in the middle
 *   of sending a frame, or within the pause after its last frame piece. A corrupt piece does not
 *   end an exchange early.
 * - **Watch events** (rule 12): one listener hears the watch for the whole connection, so no event
 *   is lost between exchanges, and each `07 40` event is acknowledged after the answer it came
 *   with and before the next request, as a step of its own.
 * - **Bounded and abortable** (rules 6, 7): every write and answer is awaited under a timeout; any
 *   failure or [abort] latches the session, with no automatic retry; [closeOut] is the one write
 *   a latched or stopped session may still make: the close of the type left open, at most once.
 * - **A lost link drops everything** (rule 9): the running exchange, pending events and any
 *   half-collected frame; nothing more is written on this session.
 *
 * Every write, notification, answer, silence and failure is noted in [log] (rule 14).
 */
class WatchSession(
    private val link: WatchLink,
    scope: CoroutineScope,
    /** The sync this connection belongs to; shared by every connection of that sync. */
    val ledger: SyncLedger,
    private val log: SyncLog? = null,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** The size requests are cut at: the link's limit, but never more than [Fit100Gatt.MAX_WRITE_PIECE]. */
    val pieceSize: Int = minOf(link.maxWriteSize, Fit100Gatt.MAX_WRITE_PIECE).also {
        require(it >= V3Frame.MIN_PIECE_SIZE) { "a link that carries $it bytes per write cannot carry a frame piece" }
    }

    private val mutableState = MutableStateFlow<SessionState>(SessionState.Ready)
    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    // The gate: one step at a time.
    private val gate = Mutex()
    private var sequence = 0
    private var lastExchangeEnd: TimeMark? = null
    private var lastWriteEnd: TimeMark? = null
    private var silenceFrom: TimeMark? = null

    @Volatile private var inFlight: Job? = null
    private val stopSignal = CompletableDeferred<Unit>()

    /** True once [abort] (or [close]) was called: nothing more is sent but the one closing write. */
    @Volatile var stopRequested: Boolean = false
        private set

    private var unfinished: List<V3Frame> = emptyList()

    // What this connection has sent so far.
    private val connectCommandsSent = mutableSetOf<Pair<Int, Int>>()
    private var announcedTypes: List<SyncDataType>? = null

    /** The GPS assist push ran on this connection; never a second one. */
    private var assistPushStarted = false


    /** The fetch whose record is open on this connection: written, and its close not written yet. */
    private var open: SyncRequest.Fetch? = null

    // The listener: one for the whole connection.
    private val decoder = NotificationDecoder()
    private val decoderLock = Mutex()

    @Volatile private var lastFramePiece: TimeMark? = null

    /** The last frame piece of a stream no exchange was collecting, or of an answer that was cut off. */
    @Volatile private var lastStrayPiece: TimeMark? = null

    @Volatile private var framePieces = 0

    /**
     * The last fetch answer that ended by its declared size, until the next write: a frame piece
     * heard in between came after the answer was complete, and is noted as such.
     */
    @Volatile private var completedByLength: CompletedByLength? = null

    private class CompletedByLength(val label: String, val at: TimeMark) {
        @Volatile var noted = false
    }

    @Volatile private var inbox: Channel<WatchMessage>? = null
    private val events = Channel<ShortPacket>(Channel.UNLIMITED)

    /** An event taken from [events] by the gate and not acknowledged yet. */
    private var heldEvent: ShortPacket? = null
    private val eventArrived = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var closed = false

    /** True once the connection is gone (or a write failed): nothing more is written on this session. */
    @Volatile var linkLost: Boolean = false
        private set

    /** Marks the time on the clock the session paces by; the round measures each type's budget with it. */
    internal fun markNow(): TimeMark = timeSource.markNow()

    /** True while a fetch was written on this connection and its close not yet. */
    val typeOpen: Boolean get() = open != null

    /** Watch events acknowledged so far on this connection. */
    @Volatile var acknowledgedEvents: Int = 0
        private set

    private val listener: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) { listen() }

    /**
     * Sends one connect-sequence command and returns the watch's answer, or null when the watch
     * leaves it unanswered within its [ConnectCommand.answerTime]: the command is then passed over and the
     * session stays usable, as the connect sequence requires. Nothing is resent.
     */
    suspend fun ask(command: ConnectCommand): ShortPacket? = guarded(command.label) {
        awaitTurn(command.label, Pacing.PAUSE, acknowledge = true)
        if (announcedTypes != null) refuse("${command.label} after the sync round began: the connect sequence comes first")
        if (command.kind in connectCommandsSent) refuse("${command.label} was already sent on this connection")
        val packet = command.packet()
        log?.note("> ${command.label}: ${SyncLog.describe(packet)}")
        connectCommandsSent += command.kind
        transact(command.label, listOf(packet.encode())) { collectPacket(command, it) }
            ?: null.also { log?.note("~ ${command.label}: no answer within ${command.answerTime}, passed over") }
    }

    /** Sends one request of the sync round and returns its complete answer. See the class description for the rules. */
    suspend fun exchange(request: SyncRequest): V3Response = guarded(request.label) {
        val quiet = if (request.isFetch) Pacing.QUIET_BEFORE_FETCH else Pacing.PAUSE
        awaitTurn(request.label, quiet, acknowledge = true)
        val kind = admit(request)
        val frame = V3Frame(request.frameId, nextSequence(), request.payload())
        val note = when (kind) {
            SyncLedger.FetchKind.FOLLOW_UP -> " (the watch holds more)"
            SyncLedger.FetchKind.RETRY -> " (one more attempt)"
            SyncLedger.FetchKind.STORED -> " (record ${ledger.storedFetches((request as SyncRequest.Fetch).type) + 1} of at most ${Pacing.MAX_STORED_RECORDS})"
            else -> ""
        }
        log?.note("> ${request.label}$note: ${SyncLog.describe(frame)}")
        accepted(request, kind)
        val started = timeSource.markNow()
        val received = mutableListOf<V3Frame>()
        unfinished = emptyList()
        val response = try {
            transact(request.label, frame.pieces(pieceSize)) { collectFrames(request, it, received) }
        } catch (e: Throwable) {
            if (request is SyncRequest.Fetch) fetchFailed(request, e)
            if (request.isFetch) {
                unfinished = received.toList()
                if (received.isNotEmpty()) log?.note("~ ${request.label}: ${received.size} complete frame(s) arrived before it ended; kept for saving")
            }
            throw e
        }
        when (request) {
            is SyncRequest.Fetch -> ledger.answered(request.type, request.flag)
            // "Has next" comes with the close answer; data answers always carry 0 there.
            is SyncRequest.Close -> ledger.closed(request.type, request.flag, IdoCommands.hasNext(response.frames.first()))
            is SyncRequest.Announce -> Unit
        }
        log?.note("< ${request.label}: ${response.frames.size} frame(s), ${response.ignoredMessages} other message(s), after ${started.elapsedNow().inWholeMilliseconds} ms")
        response
    }

    /**
     * Pushes the GPS assist [file] to the watch under [name] (`docs/fit100-protocol.md`,
     * section 3.5), on a connection of its own after the connect sequence, never after a sync round
     * began on it, and at most once per connection. The commands are requests of their own through
     * the gate, with a pause, events acknowledged before them, and a bounded wait for their answer;
     * the pieces follow the watch's fast file transfer:
     *
     * 1. `02 A5`, the watch's GPS status, read only; passed over when unanswered.
     * 2. With [idleGpsState] set (the automatic push), it stops here when the GPS state is not that value.
     * 3. The connection mode `03 35`, check then fast, the start `D1 01`, then the PRN request
     *    `D1 05 0A`. A watch that grants no PRN from 1 to 10 gets no piece at all.
     * 4. The pieces `D1 02 00 <bytes>` in batches of the granted PRN, written without response, each
     *    write only after the BLE stack took the one before. After each full batch the watch's notice
     *    must confirm the offset; after a final partial batch none comes.
     * 5. The end `D1 03` with the byte sum, the watch's `07 40` event acknowledged when one follows,
     *    then `02 A5` again, read only.
     *
     * Any missing or refusing answer ends the push there: nothing is resent, and the session is
     * latched. The push is bounded by [Pacing.ASSIST_BUDGET] and stops at once on [abort].
     * [onProgress] hears the pieces confirmed (the final partial batch: written) and their total.
     */
    suspend fun pushAssistFile(
        file: ByteArray,
        name: String,
        idleGpsState: Int? = null,
        onProgress: (acknowledged: Int, total: Int) -> Unit = { _, _ -> },
    ): AssistPushResult {
        val result = guarded(ASSIST_PUSH) { assistPush(file, name, idleGpsState, onProgress) }
        log?.note("assist push: ${result.outcome.name.lowercase().replace('_', ' ')}, ${result.piecesSent} of ${result.piecesTotal} piece(s), ${result.bytesSent} of ${result.fileBytes} byte(s)" + (result.detail?.let { "; $it" } ?: ""))
        if (!result.succeeded) latch("assist push ended: ${result.outcome.name.lowercase()}")
        return result
    }

    private suspend fun assistPush(file: ByteArray, name: String, idleGpsState: Int?, onProgress: (Int, Int) -> Unit): AssistPushResult {
        if (announcedTypes != null) refuse("the $ASSIST_PUSH after a sync round began on this connection: it runs on a connection of its own")
        if (assistPushStarted) refuse("the $ASSIST_PUSH already ran on this connection")
        assistPushStarted = true
        val chunk = pieceSize - AssistTransfer.PIECE_HEADER
        val total = (file.size + chunk - 1) / chunk
        var sent = 0L
        var pieces = 0
        var grantedPrn: Int? = null
        var gpsBefore: AssistTransfer.GpsStatus? = null
        fun ended(outcome: AssistPushOutcome, detail: String? = null, watchError: Int? = null, gpsAfter: AssistTransfer.GpsStatus? = null) =
            AssistPushResult(outcome, file.size, sent, pieces, total, watchError, grantedPrn, gpsBefore, gpsAfter, detail)

        if (file.isEmpty()) refuse("the $ASSIST_PUSH has no file")
        if (chunk < MIN_ASSIST_CHUNK) return ended(AssistPushOutcome.LINK_TOO_NARROW, "the link carries only $pieceSize bytes per write")
        val started = timeSource.markNow()
        try {
            gpsBefore = askShort("GPS status", AssistTransfer.GPS_STATUS, Pacing.SHORT_ANSWER) { it.command == 0x02 && it.key == 0xA5 }
                ?.let(AssistTransfer.GpsStatus::of)
            log?.note("assist push: GPS status before: ${gpsBefore ?: "no answer"}")
            if (idleGpsState != null && gpsBefore?.gpsState != idleGpsState) {
                return ended(AssistPushOutcome.GPS_IN_USE, "GPS state ${gpsBefore?.gpsState ?: "unknown"}, not the idle state $idleGpsState: maybe a workout runs")
            }

            for (mode in listOf(AssistTransfer.CHECK_MODE, AssistTransfer.FAST_MODE)) {
                askShort("connection mode $mode", AssistTransfer.connectionMode(mode), Pacing.ASSIST_ANSWER) {
                    it.command == AssistTransfer.CONNECTION_COMMAND && it.key == AssistTransfer.CONNECTION_KEY
                } ?: return ended(AssistPushOutcome.NO_MODE_ANSWER, "no answer to connection mode $mode")
            }

            val start = askShort("assist start", AssistTransfer.start(file.size, name), Pacing.ASSIST_START_ANSWER) { AssistTransfer.isAnswer(it, AssistTransfer.KEY_START) }
                ?: return ended(AssistPushOutcome.NO_START_ANSWER)
            AssistTransfer.error(start).let { if (it != 0) return ended(AssistPushOutcome.START_REFUSED, "start answer ${SyncLog.hex(start.encode())}", it) }

            val prnAnswer = askShort("assist PRN", AssistTransfer.prn(AssistTransfer.PREFERRED_PRN), Pacing.ASSIST_ANSWER) { AssistTransfer.isAnswer(it, AssistTransfer.KEY_PRN) }
                ?: return ended(AssistPushOutcome.PRN_FAILED, "no answer to the PRN request")
            AssistTransfer.error(prnAnswer).let { if (it != 0) return ended(AssistPushOutcome.PRN_FAILED, "PRN answer ${SyncLog.hex(prnAnswer.encode())}", it) }
            grantedPrn = AssistTransfer.grantedPrn(prnAnswer)
            val prn = grantedPrn?.takeIf { it in AssistTransfer.ACCEPTED_PRN }
                ?: return ended(AssistPushOutcome.PRN_UNUSABLE, "the watch granted PRN ${grantedPrn ?: "none"}; this app follows ${AssistTransfer.ACCEPTED_PRN.first} to ${AssistTransfer.ACCEPTED_PRN.last} only")
            log?.note("assist push: $total piece(s) of up to $chunk bytes, in batches of $prn, one notice after each full batch")

            var first = 0
            while (first < total) {
                if (started.elapsedNow() > Pacing.ASSIST_BUDGET) return ended(AssistPushOutcome.TOO_SLOW, "longer than ${Pacing.ASSIST_BUDGET}")
                val count = minOf(prn, total - first)
                val batch = (first until first + count).map { file.copyOfRange(it * chunk, minOf(file.size, (it + 1) * chunk)) }
                val reached = sent + batch.sumOf { it.size }
                val label = "assist pieces ${first + 1}-${first + count}/$total"
                if (first == 0) awaitTurn(label, Pacing.ASSIST_PAUSE, acknowledge = true) else awaitBatchTurn(label)
                val packets = batch.map { AssistTransfer.piece(it).encode() }
                log?.note("> $label")
                if (count < prn) {
                    // The watch sends no notice after a partial batch; the end's sum vouches for it.
                    transact(label, packets) { }
                } else {
                    val answer = transact(label, packets) { box ->
                        awaitShort(label, box, Pacing.ASSIST_NOTICE) { AssistTransfer.isAnswer(it, AssistTransfer.KEY_PIECE) }
                    } ?: return ended(AssistPushOutcome.NO_NOTICE, "no notice after piece ${first + count}")
                    val notice = AssistTransfer.notice(answer)
                    if (notice == null || !notice.confirms(reached)) {
                        return ended(AssistPushOutcome.NOTICE_REFUSED, "notice ${SyncLog.hex(answer.encode())} after $reached byte(s)", notice?.error ?: AssistTransfer.error(answer))
                    }
                    if (notice.offsetLe != reached) log?.note("assist push: the notice's offset reads big-endian")
                }
                sent = reached
                first += count
                pieces = first
                onProgress(pieces, total)
            }

            val end = askShort("assist end", AssistTransfer.end(AssistTransfer.byteSum(file)), Pacing.ASSIST_END_ANSWER, Duration.ZERO) { AssistTransfer.isAnswer(it, AssistTransfer.KEY_END) }
                ?: return ended(AssistPushOutcome.NO_END_ANSWER)
            AssistTransfer.error(end).let { if (it != 0) return ended(AssistPushOutcome.END_REFUSED, "end answer ${SyncLog.hex(end.encode())}", it) }

            // The watch has the file. What follows only rounds the push off and cannot undo that.
            var gpsAfter: AssistTransfer.GpsStatus? = null
            try {
                // The official app acknowledges the watch's event that follows the end; so the next step waits for it.
                withTimeoutOrNull(Pacing.ASSIST_EVENT) { while (!pendingEvent()) eventArrived.receive() }
                gpsAfter = askShort("GPS status", AssistTransfer.GPS_STATUS, Pacing.SHORT_ANSWER) { it.command == 0x02 && it.key == 0xA5 }
                    ?.let(AssistTransfer.GpsStatus::of)
                log?.note("assist push: GPS status after: ${gpsAfter ?: "no answer"}")
            } catch (e: ExchangeFailedException) {
                log?.note("assist push: after the accepted end: ${e.message}")
            }
            return ended(AssistPushOutcome.SUCCESS, gpsAfter = gpsAfter, watchError = 0)
        } catch (e: LinkLostException) {
            return ended(AssistPushOutcome.LINK_LOST, e.message)
        } catch (e: ExchangeFailedException) {
            return ended(AssistPushOutcome.WRITE_FAILED, e.message)
        }
    }

    /**
     * Writes one short [packet] as a step of its own ([quiet] after the step before, events
     * acknowledged first, never into the watch's stream) and waits up to [answerTime] for the
     * packet [isAnswer] accepts. Null when none came: nothing is resent.
     */
    private suspend fun askShort(
        label: String,
        packet: ShortPacket,
        answerTime: Duration,
        quiet: Duration = Pacing.ASSIST_PAUSE,
        isAnswer: (ShortPacket) -> Boolean,
    ): ShortPacket? {
        if (quiet.isPositive()) awaitTurn(label, quiet, acknowledge = true) else awaitBatchTurn(label)
        log?.note("> $label: ${SyncLog.describe(packet)}")
        return transact(label, listOf(packet.encode())) { awaitShort(label, it, answerTime, isAnswer) }
    }

    private suspend fun awaitShort(label: String, box: ReceiveChannel<WatchMessage>, answerTime: Duration, isAnswer: (ShortPacket) -> Boolean): ShortPacket? {
        val deadline = timeSource.markNow() + answerTime
        while (true) {
            val remaining = -deadline.elapsedNow()
            if (!remaining.isPositive()) break
            val message = receive(label, box, remaining) ?: break
            if (message is WatchMessage.Packet && isAnswer(message.packet)) {
                log?.decoded(message, "answer")
                return message.packet
            }
            log?.decoded(message, "not the answer")
        }
        log?.note("~ $label: no answer within $answerTime")
        return null
    }

    /**
     * The turn of a write inside a running file transfer (the next batch, the end): no pause, as
     * the watch waits for the data, but pending events are acknowledged first and nothing is
     * written into a frame the watch is sending.
     */
    private suspend fun awaitBatchTurn(label: String) {
        ensureLinkUp(label)
        while (pendingEvent()) {
            val event = heldEvent ?: break
            heldEvent = null
            acknowledgeEvent(event)
        }
        awaitStreamQuiet(label, Duration.ZERO)
    }

    /**
     * The complete, CRC-checked frames of the last fetch that ended without a complete answer
     * (a stop, its budget used up, a corrupt piece, a lost link). The watch hands a workout over
     * only once, so the round saves them before anything else (section 10). Taking them clears them.
     */
    fun takeUnfinishedAnswer(): List<V3Frame> = unfinished.also { unfinished = emptyList() }

    /**
     * Ends a stalled or stopped exchange (rules 4 and 6): writes the one close for the record left
     * open on this connection, with the flag of its fetch, without awaiting an answer, even on a latched or
     * stopped session, then holds [Pacing.SETTLE_AFTER_STALL] of silence before anything else may
     * be written. With nothing open, nothing is written and only the silence is held. Returns true
     * when the close was written.
     */
    suspend fun closeOut(): Boolean {
        if (!gate.tryLock()) return false
        try {
            if (closed || linkLost) return false
            val close = open?.let { SyncRequest.Close(it.type, it.flag) }
            if (close == null) {
                silenceFrom = timeSource.markNow()
                return false
            }
            val label = close.label
            return try {
                awaitTurn(label, Pacing.PAUSE, acknowledge = false)
                val frame = V3Frame(V3Frame.FRAME_ID_SYNC, nextSequence(), close.payload())
                log?.note("> $label (closing write, no answer awaited): ${SyncLog.describe(frame)}")
                open = null
                writePieces(label, frame.pieces(pieceSize))
                true
            } catch (e: ExchangeFailedException) {
                log?.note("x $label: ${e.message}")
                false
            } finally {
                lastExchangeEnd = timeSource.markNow()
                silenceFrom = lastExchangeEnd
            }
        } finally {
            gate.unlock()
        }
    }

    /** Waits out the silence after a stall, waking at once when the user stops the sync. */
    suspend fun settle() {
        val wait = silenceFrom.remaining(Pacing.SETTLE_AFTER_STALL)
        if (wait.isPositive()) withTimeoutOrNull(wait) { stopSignal.await() }
    }

    /**
     * Re-enables a latched session: the sync logic's deliberate decision to go on with the next
     * type. Never after a stop or a lost link. Returns true when the session is ready again.
     */
    fun reset(): Boolean {
        val current = mutableState.value
        if (current !is SessionState.Latched || stopRequested || linkLost || closed) return false
        log?.note("session: reset after '${current.reason}'")
        mutableState.value = SessionState.Ready
        return true
    }

    /** Stops the running exchange at once (rule 6) and latches the session for good. */
    fun abort() {
        if (stopRequested) return
        log?.note("session: stop requested")
        stop()
        if (inFlight == null) latch("aborted")
    }

    /** Shuts the session down: stops it and stops listening. The connection itself is closed by its user. */
    fun close() {
        if (closed) return
        closed = true
        stop()
        mutableState.value = SessionState.Closed
        listener.cancel()
    }

    private fun stop() {
        stopRequested = true
        stopSignal.complete(Unit)
        inFlight?.cancel()
    }

    // ---- the gate

    private suspend fun <T> guarded(label: String, body: suspend () -> T): T {
        if (!gate.tryLock()) throw ExchangeBusyException(label)
        try {
            when (val current = mutableState.value) {
                is SessionState.Latched -> throw SessionLatchedException(current.reason)
                SessionState.Closed -> throw SessionClosedException()
                else -> Unit
            }
            if (stopRequested) throw ExchangeAbortedException(label)
            mutableState.value = SessionState.InFlight(label)
            try {
                val result = coroutineScope {
                    val job = async { body() }
                    inFlight = job
                    if (stopRequested) job.cancel()
                    job.await()
                }
                mutableState.value = SessionState.Ready
                return result
            } catch (e: CancellationException) {
                if (stopRequested) {
                    log?.note("x $label: aborted")
                    latch("aborted during '$label'")
                    throw ExchangeAbortedException(label)
                }
                log?.note("x $label: cancelled (${e.message})")
                latch("cancelled during '$label'")
                throw e
            } catch (e: ExchangeFailedException) {
                log?.note("x $label: ${e.message}")
                latch(e.message ?: "exchange failed")
                throw e
            } catch (e: RequestRefusedException) {
                log?.note("x $label: ${e.message}")
                latch(e.message ?: "request refused")
                throw e
            } finally {
                inFlight = null
            }
        } finally {
            gate.unlock()
        }
    }

    /**
     * Waits until the next write may go out: [quiet] after the last exchange (measured from the end
     * of a post-stall silence when there was one), [Pacing.PAUSE] after our last write, and never
     * while the watch is still sending. Watch events heard meanwhile are acknowledged first, each
     * as a step of its own, unless [acknowledge] is false (a latched session's closing write).
     */
    private suspend fun awaitTurn(label: String, quiet: Duration, acknowledge: Boolean) {
        while (true) {
            ensureLinkUp(label)
            val event = if (acknowledge) heldEvent.also { heldEvent = null } ?: events.tryReceive().getOrNull() else null
            if (event != null) {
                delay(holdFor(Pacing.PAUSE))
                awaitStreamQuiet(label, Pacing.PAUSE)
                acknowledgeEvent(event)
                continue
            }
            val wait = holdFor(quiet)
            if (wait.isPositive()) {
                // An event that arrives meanwhile is acknowledged as soon as the pause allows.
                if (acknowledge) withTimeoutOrNull(wait) { eventArrived.receive() } else delay(wait)
                continue
            }
            awaitStreamQuiet(label, quiet)
            if (holdFor(quiet).isPositive()) continue
            // An event heard while the stream was waited out is acknowledged before the request.
            if (acknowledge && pendingEvent()) continue
            return
        }
    }

    /** True when a watch event waits to be acknowledged; it stays queued. */
    private fun pendingEvent(): Boolean {
        val event = events.tryReceive().getOrNull() ?: return false
        heldEvent = event
        return true
    }

    /** How long the next write must still wait for [quiet] after the last exchange and the pause after the last write. */
    private fun holdFor(quiet: Duration): Duration = maxOf(
        lastExchangeEnd.remaining(quiet),
        silenceFrom.remaining(Pacing.SETTLE_AFTER_STALL + quiet),
        lastWriteEnd.remaining(Pacing.PAUSE),
    )

    /**
     * Rule 5: never writes into the watch's stream. Waits while the watch is in the middle of a
     * frame, for [quiet] after its last frame piece, and, after frames no exchange asked for or the
     * rest of an answer that was cut off, until the watch has been quiet for [Pacing.ANSWER_QUIET]
     * (the time that completes any answer) and then [quiet]. A frame left unfinished for
     * [Pacing.ANSWER_QUIET] is dropped. A watch still sending after [Pacing.STREAM_QUIET_LIMIT] is
     * not written to at all.
     */
    private suspend fun awaitStreamQuiet(label: String, quiet: Duration) {
        val started = timeSource.markNow()
        while (true) {
            val sincePiece = lastFramePiece?.elapsedNow() ?: return
            val open = decoderLock.withLock { decoder.inFrame }
            if (open && sincePiece >= Pacing.ANSWER_QUIET) {
                decoderLock.withLock { decoder.reset() }
                log?.note("~ $label: a frame the watch began stayed unfinished for ${Pacing.ANSWER_QUIET}; dropped before writing")
                continue
            }
            val wait = maxOf(
                (if (open) Pacing.ANSWER_QUIET else quiet) - sincePiece,
                lastStrayPiece.remaining(Pacing.ANSWER_QUIET + quiet),
            )
            if (!wait.isPositive()) return
            if (started.elapsedNow() + wait > Pacing.STREAM_QUIET_LIMIT) throw WatchStillSendingException(label)
            delay(wait)
        }
    }

    /** Acknowledges [event] with Hub's "success" (`07 40 01`), whatever the event says. */
    private suspend fun acknowledgeEvent(event: ShortPacket) {
        val ack = IdoCommands.acknowledge()
        log?.note("> event acknowledgement: ${SyncLog.hex(ack.encode())}, for ${SyncLog.describe(event)}")
        writePieces("event acknowledgement", listOf(ack.encode()))
        acknowledgedEvents++
    }

    /** Checks a request against what this connection and the sync have sent; refuses it before any byte is made. */
    private fun admit(request: SyncRequest): SyncLedger.FetchKind? = when (request) {
        is SyncRequest.Announce -> {
            if (announcedTypes != null) refuse("the sync round was already announced on this connection")
            ledger.admitAnnouncement(request.types)
            null
        }
        is SyncRequest.Fetch -> {
            val announced = announcedTypes ?: refuse("${request.label} before the round was announced on this connection")
            if (request.type !in announced) refuse("${request.label}: not announced on this connection")
            open?.let { refuse("${request.label} while the record of '${it.label}' is still open") }
            ledger.admitFetch(request.type, request.flag)
        }
        is SyncRequest.Close -> {
            val fetched = open
            if (fetched == null || fetched.type != request.type || fetched.flag != request.flag) {
                refuse("${request.label} while ${fetched?.let { "the record of '${it.label}'" } ?: "no record"} is open")
            }
            null
        }
    }

    private fun accepted(request: SyncRequest, kind: SyncLedger.FetchKind?) {
        when (request) {
            is SyncRequest.Announce -> {
                announcedTypes = request.types
                ledger.announced(request.types)
            }
            is SyncRequest.Fetch -> {
                open = request
                ledger.fetchWritten(request.type, request.flag, kind ?: SyncLedger.FetchKind.FIRST)
            }
            is SyncRequest.Close -> open = null
        }
    }

    private fun fetchFailed(fetch: SyncRequest.Fetch, failure: Throwable) {
        when {
            failure is ExchangeTimeoutException && failure.framesReceived == 0 -> ledger.unanswered(fetch.type, fetch.flag)
            failure is CancellationException && stopRequested -> ledger.stopped(fetch.type, fetch.flag)
            else -> ledger.broken(fetch.type, fetch.flag)
        }
    }

    private fun refuse(reason: String): Nothing = throw RequestRefusedException(reason)

    private fun latch(reason: String) {
        if (mutableState.value != SessionState.Closed) mutableState.value = SessionState.Latched(reason)
    }

    private fun ensureLinkUp(label: String) {
        if (linkLost) throw LinkLostException(label)
    }

    private fun nextSequence(): Int = sequence.also { sequence = (sequence + 1) and 0xFFFF }

    private fun TimeMark?.remaining(after: Duration): Duration =
        if (this == null) Duration.ZERO else (after - elapsedNow()).coerceAtLeast(Duration.ZERO)

    // ---- writing and collecting

    private suspend fun <T> transact(label: String, pieces: List<ByteArray>, collect: suspend (ReceiveChannel<WatchMessage>) -> T): T {
        val box = Channel<WatchMessage>(Channel.UNLIMITED)
        val piecesBefore = framePieces
        // Listen before writing, so no part of the answer can be missed.
        inbox = box
        try {
            ensureLinkUp(label)
            writePieces(label, pieces)
            return collect(box)
        } catch (e: Throwable) {
            // An answer cut off while the watch was sending: what follows of it is a stray stream.
            if (framePieces != piecesBefore) lastStrayPiece = lastFramePiece
            throw e
        } finally {
            inbox = null
            box.close()
            lastExchangeEnd = timeSource.markNow()
        }
    }

    private suspend fun writePieces(label: String, pieces: List<ByteArray>) {
        completedByLength = null
        try {
            for (piece in pieces) {
                if (piece.size > Fit100Gatt.MAX_WRITE_PIECE) refuse("'$label' has a piece of ${piece.size} bytes, more than ${Fit100Gatt.MAX_WRITE_PIECE}")
                ensureLinkUp(label)
                log?.written(piece)
                val written = try {
                    withTimeoutOrNull(Pacing.WRITE) { link.write(piece) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    linkLost = true
                    throw LinkLostException(label, e)
                }
                if (written == null) throw WriteTimeoutException(label)
            }
        } finally {
            lastWriteEnd = timeSource.markNow()
        }
    }

    private suspend fun receive(label: String, box: ReceiveChannel<WatchMessage>, timeout: Duration): WatchMessage? =
        withTimeoutOrNull(timeout) {
            val result = box.receiveCatching()
            result.getOrNull() ?: throw LinkLostException(label, result.exceptionOrNull())
        }

    private fun answers(request: SyncRequest, frame: V3Frame): Boolean = when (request) {
        is SyncRequest.Announce -> frame.frameId == V3Frame.FRAME_ID_SYNC_TYPES
        is SyncRequest.Fetch -> IdoCommands.isSyncAnswer(frame, IdoCommands.OP_FETCH, request.type)
        is SyncRequest.Close -> IdoCommands.isSyncAnswer(frame, IdoCommands.OP_CLOSE, request.type)
    }

    /**
     * Collects the answer frames of [request]: the first matching frame for an announcement or a
     * close. For a fetch, every matching frame until the record they rebuild holds exactly the
     * bytes its own header declares ([DeclaredRecordSize], Hub's `FRAME_LENGTH` rule): the answer
     * is then complete and the exchange ends at once. An answer that never gets there (no readable
     * header, a record shorter or longer than declared, a second record) ends the old way, when the
     * watch has been quiet for [Pacing.ANSWER_QUIET]. A corrupt piece does not end the exchange:
     * the watch is still sending, so the session listens on until it is quiet and only then reports
     * the corrupt answer. Frames are collected into [frames], so they outlive an exchange that ends
     * early.
     *
     * Either way the log says how the answer ended. A frame the watch still sends after an answer
     * that was complete by length is not collected; it is noted (see [heard]), and the next write
     * waits until the watch is quiet again (rule 5, [awaitStreamQuiet]).
     */
    private suspend fun collectFrames(request: SyncRequest, box: ReceiveChannel<WatchMessage>, frames: MutableList<V3Frame>): V3Response {
        val untilComplete = request.isFetch
        val firstFrame = if (untilComplete) Pacing.FETCH_FIRST_FRAME else Pacing.FRAMED_FIRST_FRAME
        val written = timeSource.markNow()
        val size = if (untilComplete) DeclaredRecordSize() else null
        var ignored = 0
        var corrupt: String? = null
        while (true) {
            val timeout = if (frames.isNotEmpty() || corrupt != null) Pacing.ANSWER_QUIET else firstFrame
            val message = receive(request.label, box, timeout)
            if (message == null) {
                if (corrupt != null) throw CorruptAnswerException(request.label, corrupt)
                if (frames.isNotEmpty() && untilComplete) {
                    noteQuietEnding(request.label, size!!.status)
                    break
                }
                log?.note("~ ${request.label}: quiet for $timeout")
                throw ExchangeTimeoutException(request.label, frames.size)
            }
            when (message) {
                is WatchMessage.Corrupt -> {
                    log?.decoded(message, "kept listening until the watch is quiet")
                    if (corrupt == null) corrupt = message.reason
                }
                is WatchMessage.Packet -> {
                    log?.decoded(message, "not the answer")
                    ignored++
                }
                is WatchMessage.Frame -> {
                    if (!answers(request, message.frame)) {
                        log?.decoded(message, "not the answer")
                        ignored++
                        continue
                    }
                    log?.decoded(message, "answer frame ${frames.size + 1}")
                    frames += message.frame
                    if (frames.size > Pacing.MAX_ANSWER_FRAMES) throw AnswerTooLargeException(request.label, frames.size)
                    if (!untilComplete && corrupt == null) break
                    val status = size?.accept(message.frame)
                    if (status is DeclaredRecordSize.Status.Complete && corrupt == null) {
                        log?.note("= ${request.label}: complete by length at +${written.elapsedNow().inWholeMilliseconds} ms (declared end ${status.declaredEnd}, collected ${status.collected}); the answer ends here")
                        completedByLength = CompletedByLength(request.label, timeSource.markNow())
                        break
                    }
                }
            }
        }
        return V3Response(frames.toList(), ignored)
    }

    /** Notes in the log why a fetch answer ended by the watch's silence instead of by its declared size. */
    private fun noteQuietEnding(label: String, status: DeclaredRecordSize.Status) {
        val why = when (status) {
            is DeclaredRecordSize.Status.Undecided -> status.reason
            is DeclaredRecordSize.Status.Short -> "the record is shorter than its header declares"
            else -> "no answer frame"
        }
        log?.note("= $label: not complete by length ($why; declared end ${status.declaredEnd ?: "unknown"}, collected ${status.collected}); ended by ${Pacing.ANSWER_QUIET} of quiet")
    }

    /** The answer packet, or null when none came within the command's [ConnectCommand.answerTime]. */
    private suspend fun collectPacket(command: ConnectCommand, box: ReceiveChannel<WatchMessage>): ShortPacket? {
        val deadline = timeSource.markNow() + command.answerTime
        while (true) {
            val remaining = -deadline.elapsedNow()
            if (!remaining.isPositive()) return null
            val message = receive(command.label, box, remaining) ?: return null
            if (message is WatchMessage.Packet && command.isAnswer(message.packet)) {
                log?.decoded(message, "answer")
                return message.packet
            }
            // Frames, other packets and corrupt chunks are not the answer; keep waiting within the time.
            log?.decoded(message, "not the answer")
        }
    }

    // ---- the listener

    private suspend fun listen() {
        var failure: Throwable? = null
        try {
            link.incoming.collect { chunk -> heard(chunk) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        } finally {
            connectionGone(failure)
        }
    }

    private suspend fun heard(chunk: ByteArray) {
        log?.notified(chunk)
        if (chunk.isNotEmpty() && chunk[0].toInt() and 0xFF == V3Frame.COMMAND) {
            val now = timeSource.markNow()
            lastFramePiece = now
            framePieces++
            // A piece after an answer complete by length belongs to no exchange, even while that
            // exchange is still handing its answer back.
            val late = completedByLength
            if (inbox == null || late != null) lastStrayPiece = now
            if (late != null && !late.noted) {
                late.noted = true
                log?.note("= ${late.label}: a frame piece arrived ${late.at.elapsedNow().inWholeMilliseconds} ms after the answer was complete by length; not collected, and nothing is written until the watch is quiet")
            }
        }
        val messages = decoderLock.withLock { decoder.feed(chunk) }
        for (message in messages) {
            if (message is WatchMessage.Packet && IdoCommands.isWatchEvent(message.packet)) {
                log?.decoded(message, "watch event: acknowledged before the next request")
                events.trySend(message.packet)
                eventArrived.trySend(Unit)
                continue
            }
            val box = inbox
            if (box == null || box.trySend(message).isFailure) log?.decoded(message, "no exchange open: dropped")
        }
    }

    private fun connectionGone(failure: Throwable?) {
        linkLost = true
        while (true) if (events.tryReceive().isFailure) break
        inbox?.close(failure)
        if (!closed) {
            log?.note("link: the notification stream ended (connection gone); the running exchange, pending events and any half-collected frame are dropped")
        }
    }
}

/** A second request was attempted while one was in flight; it was not sent. */
class ExchangeBusyException(label: String) : IllegalStateException("'$label' rejected: another request is in flight")

/** The session is latched after a failure or a stop; nothing was sent. */
class SessionLatchedException(reason: String) : IllegalStateException("session is latched ($reason); reset() first")

class SessionClosedException : IllegalStateException("session is closed")

class ExchangeAbortedException(label: String) : RuntimeException("'$label' was aborted")

/** A request that was sent but did not produce a usable answer. */
open class ExchangeFailedException(message: String) : RuntimeException(message)

class ExchangeTimeoutException(label: String, val framesReceived: Int) :
    ExchangeFailedException("'$label' timed out after $framesReceived frame(s)")

class CorruptAnswerException(label: String, reason: String) : ExchangeFailedException("'$label' got a corrupt answer: $reason")

class AnswerTooLargeException(label: String, frames: Int) : ExchangeFailedException("'$label' answer exceeded $frames frames")

/** The watch kept sending past [Pacing.STREAM_QUIET_LIMIT]; nothing was written into its stream. */
class WatchStillSendingException(label: String) :
    ExchangeFailedException("'$label' not written: the watch was still sending after ${Pacing.STREAM_QUIET_LIMIT}")

/** The BLE link went away (or a write failed) during an exchange. */
class LinkLostException(label: String, cause: Throwable? = null) :
    ExchangeFailedException("link lost during '$label'" + (cause?.message?.let { ": $it" } ?: "")) {
    init {
        if (cause != null) initCause(cause)
    }
}

/** The BLE stack did not accept a write in time. */
class WriteTimeoutException(label: String) : ExchangeFailedException("'$label' could not be written in time")

/** The GPS assist push's label in the log and in refusals. */
private const val ASSIST_PUSH = "GPS assist push"

/** A link that carries fewer file bytes per piece than this would keep the watch busy for far too long. */
private const val MIN_ASSIST_CHUNK = 64
