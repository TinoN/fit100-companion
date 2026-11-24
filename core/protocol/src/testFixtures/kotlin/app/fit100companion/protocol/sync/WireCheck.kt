package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage

/** One chunk on the wire: a phone write or a watch notification, with its time. */
class WireChunk(val atMillis: Long, val fromPhone: Boolean, val bytes: ByteArray)

/**
 * Checks what crossed the wire on one connection against the freeze-safety rules of
 * `docs/fit100-protocol.md` (section 1.3), from the outside: only the bytes and their times count,
 * not what the code meant to do. The documented request shapes are written out here on their own,
 * from the reference's tables, so the check does not trust the code it checks.
 *
 * [violations] returns one line per broken rule; an empty list means the connection was gentle.
 */
object WireCheck {
    /** The connect sequence's short commands (section 3.3), by command and key. */
    private val CONNECT_COMMANDS = setOf(0x02 to 0x01, 0x02 to 0x02, 0x02 to 0x07, 0x02 to 0xEB, 0x02 to 0x05, 0x03 to 0x23, 0x03 to 0x01, 0x02 to 0x22)

    /** The one-time bind (section 3.2), allowed only in Hub's exact shape `04 01 F1 01 01 02 <os version> 01 11`. */
    private val BIND = 0x04 to 0x01

    /**
     * The set-units command (section 3.4), allowed only in Hub's shape `03 11 01 01 01 50 <language> <1|2> 50 01 <0..6>`:
     * metric units, 80 cm strides, GPS stride calibration on, an IDO language code, a clock format and a weekday.
     */
    private val SET_UNITS = 0x03 to 0x11

    private fun isHubSetUnits(p: ShortPacket): Boolean {
        val b = p.payload.map { it.toInt() and 0xFF }
        return b.size == 9 && b[0] == 1 && b[1] == 1 && b[2] == 1 && b[3] == 80 && b[4] in 1..39 && b[5] in 1..2 &&
            b[6] == 80 && b[7] == 1 && b[8] in 0..6
    }

    private fun isHubBind(p: ShortPacket): Boolean {
        val b = p.payload
        return b.size == 7 && (b[0].toInt() and 0xFF) == 0xF1 && b[1].toInt() == 1 && b[2].toInt() == 1 && b[3].toInt() == 2 &&
            b[5].toInt() == 1 && b[6].toInt() == 0x11
    }

    /** Type code to the one today flag the round asks it with (section 6.3). */
    val DOCUMENTED_TYPES: Map<Int, Int> = mapOf(0x08 to 1, 0x07 to 1, 0x03 to 1, 0x01 to 1, 0x04 to 0, 0x05 to 0, 0x02 to 1, 0x06 to 0)

    /** The daily type codes whose stored past days or nights the history phase asks for with today flag 0 (section 6.5). */
    val STORED_TYPES: Set<Int> = setOf(0x08, 0x07, 0x03, 0x01, 0x02)

    /** Workouts and tracks: the round asks them again while their close answer says "has next" 1. */
    private val DRAINED_IN_ROUND: Set<Int> = setOf(0x04, 0x05, 0x06)

    private const val MAX_FOLLOW_UPS = 8

    /** A close this long after its fetch ends a fetch its 60 s cut off (the budget runs from before the quiet time). */
    private const val BUDGET_CUT = 55_000L
    private const val MAX_STORED_RECORDS = 14

    private const val MAX_PIECE = 244
    private const val PAUSE = 300L
    private const val QUIET_BEFORE_FETCH = PAUSE
    private const val ANSWER_QUIET = 3000L
    private const val SHORT_ANSWER = 3000L
    private const val BIND_ANSWER = 15000L
    private const val FETCH_FIRST_FRAME = 15000L
    private const val FRAMED_FIRST_FRAME = 10000L
    private const val SETTLE_AFTER_STALL = 4000L

