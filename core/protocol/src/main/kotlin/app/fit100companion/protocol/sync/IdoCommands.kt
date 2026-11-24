package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.time.Duration

/**
 * The today flag of a sync request (payload byte 2): which of the watch's data a fetch asks for.
 */
enum class SyncFlag(val byte: Int) {
    /**
     * The records the watch keeps stored and has not handed over yet, one per fetch, oldest first:
     * workouts, their tracks, and the days and nights before today. The close is the
     * acknowledgement after which the watch does not serve that record again.
     */
    STORED(0),

    /** The running day, sent whole with every fetch however often it is asked. */
    TODAY(1),
}

/**
 * The data types the Fit100 M serves, each with the one type code and the flag the round asks it
 * with (section 6.3 of `docs/fit100-protocol.md`). This is the complete list of what a sync can
 * ever ask for: there is no other code and no fallback, so a spray of request variants (`0x0D`,
 * `0x0E`, `0x15`, `0x09`, flag 1 for workouts, ...) cannot even be expressed.
 *
 * Stress (`0x02`) and pool swims (`0x06`) are [trial] types: the watch's tables and the official
 * app's definition of the Fit100 M offer them, but no capture shows them answered yet. They are
 * asked last in the round, get no second attempt, and a watch that leaves one unanswered or stalls
 * on it is never asked it again (the sync manager keeps that).
 *
 * The only request beyond the round's own is the stored-day fetch of a daily type, flag
 * [SyncFlag.STORED] (section 6.5), which the history phase sends after the round.
 *
 * [answerCodes] are the codes an answer may echo for the type. Training answers coded `0x0D`,
 * `0x0E` or `0x15` are still accepted if a watch ever sends them (the first two decode by their
 * head layout, a `0x15` record is kept raw), but those codes are never asked for.
 */
