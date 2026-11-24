package app.fit100companion.protocol.sync

import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import kotlinx.coroutines.delay

/**
 * A watch that follows our protocol reference like a Fit100 M: it answers the connect queries, the sync announcement, sends the records configured per type for a fetch, and confirms
 * every close, each answer carrying the sequence number of the request it answers. It talks
 * through the two send functions, so it can sit behind a [FakeWatchLink] or a fake GATT transport.
 *
 * Like a Fit100 M, it keeps a queue of stored records per type ([stored]):
 * a fetch with today flag 0 is answered with the oldest record not acknowledged yet, the close is
 * the acknowledgement, and only the close answer says "has next" (byte 13), while the data answer
 * always carries 0 there.
 *
 * [replaying] sets it up as a Fit100 M in one reference round of the synthetic fixtures: their
 * connect answers, their records as single frames, their close answers, the old sleep code `0x09`
 * left unanswered, and the watch events at their moments.
 */
class ScriptedWatch(
    private val sendFrame: suspend (V3Frame) -> Unit,
    private val sendPacket: suspend (ShortPacket) -> Unit,
) {
    /**
     * The record (record coordinates) answered to every fetch of a type code that [stored] does not
     * serve: the running day for a daily type, or a fixed answer. At most one: the watch serves one
     * record per fetch (`docs/fit100-protocol.md`, section 6.4), and the phone ends the answer when
     * that record is complete by its declared size.
     */
    val records = mutableMapOf<Int, List<ByteArray>>()

    /** Answers handed out one per fetch, per type code, whatever the flag, before [stored] and [records] apply. */
    val queued = mutableMapOf<Int, ArrayDeque<ByteArray>>()

    /**
     * The records the watch keeps stored and has not handed over yet, per type code, oldest first:
     * past days and nights of a daily type, or workouts and tracks. A fetch with today flag 0 is
     * answered with the first one; a close with flag 0 acknowledges it, so it is gone, and the
     * close answer says "has next" 1 while more wait. Without that close the same record is served
     * again. An empty queue answers a flag-0 fetch with an empty record, and so does a daily type
     * without a queue. A close with today flag 1 says "has next" 1 while the type's queue holds
     * records, as a Fit100 M does.
     */
    val stored = mutableMapOf<Int, ArrayDeque<ByteArray>>()

    /** Type codes whose close answer says the watch holds more ("has next" 1) while [queued] still holds answers for them. */
    val hasNextWhileQueued = mutableSetOf<Int>()

    /** Type codes whose flag-0 fetch the watch never answers, while it answers their flag-1 fetch. */
    val silentStored = mutableSetOf<Int>()

    /** Answers a short request this script does not know, such as the GPS assist transfer; null (or no hook) leaves it unanswered. */
    var otherAnswer: (suspend (ShortPacket) -> ShortPacket?)? = null

    /** Content bytes per frame when a record is sent; a record longer than this goes out in several frames. */
    var contentPerFrame = 150

    /** Exact close answers (whole frames as notified, CRC included), per type code; others follow the reference's rule. */
    val closeAnswers = mutableMapOf<Int, ByteArray>()

    /** Exact answers to short requests (whole packets as notified), by command and key, instead of the built-in ones. */
    val shortAnswers = mutableMapOf<Pair<Int, Int>, ByteArray>()

    /** Type codes whose fetch or close the watch never answers. */
    val silentFetch = mutableSetOf<Int>()
    val silentClose = mutableSetOf<Int>()
    var answerAnnouncement = true

    /** The payload of the announcement answer: the data-held indicator. */
    var announcementAnswer: ByteArray = byteArrayOf(0x46, 0x07, 0, 0, 0)

    /** Delay before each frame or packet the watch sends. */
    var frameDelayMillis = 20L

    var featureTable = byteArrayOf(0xFB.toByte(), 0x0A, 0xFF.toByte(), 0x43, 0x3F, 0x6F, 0x68, 0x15, 0x3F, 0x0A, 0x88.toByte(), 0, 2, 0, 0x51, 0xCF.toByte(), 0x63, 0x3F)
    var batteryPercent = 83

    /** Short requests the watch never answers, as (command, key). */
    val silentShort = mutableSetOf<Pair<Int, Int>>()

    /**
     * The bound flag the device info reports (`p6`, section 3.2). Null answers the device info with
     * a short payload that carries no flag. False is a watch never set up with a phone: it answers
     * the bind `04 01 00 00` ("bound", no authorization) and reports itself bound from then on; a
     * bound watch answers a bind `04 01 02 00` ("bound already").
     */
    var bound: Boolean? = null

    /** Every bind the watch received, in order. */
    val binds = mutableListOf<ShortPacket>()

    /**
     * The IDO code of the language the watch shows, as it reports it in `02 22`; English (2), as
     * after a factory reset. A set-units command (`03 11`) changes it, as on the watch.
     */
    var language = 2

    /** Every set-units command the watch received, in order. */
    val setUnits = mutableListOf<ShortPacket>()

    /**
     * When set, the watch sends this whole event packet [eventDuringConnectDelayMillis] after the
     * first connect request (device info), answered or not, as a Fit100 M sends one early in
     * the first connect after pairing.
     */
    var eventDuringConnect: ByteArray? = null
    var eventDuringConnectDelayMillis = SyntheticSync.BIND_EVENT_DELAY_MILLIS

    /** When set, the watch sends this whole event packet [eventAfterAnnounceDelayMillis] after its announcement answer. */
    var eventAfterAnnounce: ByteArray? = null
    var eventAfterAnnounceDelayMillis = SyntheticSync.ANNOUNCE_EVENT_DELAY_MILLIS
    val extendedFeatureTable = byteArrayOf(0x24, 0, 0x40, 0xBF.toByte(), 0x38, 0x2C, 0xB3.toByte(), 0xFF.toByte(), 0x0B, 0x99.toByte(), 0, 0x60, 0x95.toByte(), 0xDF.toByte(), 6, 1, 0, 0x14)

    /** Every framed request the watch received, in order. */
    val framedRequests = mutableListOf<V3Frame>()

    /** A close the watch answered: the type code, the flag, and the "has next" byte it answered with. */
    data class Acknowledged(val code: Int, val flag: Int, val hasNext: Int)

    /** Every close the watch answered, in order. */
    val acknowledged = mutableListOf<Acknowledged>()

    /** The 14-byte header (payload bytes 0..13) of the last data answer per type, for its close answer. */
    private val lastHeader = mutableMapOf<Int, ByteArray>()

    /** Type codes whose last fetch was answered with the first record of their [stored] queue, which a flag-0 close acknowledges. */
    private val awaitingAcknowledgement = mutableSetOf<Int>()

    suspend fun answer(request: V3Frame) {
        framedRequests += request
        val seq = request.sequence
        when (request.frameId) {
            V3Frame.FRAME_ID_SYNC_TYPES -> if (answerAnnouncement) {
                emit(V3Frame(V3Frame.FRAME_ID_SYNC_TYPES, seq, announcementAnswer))
                eventAfterAnnounce?.let { event ->
                    delay(eventAfterAnnounceDelayMillis)
                    sendPacket(ShortPacket.decode(event))
                }
            }
            V3Frame.FRAME_ID_SYNC -> {
                val op = request.payload[0].toInt()
                val type = request.payload[1].toInt() and 0xFF
                val today = request.payload[2].toInt()
                if (op == 0 && type !in silentFetch && !(today == 0 && type in silentStored)) {
                    val queue = stored[type]
                    val daily = SyncDataType.ofCode(type)?.daily == true
                    awaitingAcknowledgement -= type
                    val held = queued[type]?.removeFirstOrNull()?.let(::listOf)
                        ?: when {
                            today == 0 && queue != null -> listOfNotNull(queue.firstOrNull()).also { if (it.isNotEmpty()) awaitingAcknowledgement += type }
                            today == 0 && daily -> emptyList()
                            else -> records[type].orEmpty()
                        }
                    require(held.size <= 1) { "the watch serves one record per fetch; type 0x%02x was given %d".format(type, held.size) }
                    held.forEach { record ->
                        lastHeader[type] = record.copyOfRange(11, 25)
                        RecordFixtures.framesFor(record, contentPerFrame, firstSequence = seq).forEach { emit(it) }
                    }
                    if (held.isEmpty()) {
                        val header = RecordFixtures.dailyRecord(type, ByteArray(0), ByteArray(0), today).copyOfRange(11, 25)
                        lastHeader[type] = header
                        emit(V3Frame(V3Frame.FRAME_ID_SYNC, seq, header))
                    }
                }
                if (op == 1 && type !in silentClose) {
                    val queue = stored[type]
                    if (today == 0 && queue != null && type in awaitingAcknowledgement) queue.removeFirstOrNull()
                    awaitingAcknowledgement -= type
                    val exact = closeAnswers[type]?.let(V3Frame::decode)?.takeIf { today == RecordFixtures.roundFlag(type) && queue == null }
                    val close = exact ?: closeAnswer(type, today, seq)
                    if (exact == null && queue.orEmpty().isNotEmpty()) close.payload[13] = 1
                    if (type in hasNextWhileQueued && queued[type].orEmpty().isNotEmpty()) close.payload[13] = 1
                    acknowledged += Acknowledged(type, today, close.payload[13].toInt())
                    emit(close)
                }
            }
        }
    }

    suspend fun answer(request: ShortPacket) {
        val kind = request.command to request.key
        if (kind == (0x02 to 0x01)) {
            eventDuringConnect?.let { event ->
                delay(eventDuringConnectDelayMillis)
                sendPacket(ShortPacket.decode(event))
            }
        }
        if (kind == (0x04 to 0x01) && bound != null) binds += request
        if (kind in silentShort) return
        if (kind == (0x03 to 0x11)) {
            setUnits += request
            request.payload.getOrNull(4)?.let { language = it.toInt() and 0xFF }
        }
        bound?.takeIf { kind == (0x04 to 0x01) }?.let { already ->
            bound = true
            delay(frameDelayMillis)
            sendPacket(ShortPacket(0x04, 0x01, byteArrayOf(if (already) 2 else 0, 0)))
            return
        }
        val reply = shortAnswers[kind]?.let(ShortPacket::decode)?.payload ?: when (kind) {
            0x02 to 0x01 -> bound?.let { b -> SyntheticSync.deviceInfoPayload(bound = b) } ?: byteArrayOf(0x11, 0x22)
            0x02 to 0x02 -> featureTable
            0x02 to 0x07 -> extendedFeatureTable
            0x03 to 0x23 -> byteArrayOf(0)
            0x02 to 0xEB -> byteArrayOf(1, 2, 3, 0)
            0x02 to 0x05 -> byteArrayOf(0, 0x10, 0x0F, 0, batteryPercent.toByte())
            0x03 to 0x01 -> byteArrayOf(0)
            0x03 to 0x11 -> byteArrayOf()
            0x02 to 0x22 -> byteArrayOf(1, 1, 1, language.toByte())
            else -> {
                otherAnswer?.invoke(request)?.let { answer ->
                    delay(frameDelayMillis)
                    sendPacket(answer)
                }
                return
            }
        }
        delay(frameDelayMillis)
        sendPacket(ShortPacket(request.command, request.key, reply))
    }

    /**
     * The close answer by the reference's rule (section 6.4): the header of the type's data answer
     * with the operation 01, detail size 0, no "has next" and no head bytes.
     */
    private fun closeAnswer(type: Int, today: Int, sequence: Int): V3Frame {
        val header = (lastHeader[type] ?: RecordFixtures.dailyRecord(type, ByteArray(0), ByteArray(0), today).copyOfRange(11, 25)).copyOf()
        header[0] = 1
        for (i in 9..13) header[i] = 0
        return V3Frame(V3Frame.FRAME_ID_SYNC, sequence, header)
    }

    private suspend fun emit(frame: V3Frame) {
        delay(frameDelayMillis)
        sendFrame(frame)
    }

    /** One reference round of the synthetic fixtures, ready to replay. */
    enum class Round { SYNC_1720, SYNC_1903 }

    companion object {
        /** A scripted watch answering through [link], its notifications cut at [chunkSize] bytes. */
        fun on(link: FakeWatchLink, chunkSize: Int = 64): ScriptedWatch {
            val watch = ScriptedWatch({ link.send(it, chunkSize) }, { link.send(it) })
            link.responder = { watch.answer(it) }
            link.shortResponder = { watch.answer(it) }
            return watch
        }

        /**
         * A Fit100 M as it answers in [round], behind [link]: the fixtures' connect answers,
         * records, announcement answer and close answers, notifications cut at 244 bytes as the
         * watch cuts them, the bind and the sleep fetch left unanswered, and the announcement's
         * watch event (plus the bind-wait event with [firstConnectAfterPairing]).
         */
        fun replaying(link: FakeWatchLink, round: Round, firstConnectAfterPairing: Boolean = false): ScriptedWatch =
            on(link, chunkSize = 244).apply {
                frameDelayMillis = 100
                contentPerFrame = Int.MAX_VALUE
                shortAnswers += SyntheticSync.connectAnswers
                featureTable = SyntheticSync.connectAnswers.getValue(0x02 to 0x02).copyOfRange(2, 20)
                // The old sleep code: this watch never answers it.
                silentFetch += 0x09
                silentClose += 0x09
                eventAfterAnnounce = SyntheticSync.announceEvent
                if (firstConnectAfterPairing) eventDuringConnect = SyntheticSync.bindEvent
                when (round) {
                    Round.SYNC_1720 -> {
                        announcementAnswer = V3Frame.decode(SyntheticSync.announceAnswer).payload
                        records[0x08] = listOf(SyntheticRecords.steps1720)
                        records[0x04] = listOf(SyntheticRecords.trainingEmpty1720)
                        records[0x05] = listOf(SyntheticRecords.gpsEmpty1720)
                        records[0x03] = listOf(SyntheticRecords.heartRate1720)
                        records[0x01] = listOf(SyntheticRecords.spo2Empty1720)
                        closeAnswers += SyntheticSync.closeAnswers
                    }
                    Round.SYNC_1903 -> {
                        announcementAnswer = V3Frame.decode(SyntheticSync.announceAnswer1811).payload
                        records[0x08] = listOf(SyntheticRecords.steps1903)
                        records[0x04] = listOf(SyntheticRun.training)
                        records[0x05] = listOf(SyntheticRun.gps)
                        records[0x03] = listOf(SyntheticRecords.heartRate1903)
                        records[0x01] = listOf(SyntheticRecords.spo2Empty1720)
                    }
                }
            }
    }
}

/**
 * Sync requests in the order written: "announce", "fetch 08", "close 08"; a request with another
 * flag than its type's round flag, a stored-day request of the history phase, as "fetch 08 stored".
 */
fun syncLog(requests: List<V3Frame>): List<String> = requests.map { request ->
    when (request.frameId) {
        V3Frame.FRAME_ID_SYNC_TYPES -> "announce"
        V3Frame.FRAME_ID_SYNC -> {
            val code = request.payload[1].toInt() and 0xFF
            val flag = request.payload[2].toInt() and 0xFF
            "%s %02x".format(if (request.payload[0].toInt() == 0) "fetch" else "close", code) +
                if (flag != RecordFixtures.roundFlag(code)) " stored" else ""
        }
        else -> "frame %04x".format(request.frameId)
    }
}