    enum class Kind { CONNECT, ACK, ANNOUNCE, FETCH, CLOSE, FORBIDDEN }

    /**
     * A request the phone wrote, reassembled from its pieces: the time of its first and last
     * piece, and [order], the place of its first piece in the transcript (two chunks of the same
     * millisecond are told apart by their order).
     */
    class Request(val at: Long, val end: Long, val message: WatchMessage, val order: Int) {
        val frame: V3Frame? get() = (message as? WatchMessage.Frame)?.frame
        val packet: ShortPacket? get() = (message as? WatchMessage.Packet)?.packet

        val kind: Kind
            get() {
                packet?.let { p ->
                    return when {
                        p.command == 0x07 && p.key == 0x40 -> Kind.ACK
                        p.command to p.key in CONNECT_COMMANDS -> Kind.CONNECT
                        p.command to p.key == BIND && isHubBind(p) -> Kind.CONNECT
                        p.command to p.key == SET_UNITS && isHubSetUnits(p) -> Kind.CONNECT
                        else -> Kind.FORBIDDEN
                    }
                }
                val f = frame ?: return Kind.FORBIDDEN
                return when {
                    f.frameId == V3Frame.FRAME_ID_SYNC_TYPES -> Kind.ANNOUNCE
                    f.frameId == V3Frame.FRAME_ID_SYNC && f.payload.size == 5 && f.payload[0].toInt() == 0 -> Kind.FETCH
                    f.frameId == V3Frame.FRAME_ID_SYNC && f.payload.size == 5 && f.payload[0].toInt() == 1 -> Kind.CLOSE
                    else -> Kind.FORBIDDEN
                }
            }

        /** The type code of a fetch or close. */
        val code: Int? get() = frame?.takeIf { kind == Kind.FETCH || kind == Kind.CLOSE }?.payload?.get(1)?.toInt()?.and(0xFF)

        /** The today flag of a fetch or close. */
        val flag: Int? get() = frame?.takeIf { kind == Kind.FETCH || kind == Kind.CLOSE }?.payload?.get(2)?.toInt()?.and(0xFF)

        /** A fetch or close of the history phase: a stored past day or night, today flag 0 for a daily type. */
        val stored: Boolean get() = code in STORED_TYPES && flag == 0

        override fun toString(): String = "${kind.name.lowercase()}" + (code?.let { " %02x".format(it) + if (stored) " stored" else "" } ?: packet?.let { " %02x %02x".format(it.command, it.key) } ?: "") + " at $at ms"
    }

    /** Something the watch sent, with its time and the place of its last piece in the transcript. */
    class Heard(val at: Long, val message: WatchMessage, val order: Int) {
        val isEvent: Boolean get() = (message as? WatchMessage.Packet)?.packet?.let { it.command == 0x07 && it.key == 0x40 } == true
    }

    /** The phone's requests, in order. */
    fun requests(transcript: List<WireChunk>): List<Request> {
        val decoder = NotificationDecoder()
        val out = mutableListOf<Request>()
        var start: Pair<Long, Int>? = null
        for ((order, chunk) in transcript.withIndex()) {
            if (!chunk.fromPhone) continue
            val (startAt, startOrder) = start ?: (chunk.atMillis to order).also { start = it }
            decoder.feed(chunk.bytes).forEach { out += Request(startAt, chunk.atMillis, it, startOrder) }
            if (!decoder.inFrame) start = null
        }
        return out
    }

    /** What the watch sent, in order. */
    fun heard(transcript: List<WireChunk>): List<Heard> {
        val decoder = NotificationDecoder()
        return transcript.withIndex().filter { !it.value.fromPhone }.flatMap { (order, chunk) -> decoder.feed(chunk.bytes).map { Heard(chunk.atMillis, it, order) } }
    }

