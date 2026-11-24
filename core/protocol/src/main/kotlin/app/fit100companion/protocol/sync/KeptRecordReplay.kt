package app.fit100companion.protocol.sync

import app.fit100companion.model.GpsTrack
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.GpsRecordParser
import app.fit100companion.protocol.parse.SessionAssembler
import app.fit100companion.protocol.parse.SwimRecordParser
import app.fit100companion.protocol.parse.SyncAnswerHeader
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/**
 * Reads workout, track and pool-swim records again that the phone kept raw, because they could not
 * be decoded when they arrived or because their track came in a later round than the workout.
 *
 * The watch may hand a workout over only once: after the close that ends a fetch, it moves on.
 * Its bytes are always kept on the phone, so a later app version that reads a layout the
 * earlier one could not still turns them into a session, without the watch. Answers that held
 * nothing are passed over, and records that still cannot be read stay kept as they are.
 *
 * [zone] stands in for the watch clock's zone at the time of the sync, which is not kept: the
 * phone's zone now. Only [restore] knows better: the session id it restores holds the instant.
 */
class KeptRecordReplay(
    private val zone: ZoneId,
    private val activityParser: ActivityRecordParser = ActivityRecordParser(),
    private val gpsParser: GpsRecordParser = GpsRecordParser(),
    private val swimParser: SwimRecordParser = SwimRecordParser(),
) {
    class Result(
        /**
         * Sessions decoded from kept workout and pool-swim records, with the tracks among the kept
         * records that join them; a swim with the start of a workout is laid onto that workout.
         */
        val sessions: List<SessionWithRaw>,
        /** Decoded tracks that none of [sessions] took; they may still belong to a session saved earlier. */
        val tracks: List<Pair<GpsTrack, RawWatchRecord>>,
    )

    fun replay(records: List<RawWatchRecord>): Result {
        val decoded = records.filter { it.kind == RawRecordKind.ACTIVITY && holdsData(it) }.mapNotNull { raw ->
            readable { activityParser.parse(raw.bytes, zone) }?.let { it to raw }
        }
        val swims = records.filter { it.kind == RawRecordKind.SWIM && holdsData(it) }.mapNotNull { raw ->
            readable { swimParser.parse(raw.bytes, zone) }?.let { it to raw }
        }
        // The same workout can be kept more than once (each answer carries its own sequence number),
        // and a swim may share its start with a workout: the workout leads, the swim adds its details.
        val sessions = (decoded + swims).groupBy({ it.first.id }) { it }.values.map { copies ->
            val lead = copies.firstOrNull { !it.first.isSwimRecordOnly }?.first ?: copies.first().first
            val swim = copies.firstNotNullOfOrNull { it.first.swim }
            SessionWithRaw(lead.copy(swim = lead.swim ?: swim), copies.map { it.second })
        }
        val tracks = records.filter { it.kind == RawRecordKind.GPS && holdsData(it) }.mapNotNull { raw ->
            readable { gpsParser.parse(raw.bytes, zone) }?.let { it to raw }
        }
        val joined = SessionAssembler.attach(sessions.map { it.session }, tracks.map { it.first })
        val rawByTrack = tracks.associate { it }
        return Result(
            sessions = joined.sessions.mapIndexed { i, session ->
                SessionWithRaw(session, sessions[i].raw + listOfNotNull(session.gpsTrack?.let(rawByTrack::get)))
            },
            tracks = joined.unmatchedTracks.mapNotNull { track -> rawByTrack[track]?.let { track to it } },
        )
    }

    /**
     * Decodes the records that were once saved as session [sessionId] back into that very session,
     * for a session whose saved copy is gone while its records stayed linked to it.
     *
     * The watch records local time, so the instant a workout started depends on the zone it is read
     * in. The id holds the instant the first decode found, so the workout is read again with the UTC
     * offset that gives that instant, whatever zone the phone is in now: the session comes back
     * under its own id, never as a second copy. Returns null when no record decodes into it.
     */
    fun restore(sessionId: String, records: List<RawWatchRecord>): SessionWithRaw? {
        val start = TrainingSession.startEpochOf(sessionId) ?: return null
        val offset = records.filter { it.kind in SESSION_KINDS && holdsData(it) }.firstNotNullOfOrNull { raw ->
            val wallClock = readable { if (raw.kind == RawRecordKind.SWIM) swimParser.parse(raw.bytes, ZoneOffset.UTC) else activityParser.parse(raw.bytes, ZoneOffset.UTC) }
            wallClock?.let { offsetFor(wallClock = it.startEpochSecond, instant = start) }
        } ?: return null
        val restored = KeptRecordReplay(offset, activityParser, gpsParser, swimParser).replay(records)
        return restored.sessions.firstOrNull { it.session.id == sessionId }
    }

    /**
     * The UTC offset that puts [wallClock] (local time read as UTC) at [instant], if it is one a
     * zone uses: within 18 hours, in whole quarter hours.
     */
    private fun offsetFor(wallClock: Long, instant: Long): ZoneOffset? =
        (wallClock - instant).takeIf { abs(it) <= MAX_OFFSET_SECONDS && it % OFFSET_STEP_SECONDS == 0L }
            ?.let { ZoneOffset.ofTotalSeconds(it.toInt()) }

    private fun holdsData(raw: RawWatchRecord): Boolean =
        readable { !SyncAnswerHeader.readComplete(raw.bytes).holdsNoSession(raw.bytes) } == true

    private inline fun <T> readable(read: () -> T): T? = try {
        read()
    } catch (e: RecordFormatException) {
        null
    }

    private companion object {
        /** The kinds of record a session is decoded from: a workout, or a pool swim alone. */
        val SESSION_KINDS = setOf(RawRecordKind.ACTIVITY, RawRecordKind.SWIM)

        /** The widest UTC offset there is (18 hours). */
        const val MAX_OFFSET_SECONDS = 18 * 3600L

        /** Zone offsets come in whole quarter hours (such as +05:45). */
        const val OFFSET_STEP_SECONDS = 15 * 60L
    }
}
