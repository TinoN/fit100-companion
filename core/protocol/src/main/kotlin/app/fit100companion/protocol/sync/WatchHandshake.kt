package app.fit100companion.protocol.sync

import java.time.Clock
import java.time.LocalDateTime

/** The one-time bind of a watch that reports itself not bound, on this connection (section 3.2). */
enum class BindOutcome {
    /** Not sent: the watch reports itself bound already (device info `p6` = 1), as on every later connection. */
    NOT_NEEDED,

    /** Not sent: the device info gave no bound flag, or an earlier connection of the same sync sent the bind already. */
    NOT_ASKED,

    /** Sent, and the watch took it: bound now (state 0), or bound already (state 2). */
    BOUND,

    /** Sent, and the watch turned it down or asked for an authorization this watch is not known to need. */
    REFUSED,

    /** Sent, and the watch did not answer within [Pacing.BIND_ANSWER]. */
    UNANSWERED,

    ;

    /** True when the bind went out on this connection. */
    val sent: Boolean get() = this == BOUND || this == REFUSED || this == UNANSWERED
}

/** What the watch told us while connecting. */
data class WatchInfo(
    /** Firmware version such as "1.2.3", or null when the watch did not say. */
    val firmware: String?,
    val batteryPercent: Int?,
    /** The raw main feature table (payload of `02 02`); empty when the watch did not answer. */
    val featureTable: ByteArray,
    /** Labels of the connect requests the watch left unanswered, in order. */
    val unanswered: List<String> = emptyList(),
    /** The raw extended feature table (payload of `02 07`); empty when the watch did not answer. */
    val extendedTable: ByteArray = ByteArray(0),
    /** The one-time bind on this connection; [BindOutcome.NOT_NEEDED] for a watch bound already. */
    val bind: BindOutcome = BindOutcome.NOT_NEEDED,
    /**
     * The watch's language after this connection, as the phone's preferences ask for it: read back
     * already right, or set and confirmed; null when the phone asked for none or the watch did not
     * confirm the set.
     */
    val language: WatchLanguage? = null,
    /** True when the set-units command went out on this connection: the watch reported another language, or none. */
    val languageSent: Boolean = false,
) {
    /** The sync round for this watch: what its feature tables list, workouts and tracks, then the trial types. */
    val syncPlan: List<SyncDataType> get() = syncPlanFor(featureTable, extendedTable)

    /** A short technical summary of the connect sequence, for the user who wants detail. */
    val summary: String
        get() = (if (bind.sent) "first setup: bind ${bind.name.lowercase()}; " else "") +
            (if (unanswered.isEmpty()) "every connect request answered" else "no answer to ${unanswered.joinToString(", ")}") +
            (language?.let { "; watch language " + (if (languageSent) "set to " else "already ") + it.name.lowercase().replace('_', ' ') } ?: "")

    override fun equals(other: Any?): Boolean =
        other is WatchInfo && firmware == other.firmware && batteryPercent == other.batteryPercent &&
            featureTable.contentEquals(other.featureTable) && unanswered == other.unanswered &&
            extendedTable.contentEquals(other.extendedTable) && bind == other.bind && language == other.language &&
            languageSent == other.languageSent

    override fun hashCode(): Int =
        ((((((firmware.hashCode() * 31 + (batteryPercent ?: -1)) * 31 + featureTable.contentHashCode()) * 31 + unanswered.hashCode()) * 31 +
            extendedTable.contentHashCode()) * 31 + bind.hashCode()) * 31 + language.hashCode()) * 31 + languageSent.hashCode()
}

/**
 * The connect sequence that makes the watch take the phone as its companion (sections 3.2 and 3.3
 * of `docs/fit100-protocol.md`), run before every sync on every connection, one short command at a
 * time with the pause between them:
 *
 * 1. read device info;
 * 2. only if the device info reports the watch not bound (`p6` = 0, a watch never set up with a
 *    phone, or reset): bind it once, with Decathlon Hub's exact bind ([ConnectCommand.Bind]);
 * 3. read the main and extended feature tables, the firmware version and the battery;
 * 4. tell the watch the phone runs Android, at API level [hostVersion];
 * 5. set the watch clock, because every daily record is dated by it;
 * 6. read the watch's language ([ConnectCommand.GetUnits]) and, only when it differs from the
 *    phone's or the watch does not report it, set it, with its units, clock format and first day
 *    of the week, as Decathlon's app does ([ConnectCommand.SetUnits], section 3.6), when [preferences]
 *    are given and the main feature table lists the units setting (`UNIT_SET`, payload byte 14,
 *    bit 4). The language is the phone's when the watch's tables list it, English otherwise
 *    ([WatchLanguage.forPhone]); a watch that lists neither gets no set-units command.
 *
 * That is Hub's one-time setup after pairing (bind, host system, set time) on a watch that needs
 * it, and no bind at all on a watch that is bound already: the bind takes, the watch then reports
 * itself bound, and later connections skip it. A device info without the bound flag sends no bind
 * either, and [bindAllowed] false (a reconnect within a sync that sent the bind already) leaves it
 * out, so the bind goes out at most once per sync. Hub's fourth setup step, its default sport list,
 * is a framed write (`0x3300`) never trialled on this watch and stays out (rule 2): the watch keeps
 * its own sport list.
 *
 * A command the watch leaves unanswered within its answer time is noted in [WatchInfo] and passed
 * over: stopping here left the watch without the rest of the sequence. Each command goes out at
 * most once per connection ([WatchSession] refuses a second). The language is checked on every
 * connection, not only at the first setup, against what the watch itself reports, never against
 * anything the app remembers: a watch set up before the app set languages, reset to its default,
 * changed in its own menu, or a phone whose language changed, is put right by an ordinary sync.
 * Nothing else is written: the user's other watch settings stay as they are (rule 10).
 */