    /** Round fetches (with the type's round flag) per type code over all [transcripts] of one sync. */
    fun fetchCounts(vararg transcripts: List<WireChunk>): Map<Int, Int> =
        transcripts.flatMap(::requests).filter { it.kind == Kind.FETCH && !it.stored }.groupingBy { it.code!! }.eachCount()

    /** Stored-day fetches of the history phase per type code over all [transcripts] of one sync. */
    fun storedFetchCounts(vararg transcripts: List<WireChunk>): Map<Int, Int> =
        transcripts.flatMap(::requests).filter { it.kind == Kind.FETCH && it.stored }.groupingBy { it.code!! }.eachCount()

    fun violations(transcript: List<WireChunk>): List<String> {
        val problems = mutableListOf<String>()
        val requests = requests(transcript)
        val heard = heard(transcript)
        checkPieces(transcript, problems)
        checkShapes(requests, problems)
        checkOrder(requests, heard, problems)
        checkPacing(requests, heard, problems)
        checkEvents(requests, heard, problems)
        checkStream(transcript, problems)
        return problems
    }

    /** Rule 13: every write is at most 244 bytes; a request's pieces are not interleaved with other writes. */
    private fun checkPieces(transcript: List<WireChunk>, problems: MutableList<String>) {
        val decoder = NotificationDecoder()
        for (chunk in transcript.filter { it.fromPhone }) {
            if (chunk.bytes.size > MAX_PIECE) problems += "a write of ${chunk.bytes.size} bytes at ${chunk.atMillis} ms (more than $MAX_PIECE)"
            if (decoder.inFrame && chunk.bytes.firstOrNull()?.toInt()?.and(0xFF) != V3Frame.COMMAND) {
                problems += "a write at ${chunk.atMillis} ms landed between the pieces of a request"
            }
            decoder.feed(chunk.bytes).filterIsInstance<WatchMessage.Corrupt>().forEach { problems += "a corrupt request at ${chunk.atMillis} ms: ${it.reason}" }
        }
    }

    /** Rules 2, 8 and 10: only the connect sequence, acknowledgements and the sync round, in their one documented shape. */
    private fun checkShapes(requests: List<Request>, problems: MutableList<String>) {
        var expectedSequence = 0
        for (r in requests) {
            when (r.kind) {
                Kind.FORBIDDEN -> problems += "an undocumented request: ${r.message}"
                Kind.ANNOUNCE -> {
                    val p = r.frame!!.payload
                    if (p.size != 100) problems += "an announcement of ${p.size} bytes"
                    val codes = (0 until p.size / 5).map { p[it * 5].toInt() and 0xFF }.filter { it != 0 }
                    if (codes.any { it !in DOCUMENTED_TYPES }) problems += "an announcement of undocumented types: $codes"
                    if (codes.distinct() != codes) problems += "an announcement naming a type twice: $codes"
                    if (p.indices.any { it % 5 != 0 && p[it].toInt() != 0 }) problems += "an announcement with bytes outside the type slots"
                }
                Kind.FETCH, Kind.CLOSE -> {
                    val p = r.frame!!.payload
                    val code = p[1].toInt() and 0xFF
                    val flag = p[2].toInt() and 0xFF
                    when {
                        code !in DOCUMENTED_TYPES -> problems += "a request for undocumented type %02x".format(code)
                        r.stored -> Unit
                        flag != DOCUMENTED_TYPES[code] -> problems += "type %02x asked with today flag %d, not %d".format(code, flag, DOCUMENTED_TYPES[code])
                    }
                    if (p[3].toInt() != 0 || p[4].toInt() != 0) problems += "a sync request with nonzero bytes 3..4: $r"
                }
                Kind.CONNECT, Kind.ACK -> Unit
            }
            r.frame?.let { f ->
                if (f.sequence != expectedSequence) problems += "frame sequence ${f.sequence} where $expectedSequence was due ($r)"
                expectedSequence = f.sequence + 1
            }
        }
    }