enum class SyncDataType(
    val code: Int,
    /** The flag the round asks the type with. */
    val roundFlag: SyncFlag,
    val answerCodes: Set<Int> = setOf(code),
) {
    /** Answered with the whole current day; stored past days with [SyncFlag.STORED]. */
    STEPS(0x08, SyncFlag.TODAY),

    /**
     * The night, as the official app asks it (`0x07`): falling asleep, waking, and the stages. The
     * code `0x09` asked before was never answered by this watch and is not expressible any more.
     */
    SLEEP(0x07, SyncFlag.TODAY),

    /** Answered with the whole current day; stored past days with [SyncFlag.STORED]. */
    HEART_RATE(0x03, SyncFlag.TODAY),

    /** Answered with the whole current day (only empty answers seen so far). */
    SPO2(0x01, SyncFlag.TODAY),

    /** One workout per fetch, or an empty 112-byte head; a workout is handed over only once. */
    TRAINING(0x04, SyncFlag.STORED, setOf(0x04, 0x0D, 0x0E, 0x15)),

    /** One GPS track per fetch, or an empty 21-byte head; fetched after training so each track finds its workout. */
    GPS(0x05, SyncFlag.STORED),

    /** Stress through the day, as the official app asks it (`0x02` flag 1); stored past days with [SyncFlag.STORED]. */
    STRESS(0x02, SyncFlag.TODAY),

    /** One pool swim per fetch, as the official app asks it (`0x06` flag 0); kept raw, its layout is not known yet. */
    SWIM(0x06, SyncFlag.STORED),
    ;

    /** A type of daily readings, as opposed to workouts, their tracks and pool swims. */
    val daily: Boolean get() = this != TRAINING && this != GPS && this != SWIM

    /**
     * A type no capture shows answered yet: asked last, never a second time in a sync, and never
     * again once the watch left it unanswered or stalled on it.
     */
    val trial: Boolean get() = this == STRESS || this == SWIM

    /**
     * Workouts and tracks: the round drains their queue, fetching again while the close answer
     * says "has next" 1 (within [Pacing.MAX_FOLLOW_UPS]). A daily type is fetched once in the
     * round; its stored days are drained by the history phase.
     */
    val drainsInRound: Boolean get() = !daily

    companion object {
        fun ofCode(code: Int): SyncDataType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The order a sync walks the types, the order of every observed round on a Fit100 M:
 * steps first, then workouts and their tracks, which matter most and are handed over only once,
 * then the other daily types the watch's feature table lists.
 */
val DEFAULT_SYNC_PLAN: List<SyncDataType> = listOf(
    SyncDataType.STEPS,
    SyncDataType.TRAINING,
    SyncDataType.GPS,
    SyncDataType.SLEEP,
    SyncDataType.HEART_RATE,
    SyncDataType.SPO2,
)

/**
 * The round for a watch whose main feature table is [featureTable] (payload of `02 02`) and whose
 * extended table is [extendedTable] (payload of `02 07`): the daily types the main table lists,
 * with workouts and tracks always asked for, in [DEFAULT_SYNC_PLAN] order; then the [trial] types,
 * last, so a watch that hangs on one has handed over everything else already: stress when the
 * extended table lists V3 stress data (byte 3, bit 4), pool swims for any watch that answered its
 * tables (no bit of them is known to list swims, as none lists workouts). Without a main table (the
 * watch did not answer the query) the default plan is used, without trial types.
 */
fun syncPlanFor(featureTable: ByteArray, extendedTable: ByteArray = ByteArray(0)): List<SyncDataType> {
    if (featureTable.isEmpty()) return DEFAULT_SYNC_PLAN
    fun ByteArray.listed(index: Int, bit: Int) = size > index && (this[index].toInt() shr bit) and 1 != 0
    val known = DEFAULT_SYNC_PLAN.filter { type ->
        when (type) {
            SyncDataType.STEPS -> featureTable.listed(0, 0)
            SyncDataType.SLEEP -> featureTable.listed(0, 1)
            SyncDataType.HEART_RATE -> featureTable.listed(0, 5)
            SyncDataType.SPO2 -> featureTable.listed(5, 2)
            SyncDataType.TRAINING, SyncDataType.GPS -> true
            SyncDataType.STRESS, SyncDataType.SWIM -> false
        }
    }
    return known + listOfNotNull(SyncDataType.STRESS.takeIf { extendedTable.listed(3, 4) }, SyncDataType.SWIM)
}

/**
 * The connect sequence's short commands (section 3.3), the only short packets the app ever sends
 * apart from the acknowledgement of a watch event. Nothing else can be expressed: no setting but
 * the clock and the units and language Decathlon's app sets, no brightness, no framed feature
 * query. [WatchSession] sends each one at most once per connection,
 * before the sync round, each awaited under its [answerTime] ([Pacing.SHORT_ANSWER], the bind
 * [Pacing.BIND_ANSWER]).
 */
sealed class ConnectCommand(
    val label: String,
    private val command: Int,
    private val key: Int,
    /** Longest wait for the watch's answer. */
    val answerTime: Duration = Pacing.SHORT_ANSWER,
) {
    internal open val payload: ByteArray get() = ByteArray(0)

    /** The command and key: each kind goes out at most once per connection. */
    internal val kind: Pair<Int, Int> get() = command to key

    internal fun packet(): ShortPacket = ShortPacket(command, key, payload)

    /** True when [packet] is the watch's answer: the same command and key. */
    internal open fun isAnswer(packet: ShortPacket): Boolean = packet.command == command && packet.key == key

    data object DeviceInfo : ConnectCommand("device info", 0x02, 0x01)
    data object FeatureTable : ConnectCommand("feature table", 0x02, 0x02)
    data object ExtendedFeatureTable : ConnectCommand("extended feature table", 0x02, 0x07)
    data object FirmwareVersion : ConnectCommand("firmware version", 0x02, 0xEB)
    data object Battery : ConnectCommand("battery", 0x02, 0x05)

    /**
     * Reads the watch's units and language, as Decathlon's Hub schema has it (section 3.6): the
     * answer `02 22 <distance> <temperature> <pool length unit> <language>` carries the IDO code
     * of the language the watch shows. Read only.
     */
    data object GetUnits : ConnectCommand("units", 0x02, 0x22)

    /**
     * Hub's one-time bind of a watch that reports itself not bound (device info `p6` = 0, section
     * 3.2), with Hub's exact bytes: `04 01 F1 01 01`, the system (`02`, Android), the Android API
     * level, "clean data" (`01`, as Hub always sends it) and `11`. The watch answers
     * `04 01 <state> <authorization length>`; see [BindOutcome].
     */
    class Bind internal constructor(osVersion: Int) : ConnectCommand("bind", 0x04, 0x01, Pacing.BIND_ANSWER) {
        private val body = byteArrayOf(0xF1.toByte(), 0x01, 0x01, OS_ANDROID, osVersion.toByte(), CLEAN_DATA, 0x11)

        override val payload: ByteArray get() = body.copyOf()
    }

    /** Tells the watch its companion runs Android, at API level [osVersion], as Hub does: `03 23 02 <level>`. */
    class HostSystem internal constructor(osVersion: Int) : ConnectCommand("host system", 0x03, 0x23) {
        private val body = byteArrayOf(OS_ANDROID, osVersion.toByte())

        override val payload: ByteArray get() = body.copyOf()
    }

    /**
     * Sets the watch clock to [now] in a zone [offset] from UTC, as Decathlon's Hub does: year (2),
     * month, day, hour, minute, second, weekday (Monday = 0), four zero bytes, then the UTC offset
     * in hundredths of an hour (LE16: UTC+1 is 100, UTC+5:30 is 550; west of UTC, 1200 plus the
     * hundredths, so UTC-5 is 1700). Every daily record is dated by this clock.
     */
    class SetTime internal constructor(now: LocalDateTime, offset: ZoneOffset) : ConnectCommand("set time", 0x03, 0x01) {
        private val body = ByteArray(14).also { p ->
            val hundredths = offset.totalSeconds / 36
            val zone = if (hundredths < 0) WEST_OF_UTC - hundredths else hundredths
            p[0] = (now.year and 0xFF).toByte()
            p[1] = (now.year shr 8).toByte()
            p[2] = now.monthValue.toByte()
            p[3] = now.dayOfMonth.toByte()
            p[4] = now.hour.toByte()
            p[5] = now.minute.toByte()
            p[6] = now.second.toByte()
            p[7] = (now.dayOfWeek.value - 1).toByte()
            p[12] = (zone and 0xFF).toByte()
            p[13] = (zone shr 8).toByte()
        }

        override val payload: ByteArray get() = body.copyOf()

        private companion object {
            /** Added to the hundredths of an hour of a zone west of UTC. */
            const val WEST_OF_UTC = 1200
        }
    }

    /**
     * Sets the watch's language and units as Decathlon's Hub does (section 3.6): `03 11`, then one
     * byte each for distance (1, km), weight (1, kg), temperature (1, Celsius), walking stride
     * (80 cm), [language] ([WatchLanguage.code]), clock format (1, 24 hours; 2, 12 hours), running
     * stride (80 cm), GPS stride calibration (1, on) and the first day of the week (Hub's numbering:
     * Sunday 0, Monday 1 to Saturday 6). The app shows metric units only, so the watch gets metric
     * units; strides and calibration are Hub's fixed values. The watch answers `03 11`.
     */
    class SetUnits internal constructor(
        val language: WatchLanguage,
        uses24HourClock: Boolean,
        firstDayOfWeek: DayOfWeek,
    ) : ConnectCommand("set units and language", 0x03, 0x11) {
        private val body = byteArrayOf(
            KM,
            KG,
            CELSIUS,
            STRIDE_CM,
            language.code.toByte(),
            if (uses24HourClock) HOURS_24 else HOURS_12,
            STRIDE_CM,
            GPS_STRIDE_CALIBRATION_ON,
            (firstDayOfWeek.value % 7).toByte(),
        )

        override val payload: ByteArray get() = body.copyOf()

        private companion object {
            const val KM: Byte = 1
            const val KG: Byte = 1
            const val CELSIUS: Byte = 1

            /** Walking and running stride in cm, as Hub always sends them. */
            const val STRIDE_CM: Byte = 80
            const val HOURS_24: Byte = 1
            const val HOURS_12: Byte = 2
            const val GPS_STRIDE_CALIBRATION_ON: Byte = 1
        }
    }

    private companion object {
        /** The host system code for Android, in the bind and the host system command. */
        const val OS_ANDROID: Byte = 0x02

        /** The bind's "clean data" flag, set as Hub always sends it. */
        const val CLEAN_DATA: Byte = 0x01
    }
}

/**
 * The framed requests of a sync (section 6), the only frames the app ever writes: the
 * announcement (frame `0x0005`) and the fetch and close of one type (frame `0x0004`, payload
 * `<op> <code> <flag> 00 00`). Code and flag come from [SyncDataType] and [SyncFlag], and a request
 * can only carry the round's flag of its type or, for a daily type, [SyncFlag.STORED]: no other
 * frame id (the function table `0x001A`, alarms, weather, ...) and no request variant exists.
 * Bytes and sequence number are only made by [WatchSession], inside its gate, once the step before
 * is complete.
 */
sealed class SyncRequest(val frameId: Int) {
    abstract val label: String
    internal abstract fun payload(): ByteArray

    /** A fetch: paced and collected as one (rule 4). */
    internal val isFetch: Boolean get() = this is Fetch

    /** Announces the types of the round on this connection: 20 slots of 5 bytes, the type code first. */
    class Announce internal constructor(types: List<SyncDataType>) : SyncRequest(V3Frame.FRAME_ID_SYNC_TYPES) {
        val types: List<SyncDataType> = types.toList()

        init {
            require(types.isNotEmpty() && types.distinct() == types) { "announce each type once: $types" }
            require(types.size <= TYPE_SLOTS) { "at most $TYPE_SLOTS types per round" }
        }

        override val label: String get() = "announce sync"

        override fun payload(): ByteArray = ByteArray(TYPE_SLOTS * TYPE_SLOT_SIZE).also { p ->
            types.forEachIndexed { i, type -> p[i * TYPE_SLOT_SIZE] = type.code.toByte() }
        }
    }

    /**
     * Asks for one record of [type] with [flag]: the round's flag of the type, or for a daily type
     * [SyncFlag.STORED], a stored past day or night ([stored]).
     */
    class Fetch internal constructor(val type: SyncDataType, val flag: SyncFlag) : SyncRequest(V3Frame.FRAME_ID_SYNC) {
        init {
            requireExpressible(type, flag)
        }

        /** A stored-day fetch of the history phase, not a request of the round. */
        val stored: Boolean get() = flag != type.roundFlag

        override val label: String get() = "fetch ${requestName(type, flag)}"
        override fun payload(): ByteArray = syncPayload(IdoCommands.OP_FETCH, type, flag)
    }

    /**
     * Tells the watch the phone is done with the record of [type] fetched with [flag], the same
     * flag as its fetch; the watch confirms with a close answer whose byte 13 says "has next".
     */
    class Close internal constructor(val type: SyncDataType, val flag: SyncFlag) : SyncRequest(V3Frame.FRAME_ID_SYNC) {
        init {
            requireExpressible(type, flag)
        }

        override val label: String get() = "close ${requestName(type, flag)}"
        override fun payload(): ByteArray = syncPayload(IdoCommands.OP_CLOSE, type, flag)
    }

    private companion object {
        const val TYPE_SLOTS = 20
        const val TYPE_SLOT_SIZE = 5

        fun requireExpressible(type: SyncDataType, flag: SyncFlag) = require(flag == type.roundFlag || type.daily && flag == SyncFlag.STORED) {
            "${type.label} is never asked with flag ${flag.byte}"
        }

        fun requestName(type: SyncDataType, flag: SyncFlag) = if (flag == type.roundFlag) type.label else "stored ${type.label}"

        fun syncPayload(operation: Int, type: SyncDataType, flag: SyncFlag) =
            byteArrayOf(operation.toByte(), type.code.toByte(), flag.byte.toByte(), 0, 0)
    }
}

/** Byte-level helpers shared by the session, the handshake and the round. */
object IdoCommands {
    /** Sync operations (sync payload byte 0). */
    const val OP_FETCH = 0x00
    const val OP_CLOSE = 0x01

    /** Sync answer payload offset of the "has next" flag; the watch sets it in close answers only. */
    private const val HAS_NEXT_PAYLOAD_OFFSET = 13

    /** The acknowledgement's one payload byte: success, as Decathlon's Hub answers every event. */
    private const val EVENT_SUCCESS = 0x01

    /** True for a watch event (`07 40`), which the phone must acknowledge before its next request. */
    fun isWatchEvent(packet: ShortPacket): Boolean = packet.command == 0x07 && packet.key == 0x40

    /** The acknowledgement of a watch event, whatever the event: `07 40 01`, "success", as Decathlon's Hub sends it. */
    fun acknowledge(): ShortPacket = ShortPacket(0x07, 0x40, byteArrayOf(EVENT_SUCCESS.toByte()))

    /**
     * True when a close answer says the watch holds another record of the type it has not handed
     * over yet ("has next", payload byte 13). Data answers carry 0 there on this watch whatever it
     * holds; only the answer to the close says it (section 6.4).
     */
    fun hasNext(closeAnswer: V3Frame): Boolean =
        closeAnswer.payload.size > HAS_NEXT_PAYLOAD_OFFSET && closeAnswer.payload[HAS_NEXT_PAYLOAD_OFFSET].toInt() != 0

    /** True when [frame] answers the [operation] for [type]: frame `0x0004`, the operation and an answer code echoed. */
    fun isSyncAnswer(frame: V3Frame, operation: Int, type: SyncDataType): Boolean =
        frame.frameId == V3Frame.FRAME_ID_SYNC && frame.payload.size >= 2 &&
            frame.payload[0].toInt() and 0xFF == operation && (frame.payload[1].toInt() and 0xFF) in type.answerCodes

    /** The "has next" byte (payload byte 13) of a sync answer, or null when the answer is too short to hold it. */
    fun hasNextByte(frame: V3Frame): Int? = frame.payload.getOrNull(HAS_NEXT_PAYLOAD_OFFSET)?.toInt()?.and(0xFF)
}

/** The type as a short lower-case word for logs and details. */
internal val SyncDataType.label: String get() = name.lowercase().replace('_', ' ')