class WatchHandshake(
    private val session: WatchSession,
    private val clock: Clock = Clock.systemDefaultZone(),
    /** The phone's Android API level, for the bind and the host system command, as Hub sends it. */
    private val hostVersion: Int = 0,
    private val bindAllowed: Boolean = true,
    /** The phone's language, clock format and week, for the set-units command; null sends none. */
    private val preferences: PhonePreferences? = null,
) {
    private val unanswered = mutableListOf<String>()

    suspend fun run(): WatchInfo {
        unanswered.clear()
        val bound = ask(ConnectCommand.DeviceInfo)?.payload?.let(::boundFlag)
        val bind = when {
            bound == null -> BindOutcome.NOT_ASKED
            bound -> BindOutcome.NOT_NEEDED
            !bindAllowed -> BindOutcome.NOT_ASKED
            else -> bind()
        }
        val features = ask(ConnectCommand.FeatureTable)?.payload ?: ByteArray(0)
        val extended = ask(ConnectCommand.ExtendedFeatureTable)?.payload ?: ByteArray(0)
        val firmware = ask(ConnectCommand.FirmwareVersion)?.payload?.let { p ->
            if (p.size >= 3) "${p[0].toInt() and 0xFF}.${p[1].toInt() and 0xFF}.${p[2].toInt() and 0xFF}" else null
        }
        val battery = ask(ConnectCommand.Battery)?.payload?.let { p -> if (p.size >= 5) p[4].toInt() and 0xFF else null }
        ask(ConnectCommand.HostSystem(hostVersion))
        val now = LocalDateTime.now(clock)
        ask(ConnectCommand.SetTime(now, clock.zone.rules.getOffset(clock.instant())))
        val (language, sent) = matchLanguage(features, extended)
        return WatchInfo(firmware, battery?.takeIf { it in 0..100 }, features, unanswered.toList(), extended, bind, language, sent)
    }

    /**
     * Brings the watch's language to the phone's when the watch can take it: reads the watch's
     * current one ([ConnectCommand.GetUnits]) and sends the set-units command only when it differs,
     * or when the watch does not report it. Returns the language the watch now shows (null when the
     * phone asks for none or the set went unconfirmed) and whether the set went out.
     */
    private suspend fun matchLanguage(features: ByteArray, extended: ByteArray): Pair<WatchLanguage?, Boolean> {
        val phone = preferences ?: return null to false
        if (!unitsSettable(features)) return null to false
        val language = WatchLanguage.forPhone(phone.locale, features, extended) ?: return null to false
        val current = ask(ConnectCommand.GetUnits)?.payload?.let(::languageCode)
        if (current == language.code) return language to false
        val confirmed = ask(ConnectCommand.SetUnits(language, phone.uses24HourClock, phone.firstDayOfWeek)) != null
        return language.takeIf { confirmed } to true
    }

    private suspend fun ask(command: ConnectCommand) = session.ask(command).also { if (it == null) unanswered += command.label }

    /** Sends Hub's bind and reads `04 01 <state> <authorization length>`: state 0 (bound) or 2 (bound already), no authorization. */
    private suspend fun bind(): BindOutcome {
        val answer = ask(ConnectCommand.Bind(hostVersion))?.payload ?: return BindOutcome.UNANSWERED
        val state = answer.getOrNull(0)?.toInt()?.and(0xFF)
        val authorization = answer.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
        return if ((state == BIND_SUCCESS || state == BIND_ALREADY_BOUND) && authorization == 0) BindOutcome.BOUND else BindOutcome.REFUSED
    }

    companion object {
        private const val BIND_SUCCESS = 0
        private const val BIND_ALREADY_BOUND = 2

        /** Main feature table payload byte and bit of `UNIT_SET`: the watch takes the set-units command (`02 02` packet byte 16). */
        private const val UNIT_SET_INDEX = 14
        private const val UNIT_SET_BIT = 4

        /** True when the main feature table [features] lists the units setting. */
        fun unitsSettable(features: ByteArray): Boolean =
            features.size > UNIT_SET_INDEX && (features[UNIT_SET_INDEX].toInt() shr UNIT_SET_BIT) and 1 != 0

        /** Payload index of the language in the answer to [ConnectCommand.GetUnits] (`02 22` packet byte 5). */
        private const val UNITS_LANGUAGE_INDEX = 3

        /** The watch's current IDO language code from a `02 22` answer payload, or null when the answer is too short to hold it. */
        fun languageCode(units: ByteArray): Int? = units.getOrNull(UNITS_LANGUAGE_INDEX)?.toInt()?.and(0xFF)

        /** Device info payload index of the bound flag (`02 01` packet byte 8). */
        private const val BOUND_INDEX = 6

        /**
         * The bound flag of a device info payload: true for a watch set up with a phone already,
         * false for one never set up (or reset), null when the answer is too short to say.
         */
        fun boundFlag(deviceInfo: ByteArray): Boolean? = deviceInfo.getOrNull(BOUND_INDEX)?.let { it.toInt() != 0 }
    }
}