    /**
     * The connect sequence first, each command once; one announcement; fetch and close in pairs,
     * one record open at a time, the close with the flag of its fetch. In the round each type is
     * fetched once, workouts and tracks again right after their close only when its answer said
     * "has next" 1 (at most 8 times), and a type whose fetch stalled once more later. The history
     * phase's stored fetches come last: for announced daily types, and for workouts and tracks the
     * rest of a queue whose last close answer said "has next" 1 once their 8 follow-ups were used
     * up or after other types; each type in one run of at most 14, each further one right after the
     * close before it was answered with "has next" 1, and never a round fetch after them.
     */
    private fun checkOrder(requests: List<Request>, heard: List<Heard>, problems: MutableList<String>) {
        val sent = mutableSetOf<Pair<Int, Int>>()
        var announced: Set<Int>? = null
        var open: Request? = null
        // The step before a fetch, acknowledgements left out: its close and whether its answer said "has next" 1.
        var previous: Request? = null
        val roundFetches = mutableMapOf<Int, Int>()
        val followUps = mutableMapOf<Int, Int>()
        val stalled = mutableSetOf<Int>()
        val retried = mutableSetOf<Int>()
        val storedRuns = mutableListOf<Int>()
        val storedFetches = mutableMapOf<Int, Int>()
        // The last close per type code, and the workout and track queues the history phase goes on with.
        val lastClose = mutableMapOf<Int, Request>()
        val queuesInHistory = mutableSetOf<Int>()
        for (r in requests) {
            when (r.kind) {
                Kind.CONNECT -> {
                    val p = r.packet!!
                    if (announced != null) problems += "$r after the announcement"
                    if (p.command to p.key == BIND && sent != setOf(0x02 to 0x01)) problems += "$r not right after the device info"
                    if (!sent.add(p.command to p.key)) problems += "$r sent twice on one connection"
                }
                Kind.ANNOUNCE -> {
                    if (announced != null) problems += "a second announcement on one connection ($r)"
                    val p = r.frame!!.payload
                    announced = (0 until p.size / 5).map { p[it * 5].toInt() and 0xFF }.filter { it != 0 }.toSet()
                }
                Kind.FETCH -> {
                    val code = r.code!!
                    val types = announced
                    if (types == null) problems += "$r before the announcement" else if (code !in types) problems += "$r for a type not announced on this connection"
                    open?.let { problems += "$r while ${it.code?.let { c -> "%02x".format(c) }} was still open" }
                    // A close the watch did not answer leaves its type stalled.
                    previous?.takeIf { it.kind == Kind.CLOSE && !it.stored && closeAnswer(it, r, heard) == null }?.let { stalled += it.code!! }
                    val afterOwnClose = previous?.let { it.kind == Kind.CLOSE && it.code == code && it.flag == r.flag } == true
                    val saidMore = afterOwnClose && closeAnswerSaidMore(previous, r, heard)
                    val asked = roundFetches[code] ?: 0
                    // The rest of a workout or track queue after the round: same flag as the round,
                    // so told apart by what came before it.
                    val restOfQueue = !r.stored && code in DRAINED_IN_ROUND && asked > 0 &&
                        !(afterOwnClose && saidMore && (followUps[code] ?: 0) < MAX_FOLLOW_UPS && code !in queuesInHistory) &&
                        !(code in stalled && code !in retried) &&
                        (code in queuesInHistory || lastClose[code]?.let { closeAnswerSaidMore(it, r, heard) } == true)
                    if (restOfQueue) queuesInHistory += code
                    if (r.stored || restOfQueue) {
                        if (storedRuns.lastOrNull() != code) {
                            if (code in storedRuns) problems += "$r: the stored ${"%02x".format(code)} asked again after another type"
                            storedRuns += code
                        } else if (!saidMore) {
                            problems += "$r: a stored record asked again although the close answer before it did not say has next 1"
                        }
                        val count = (storedFetches[code] ?: 0) + 1
                        storedFetches[code] = count
                        if (count > MAX_STORED_RECORDS) problems += "$r: more than $MAX_STORED_RECORDS stored records of one type"
                    } else {
                        if (storedRuns.isNotEmpty()) problems += "$r: a round fetch after the history phase began"
                        val count = asked
                        when {
                            count == 0 -> Unit
                            afterOwnClose && code in DRAINED_IN_ROUND && saidMore -> {
                                val n = (followUps[code] ?: 0) + 1
                                followUps[code] = n
                                if (n > MAX_FOLLOW_UPS) problems += "$r: more than $MAX_FOLLOW_UPS follow-ups"
                            }
                            afterOwnClose && code in DRAINED_IN_ROUND -> problems += "$r: asked again although its close answer did not say has next 1"
                            code in stalled && retried.add(code) -> Unit
                            else -> problems += "$r: a type asked again in the round"
                        }
                        roundFetches[code] = count + 1
                    }
                    open = r
                }
                Kind.CLOSE -> {
                    val fetch = open
                    if (fetch == null || fetch.code != r.code || fetch.flag != r.flag) problems += "$r while ${fetch?.toString() ?: "no type"} was open"
                    // A fetch that got no answer, or that its 60 s cut off, stalled: it may be asked once more.
                    val fetchAnswered = fetch != null && heard.any { it.order > fetch.order && it.order < r.order && answers(it) }
                    if (fetch != null && !fetch.stored && (!fetchAnswered || r.at - fetch.at >= BUDGET_CUT)) stalled += fetch.code!!
                    r.code?.let { lastClose[it] = r }
                    open = null
                }
                Kind.ACK, Kind.FORBIDDEN -> Unit
            }
            if (r.kind != Kind.ACK) previous = r
        }
    }

    /** True when the watch's answer to [close], heard before [next], said "has next" 1 (payload byte 13). */
    private fun closeAnswerSaidMore(close: Request, next: Request, heard: List<Heard>): Boolean =
        closeAnswer(close, next, heard)?.payload?.get(13)?.toInt() == 1

    /** The watch's answer to [close], heard before [next], or null when it did not answer. */
    private fun closeAnswer(close: Request, next: Request, heard: List<Heard>): V3Frame? = heard.filter { it.order > close.order && it.order < next.order }
        .mapNotNull { (it.message as? WatchMessage.Frame)?.frame }
        .firstOrNull { it.frameId == V3Frame.FRAME_ID_SYNC && it.payload.size > 13 && it.payload[0].toInt() == 1 && it.payload[1].toInt() and 0xFF == close.code }

    /** True when [message] is a data answer frame, which can only answer the fetch then open. */
    private fun answers(message: Heard): Boolean {
        val frame = (message.message as? WatchMessage.Frame)?.frame ?: return false
        return frame.frameId == V3Frame.FRAME_ID_SYNC && frame.payload.size >= 2 && frame.payload[0].toInt() == 0
    }

    /**
     * Rules 3 and 4: one request in flight and the quiet times. Each request goes out only after
     * the answer to the one before is complete, or after that request's answer time ran out, and
     * then only after the pause (1.5 s before a fetch); a close of a type that stalled is followed
     * by 4 s of silence. A fetch answer is complete when its record holds the bytes its header
     * declares ([completeByLength]) and nothing more came; any other fetch answer only after 3 s
     * of quiet.
     */
    private fun checkPacing(requests: List<Request>, heard: List<Heard>, problems: MutableList<String>) {
        val steps = requests.filter { it.kind != Kind.ACK }
        var previousFetchUnanswered = false
        for ((before, next) in steps.zipWithNext()) {
            val answers = heard.filter { !it.isEvent && it.order > before.order && it.order < next.order }
            val quiet = if (next.kind == Kind.FETCH) QUIET_BEFORE_FETCH else PAUSE
            val last = answers.maxOfOrNull { it.at }
            val blindClose = before.kind == Kind.CLOSE && previousFetchUnanswered
            val required = when {
                blindClose -> before.end + SETTLE_AFTER_STALL + quiet
                last == null -> before.end + when (before.kind) {
                    Kind.CONNECT -> (if (before.packet?.let { it.command to it.key } == BIND) BIND_ANSWER else SHORT_ANSWER) + PAUSE
                    Kind.FETCH -> FETCH_FIRST_FRAME + PAUSE
                    Kind.CLOSE -> FRAMED_FIRST_FRAME + SETTLE_AFTER_STALL + quiet
                    else -> FRAMED_FIRST_FRAME + PAUSE
                }
                before.kind == Kind.FETCH -> {
                    val data = answers.filter(::answers)
                    val complete = completeByLength(data.map { (it.message as WatchMessage.Frame).frame })
                    if (complete == data.size && answers.last().order == data.last().order) data.last().at + quiet else last + ANSWER_QUIET + PAUSE
                }
                else -> last + quiet
            }
            if (next.at < required) problems += "$next came ${required - next.at} ms too early after $before"
            previousFetchUnanswered = before.kind == Kind.FETCH && last == null
        }
    }

    /**
     * How many of the data answer [frames] it took until their record held exactly the bytes its
     * header declares (25 header bytes, then head size at payload 7..8 and detail size at payload
     * 9..12), each further frame continuing at the content offset (payload 3..4) where the one
     * before ended; null when it never did, written out here from the reference (section 6.4).
     */
    private fun completeByLength(frames: List<V3Frame>): Int? {
        fun u(payload: ByteArray, at: Int, size: Int): Long = (0 until size).fold(0L) { acc, i -> acc or ((payload[at + i].toLong() and 0xFF) shl (8 * i)) }
        var declared = 0L
        var content = 0L
        for ((index, frame) in frames.withIndex()) {
            val payload = frame.payload
            if (payload.size < 14) return null
            val offset = u(payload, 3, 2)
            if (index == 0) {
                if (offset != 0L) return null
                declared = u(payload, 7, 2) + u(payload, 9, 4)
            } else if (offset != content) {
                return null
            }
            content += payload.size - 14
            if (content == declared) return index + 1
            if (content > declared) return null
        }
        return null
    }

    /** Rule 12: every watch event is acknowledged once, with Hub's `07 40 01`, before the next request. */
    private fun checkEvents(requests: List<Request>, heard: List<Heard>, problems: MutableList<String>) {
        val events = heard.filter { it.isEvent }
        val acks = requests.filter { it.kind == Kind.ACK }.toMutableList()
        for (event in events) {
            val packet = (event.message as WatchMessage.Packet).packet
            val ack = acks.firstOrNull { it.order > event.order }
            val nextRequest = requests.firstOrNull { it.kind != Kind.ACK && it.order > event.order }
            if (ack == null) {
                problems += "the watch event at ${event.at} ms was never acknowledged"
                continue
            }
            acks -= ack
            if (!ack.packet!!.payload.contentEquals(byteArrayOf(0x01))) problems += "the acknowledgement at ${ack.at} ms of the event ${SyncLog.describe(packet)} is not 07 40 01"
            if (nextRequest != null && nextRequest.order < ack.order) problems += "$nextRequest went out before the event at ${event.at} ms was acknowledged"
        }
        acks.forEach { problems += "an acknowledgement at ${it.at} ms without a watch event" }
    }

    /** Rule 5: nothing is written while the watch is in the middle of sending a frame. */
    private fun checkStream(transcript: List<WireChunk>, problems: MutableList<String>) {
        val watch = NotificationDecoder()
        for (chunk in transcript) {
            if (chunk.fromPhone) {
                if (watch.inFrame) problems += "the phone wrote at ${chunk.atMillis} ms while the watch was in the middle of a frame"
            } else {
                watch.feed(chunk.bytes)
            }
        }
    }
}
