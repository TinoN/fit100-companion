package app.fit100companion.protocol.sync

import app.fit100companion.model.GpsTrack
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.parse.ActivityRecordParser
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.protocol.parse.GpsRecordParser
import app.fit100companion.protocol.parse.RecordIdentity
import app.fit100companion.protocol.parse.SessionAssembler
import app.fit100companion.protocol.parse.SwimRecordParser
import app.fit100companion.protocol.parse.SyncAnswerHeader
import app.fit100companion.protocol.parse.SyncRecord
import app.fit100companion.protocol.parse.SyncRecordAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A record that could not be parsed; its bytes are still kept for later re-analysis. */
class RecordFailure(val raw: RawWatchRecord, val reason: String)

/** A parsed session with the raw records it was built from. */
class SessionWithRaw(val session: TrainingSession, val raw: List<RawWatchRecord>)

/** What one type of a round produced, handed out as soon as that type is fetched. */
sealed interface SyncOutput {
    val type: SyncDataType
    val failures: List<RecordFailure>

    /** Answers in which the watch said it holds nothing of this type. */
    val empty: Int

    /**
     * Every raw record of this output, once each, with the session it became (null for one kept
     * raw only): what must be durably on the phone before the type's close goes out.
     */
    val rawRecords: List<StoredRawRecord>

    class Daily(
        override val type: SyncDataType,
        val records: List<DailyRecord>,
        val raw: List<RawWatchRecord>,
        override val failures: List<RecordFailure>,
        /** Stored past days or nights of the history phase, not the running day of the round. */
        val stored: Boolean = false,
    ) : SyncOutput {
        override val empty: Int get() = records.count { it == DailyRecord.Empty }

        override val rawRecords: List<StoredRawRecord>
            get() = (raw + failures.map { it.raw }).distinctBy { it.sha256 }.map { StoredRawRecord(it, null) }
    }

    class Sessions(
        override val type: SyncDataType,
        val sessions: List<SessionWithRaw>,
        /** Tracks no session of this round could take. */
        val unmatchedTracks: List<GpsTrack>,
        override val failures: List<RecordFailure>,
        /** Answers that held no session or track, kept raw as evidence of what the watch sent. */
        val emptyAnswers: List<RawWatchRecord> = emptyList(),
    ) : SyncOutput {
        override val empty: Int get() = emptyAnswers.size

        override val rawRecords: List<StoredRawRecord>
            get() = (
                sessions.flatMap { s -> s.raw.map { StoredRawRecord(it, s.session.id) } } +
                    (emptyAnswers + failures.map { it.raw }).map { StoredRawRecord(it, null) }
                ).distinctBy { it.record.sha256 }
    }

}

/** How one data type of a sync ended. */
sealed interface TypeResult {
    val type: SyncDataType

    /** Turns this type had during the sync: 1, or 2 when it stalled and got its one more attempt. */
    val attempts: Int

    /** The type's data arrived and was handed out to be saved. */
    data class Synced(
        override val type: SyncDataType,
        override val attempts: Int,
        val records: Int,
        /** False when the watch did not confirm the close; the data was saved all the same. */
        val closeConfirmed: Boolean,
        /**
         * The answer to its last close said the watch holds more ("has next" 1). For workouts and
         * tracks, that is what was left when the round's follow-ups were used up; for a daily type,
         * its stored days, which the history phase fetches.
         */
        val moreWaiting: Boolean,
        /** Every answer said the watch holds nothing of this type. */
        val empty: Boolean = false,
        /**
         * The watch sent no answer at all to this daily type's fetch (one blind close followed),
         * so the type was not asked again in the round. Nothing is known of what it holds.
         */
        val silent: Boolean = false,
    ) : TypeResult

    /** Every attempt at this type stalled; [reason] is the last one. */
    data class Failed(override val type: SyncDataType, override val attempts: Int, val reason: String) : TypeResult

    /** The sync ended before this type's turn. */
    data class NotReached(override val type: SyncDataType, val reason: String) : TypeResult {
        override val attempts: Int get() = 0
    }
}

/** How a sync ended, type by type. */
class SyncReport(
    /** One result per type of the plan, in plan order. */
    val results: List<TypeResult>,
    /** Why the sync ended before every type had its turn; null when each type was tried. */
    val stopReason: String?,
    /** Fresh connections opened to recover. */
    val reconnects: Int = 0,
    /**
     * The data-held indicator from the watch's answer to the first announcement: our reading of
     * it is the size in bytes of the data the watch holds for the app. Null when it was not read.
     */
    val dataHeldBytes: Long? = null,
    /**
     * How the stored records went in the history phase, in plan order: each daily type's, and the
     * rest of the workout or track queue where the round's follow-ups left one. Empty when there
     * was nothing for the phase to ask.
     */
    val history: List<HistoryResult> = emptyList(),
) {
    val synced: List<SyncDataType> get() = results.filterIsInstance<TypeResult.Synced>().map { it.type }

    /** Types that did not sync, failed or not reached. */
    val missing: List<TypeResult> get() = results.filter { it !is TypeResult.Synced }

    /** Every type synced. */
    val finished: Boolean get() = stopReason == null && missing.isEmpty()

    val stoppedByUser: Boolean get() = stopReason == STOPPED_BY_USER

    /** The user stopped the sync during the history phase, after the round had finished. */
    val historyStoppedByUser: Boolean get() = history.any { it.outcome == HistoryResult.Outcome.STOPPED }

    /**
     * The watch still holds records this sync did not fetch: workouts or tracks left when the
     * round's follow-ups were used up and the history phase did not drain them, or stored days and
     * nights the history phase did not reach (a cap, its time, an early end, or not run at all).
     * The next sync brings them.
     */
    val moreWaiting: Boolean
        get() = results.any { r -> r is TypeResult.Synced && r.type.drainsInRound && r.moreWaiting && history.none { it.type == r.type } } ||
            history.any { it.moreWaiting }

    /** One readable line per type, for the log and the user's details. */
    val summary: String get() = results.joinToString("; ", transform = ::line) + if (reconnects > 0) "; $reconnects reconnect(s)" else ""

    /** One type's result as a readable line. */
    fun line(result: TypeResult): String =
        "${result.type.label}: " + when (result) {
            is TypeResult.Synced -> if (result.silent) {
                "not answered (nothing within ${Pacing.FETCH_FIRST_FRAME}; one blind close" + (if (result.attempts > 1) ", attempt ${result.attempts}" else "") + ")"
            } else {
                "synced (" + (if (result.empty) "the watch sent none" else "${result.records} record(s)") +
                    (if (result.attempts > 1) ", attempt ${result.attempts}" else "") +
                    (if (result.closeConfirmed) "" else ", close unconfirmed") +
                    (if (result.moreWaiting) ", its last close answer said has next 1" else "") + ")"
            }
            is TypeResult.Failed -> "failed after ${result.attempts} attempt(s): ${result.reason}"
            is TypeResult.NotReached -> "not reached: ${result.reason}"
        }

    companion object {
        const val STOPPED_BY_USER = "stopped by the user"
    }
}

/** Where a sync is, for the progress line. */
sealed interface SyncProgress {
    val type: SyncDataType

    /** The round is on [type], the [index]-th of [total] types, in its [attempt]-th turn. */
    data class Round(override val type: SyncDataType, val index: Int, val total: Int, val attempt: Int = 1) : SyncProgress

    /** The history phase is fetching the stored records of [type] (past days, nights, or the rest of the workout or track queue); [records] of them arrived so far. */
    data class History(override val type: SyncDataType, val records: Int) : SyncProgress
}

/**
 * Saving what the watch handed out failed. The record's close is never written after it, nor
 * anything else on the sync: the watch keeps the record and serves it again to the next sync
 * (section 6.5, "no close on doubt").
 */
internal class SaveFailedException(val type: SyncDataType, cause: Exception) :
    Exception("saving ${type.label} failed: ${cause.javaClass.simpleName}: ${cause.message}", cause)

/** Opens a fresh connection to recover a sync. */
fun interface SyncRecovery {
    /**
     * Closes the current connection, waits [Pacing.RECONNECT_PAUSE], opens a fresh one with the
     * sync's [SyncLedger], runs the connect sequence on it and returns its session. Throws when
     * the watch cannot be reached again.
     */
    suspend fun reconnect(reason: String): WatchSession
}

/**
 * One sync over [WatchSession]s, as section 6 of `docs/fit100-protocol.md` describes it: the round,
 * then the history phase on the same connection. The phone is the complete, growing archive; the
 * watch is a rolling window. Every sync brings what the watch holds that it has not handed over
 * yet, whatever its date, and every record is handed out to be saved before its close.
 *
 * **The round:**
 * 1. announce the plan (frame `0x0005`) and read the data-held indicator from the answer;
 * 2. for each type in turn: fetch it with its round flag, hand the records out to be saved at once,
 *    then close it and await the confirmation, whose byte 13 says "has next". Workouts and tracks
 *    drain their queue: fetched again while the close answer says "has next" 1, at most
 *    [Pacing.MAX_FOLLOW_UPS] times, until an answer is empty or repeats a workout already
 *    received. A daily type is fetched once: its running day.
 *
 * Each fetch gets [Pacing.TYPE_BUDGET] of its own. An empty answer is a successful sync of the
 * type: the watch had none, and it is not asked again in another way. A daily type the watch does
 * not answer at all costs one fetch time, gets its one close and the post-stall silence, and is not
 * asked again in the round, unless the watch then also stops answering the next type: the silence
 * is taken for a hang after all and the type gets its one more attempt like any stall.
 *
 * A type that stalls (silence about workouts, a corrupt answer, its budget used up) gets one close
 * and the post-stall silence, and the round goes on with the next type. A lost link, or
 * [Pacing.STALLS_BEFORE_RECONNECT] stalls in a row, are met with a fresh connection through
 * [recovery] (at most [Pacing.MAX_RECONNECTS] per sync). Once every type had its turn, each one
 * that stalled gets one more attempt. Every limit on what may be asked is also enforced by the
 * session's [SyncLedger], so a mistake here is refused before it reaches the watch. Every record
 * is handed out with its raw bytes, parsed or not, as soon as its type arrives and before the close
 * that tells the watch it may move on: a workout is handed over only once.
 *
 * **The history phase** ([HistoryPhase], section 6.5) follows a round that finished on its first
 * connection, on that same connection: each daily type of the plan drains its stored past days or
 * nights with [SyncFlag.STORED], and workouts and tracks whose queue the round's follow-ups left
 * with "has next" 1 drain the rest of it, by the same rules and caps. It runs after the round, so a
 * problem there never costs the day's data. A round that did not finish, or needed a fresh connection, is not followed by it; the
 * stored records then wait for the next sync ([SyncReport.moreWaiting]).
 */
class WatchSync(
    session: WatchSession,
    private val zone: ZoneId,
    private val plan: List<SyncDataType> = DEFAULT_SYNC_PLAN,
    private val activityParser: ActivityRecordParser = ActivityRecordParser(),
    private val gpsParser: GpsRecordParser = GpsRecordParser(),
    private val dailyParser: DailyRecordParser = DailyRecordParser(),
    private val swimParser: SwimRecordParser = SwimRecordParser(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val recovery: SyncRecovery? = null,
    private val log: SyncLog? = null,
) {
    private var session: WatchSession = session

    init {
        require(plan.isNotEmpty() && plan.distinct() == plan) { "plan must name each type once" }
        require(SyncDataType.GPS !in plan || SyncDataType.TRAINING in plan && plan.indexOf(SyncDataType.TRAINING) < plan.indexOf(SyncDataType.GPS)) {
            "GPS tracks are joined to the sessions of the same round, so training must come first"
        }
    }

    suspend fun run(
        onProgress: (SyncProgress) -> Unit = {},
        onOutput: suspend (SyncOutput) -> Unit,
    ): SyncReport {
        val round = Round(onProgress, onOutput)
        return withHistory(round.run(), round, onProgress, onOutput)
    }

    /**
     * Runs the history phase after a finished round, on its connection, and adds its results to
     * [report]: the stored records of each daily type, and the rest of each workout or track queue
     * [round] left with "has next" 1.
     */
    private suspend fun withHistory(
        report: SyncReport,
        round: Round,
        onProgress: (SyncProgress) -> Unit,
        onOutput: suspend (SyncOutput) -> Unit,
    ): SyncReport {
        val types = plan.filter { it.daily || it in round.queuesLeft }
        if (types.isEmpty()) return report
        val skip = when {
            report.stoppedByUser || session.stopRequested -> SyncReport.STOPPED_BY_USER
            !report.finished -> "the round did not finish"
            report.reconnects > 0 -> "the round needed a fresh connection"
            session.linkLost -> "the link is gone"
            session.state.value != SessionState.Ready -> "the session is not ready (${session.state.value})"
            else -> null
        }
        val history = if (skip == null) {
            val today = Instant.ofEpochMilli(nowMillis()).atZone(zone).toLocalDate()
            HistoryPhase(session, types, today, log, onProgress) { type, records ->
                // Workouts and tracks go through the round's own hand-out, so tracks still join their workouts.
                if (type.daily) onOutput(dailyOutput(type, records, stored = true)) else round.handOut(type, records)
            }.run()
        } else {
            log?.note("history: not run: $skip; the stored records wait for the next sync")
            types.map { HistoryResult(it, HistoryResult.Outcome.NOT_RUN, reason = skip) }
        }
        return SyncReport(report.results, report.stopReason, report.reconnects, report.dataHeldBytes, history)
    }

    /** How the turn of one type went: a [Step], or a silence that settles a daily type for the round. */
    private sealed interface TypeStep

    /** The watch sent nothing at all for a daily type while the link stayed up. */
    private data class Silent(val reason: String) : TypeStep

    /** What one step did to the conversation with the watch. */
    private sealed interface Step : TypeStep {
        data object Ok : Step

        /** The watch stopped answering; [linkLost] when the connection itself is gone. */
        data class Stalled(val reason: String, val linkLost: Boolean) : Step

        /** The sync must end: the user stopped it, or the session cannot be used any more. */
        data class Stopped(val reason: String) : Step
    }

    private inner class Round(
        private val onProgress: (SyncProgress) -> Unit,
        private val onOutput: suspend (SyncOutput) -> Unit,
    ) {
        private val results = LinkedHashMap<SyncDataType, TypeResult>()
        private var reconnects = 0
        private var stallsInARow = 0
        private var needsReconnect = false
        private var dataHeld: Long? = null

        /** Types settled as none recorded because the watch did not answer them, since the last type that did answer. */
        private val silentSinceAnswer = mutableListOf<SyncDataType>()
        private var roundSessions = emptyList<SessionWithRaw>()

        /**
         * Workouts and tracks whose queue the round left: their follow-ups were used up while the
         * close answer still said "has next" 1. The history phase drains the rest.
         */
        val queuesLeft = mutableSetOf<SyncDataType>()

        /** Tracks no session has taken yet, kept so workouts that arrive later can still take them. */
        private var pendingTracks = emptyList<Pair<GpsTrack, RawWatchRecord>>()

        /**
         * The round. A save that fails ends it at once, before the close of the record that could
         * not be saved: nothing more is written, so the watch keeps that record for the next sync.
         */
        suspend fun run(): SyncReport = try {
            runTypes()
        } catch (e: SaveFailedException) {
            val reason = "${e.message}; not closed, so the watch keeps it"
            log?.note("sync: $reason")
            results[e.type] = TypeResult.Failed(e.type, maxOf(1, results[e.type]?.attempts ?: 1), reason)
            report(reason)
        }

        private suspend fun runTypes(): SyncReport {
            log?.note("sync: plan ${plan.joinToString(", ") { it.label }}")
            var opened = announce(plan)
            if (opened is Step.Stalled) {
                log?.note("sync: the announcement was not answered (${opened.reason})")
                opened = if (recovery != null) reconnect(plan, "the announcement was not answered") else opened
            }
            when (opened) {
                is Step.Stopped -> return report(opened.reason)
                is Step.Stalled -> return report("the watch did not answer the start of the sync: ${opened.reason}")
                Step.Ok -> Unit
            }

            for ((index, type) in plan.withIndex()) {
                if (needsReconnect) {
                    when (val fresh = reconnect(plan.drop(index), "before ${type.label}")) {
                        is Step.Stopped -> return report(fresh.reason)
                        is Step.Stalled -> return report(fresh.reason)
                        Step.Ok -> Unit
                    }
                }
                when (val step = attempt(type, index, 1)) {
                    is Step.Stopped -> return report(step.reason)
                    is Step.Stalled -> afterStall(type, 1, step)?.let { return report(it.reason) }
                    is Silent -> afterSilence(type, step)?.let { return report(it.reason) }
                    Step.Ok -> answered()
                }
            }

            // Every type had its turn: from here on a stalled type may get its one more attempt.
            session.ledger.firstPassDone()
            // A trial type that stalled is not asked again (rule 2: one bounded attempt).
            val again = plan.filter { results[it] is TypeResult.Failed && !it.trial }
            if (again.isNotEmpty()) retry(again)?.let { return report(it.reason) }
            return report(null)
        }

        /** One more attempt at each type in [again]; returns a step only when the sync must stop. */
        private suspend fun retry(again: List<SyncDataType>): Step.Stopped? {
            log?.note("sync: one more attempt at ${again.joinToString(", ") { it.label }}")
            // This reconnect is planned, not a sign that the watch hung after a silent type.
            silentSinceAnswer.clear()
            val fresh = if (recovery != null && reconnects < Pacing.MAX_RECONNECTS) {
                reconnect(again, "one more attempt at the types that stalled")
            } else if (needsReconnect) {
                Step.Stalled("the link is gone and cannot be restored", true)
            } else {
                Step.Ok
            }
            when (fresh) {
                is Step.Stopped -> return fresh
                is Step.Stalled -> {
                    log?.note("sync: no second attempt (${fresh.reason})")
                    return null
                }
                Step.Ok -> Unit
            }
            for (type in again) {
                if (needsReconnect) {
                    when (val step = reconnect(again.dropWhile { it != type }, "before ${type.label}")) {
                        is Step.Stopped -> return step
                        is Step.Stalled -> {
                            log?.note("sync: second attempts end here (${step.reason})")
                            return null
                        }
                        Step.Ok -> Unit
                    }
                }
                when (val step = attempt(type, plan.indexOf(type), 2)) {
                    is Step.Stopped -> return step
                    is Step.Stalled -> afterStall(type, 2, step)?.let { return it }
                    is Silent -> afterStall(type, 2, Step.Stalled(step.reason, false))?.let { return it }
                    Step.Ok -> answered()
                }
            }
            return null
        }

        /** The watch answered a type: the stalls in a row and the silences before it are over. */
        private fun answered() {
            stallsInARow = 0
            silentSinceAnswer.clear()
        }

        /** Notes the stall and readies the next step; returns a step only when the sync must stop. */
        private suspend fun afterStall(type: SyncDataType, attempt: Int, stall: Step.Stalled): Step.Stopped? {
            if (results[type] !is TypeResult.Synced) results[type] = TypeResult.Failed(type, attempt, stall.reason)
            log?.note("type ${type.label}: stalled (${stall.reason})")
            return recover(stall.linkLost)
        }

        /** Settles a type the watch did not answer for the round, then lets the watch settle as after any stall. */
        private suspend fun afterSilence(type: SyncDataType, silence: Silent): Step.Stopped? {
            results[type] = TypeResult.Synced(type, 1, 0, closeConfirmed = false, moreWaiting = false, empty = true, silent = true)
            silentSinceAnswer += type
            log?.note("type ${type.label}: the watch sent nothing (${silence.reason}); not asked again in the round")
            return recover(linkLost = false)
        }

        /** Readies the next step after a stall or a silence; returns a step only when the sync must stop. */
        private suspend fun recover(linkLost: Boolean): Step.Stopped? {
            if (session.stopRequested) return Step.Stopped(STOPPED_BY_USER)
            stallsInARow++
            if (linkLost) {
                needsReconnect = true
                reopenSilent()
                return null
            }
            log?.note("recovery: letting the watch settle for ${Pacing.SETTLE_AFTER_STALL}")
            session.settle()
            if (session.stopRequested) return Step.Stopped(STOPPED_BY_USER)
            if (session.linkLost) {
                log?.note("recovery: the link went while the watch settled")
                needsReconnect = true
                reopenSilent()
                return null
            }
            session.reset()
            if (recovery != null && stallsInARow >= Pacing.STALLS_BEFORE_RECONNECT) {
                log?.note("recovery: $stallsInARow stalls in a row, the next type gets a fresh connection")
                needsReconnect = true
                reopenSilent()
            }
            return null
        }

        /**
         * The watch stopped answering altogether, so the types it did not answer just before were
         * likely lost to a hung watch rather than empty: they get their one more attempt after all.
         */
        private fun reopenSilent() {
            for (type in silentSinceAnswer) {
                if (!session.ledger.reopen(type)) continue
                results[type] = TypeResult.Failed(type, 1, "no answer, and the watch stopped answering right after it")
                log?.note("type ${type.label}: the watch stopped answering after it too, so it gets another attempt")
            }
            silentSinceAnswer.clear()
        }

        /** A fresh connection, then the announcement of [types]. */
        private suspend fun reconnect(types: List<SyncDataType>, reason: String): Step {
            val recovery = recovery ?: return Step.Stalled("the link was lost and this sync cannot reconnect", true)
            if (reconnects >= Pacing.MAX_RECONNECTS) {
                return Step.Stalled("the watch stopped answering and ${Pacing.MAX_RECONNECTS} reconnect(s) are used up", true)
            }
            reconnects++
            log?.note("recovery: reconnect $reconnects of ${Pacing.MAX_RECONNECTS} ($reason)")
            session = try {
                recovery.reconnect(reason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExchangeAbortedException) {
                return Step.Stopped(STOPPED_BY_USER)
            } catch (e: Exception) {
                log?.note("recovery: could not reconnect: ${e.message ?: e.javaClass.simpleName}")
                return Step.Stalled("could not reconnect to the watch: ${e.message ?: e.javaClass.simpleName}", true)
            }
            needsReconnect = false
            stallsInARow = 0
            val announced = announce(types)
            if (announced is Step.Stalled) needsReconnect = true
            return announced
        }

        private suspend fun announce(types: List<SyncDataType>): Step = try {
            val answer = session.exchange(SyncRequest.Announce(types)).frames.first()
            // The data-held indicator (section 8.3): read, reported and logged, never used to skip a fetch.
            val held = StoredDataSize.read(answer.payload)
            if (dataHeld == null) dataHeld = held
            log?.note("sync: the watch reports ${held?.let { "$it byte(s)" } ?: "an unreadable amount"} of stored data (the announcement's answer, read as a size)")
            Step.Ok
        } catch (e: ExchangeAbortedException) {
            Step.Stopped(STOPPED_BY_USER)
        } catch (e: LinkLostException) {
            Step.Stalled(e.message ?: "link lost", true)
        } catch (e: ExchangeFailedException) {
            Step.Stalled(e.message ?: "no answer", false)
        } catch (e: IllegalStateException) {
            Step.Stopped(stopReason(e))
        }

        /**
         * One turn of [type]: fetch, hand out, close. Workouts and tracks are fetched again while
         * the close answer says the watch holds more ("has next" 1), each answer closed first, and
         * only as often as the ledger admits; never again once an answer is empty or repeats a
         * workout or track already received in this turn.
         */
        private suspend fun attempt(type: SyncDataType, index: Int, attempt: Int): TypeStep {
            if (session.stopRequested) return Step.Stopped(STOPPED_BY_USER)
            onProgress(SyncProgress.Round(type, index, plan.size, attempt))
            log?.note("type ${type.label}: fetch, attempt $attempt (${index + 1} of ${plan.size})")
            val turn = Turn(type, attempt)
            var step = fetchOnce(turn)
            var followUps = 0
            while (step == Step.Ok && type.drainsInRound && turn.more && turn.endedBy == null && session.ledger.state(type) == SyncLedger.State.MORE_WAITING) {
                followUps++
                log?.note("type ${type.label}: the close answer said has next 1, so the watch holds more: asking again ($followUps of at most ${Pacing.MAX_FOLLOW_UPS})")
                step = fetchOnce(turn)
            }
            if (step == Step.Ok) {
                turn.endedBy?.let { log?.note("type ${type.label}: nothing more asked: $it") }
                if (type.drainsInRound && turn.more && turn.endedBy == null && session.ledger.moreAfterRound(type)) {
                    queuesLeft += type
                    log?.note("type ${type.label}: its ${Pacing.MAX_FOLLOW_UPS} follow-ups are used up while the watch still holds more; the history phase goes on with the rest")
                }
                log?.note("type ${type.label}: synced" + if (turn.heldNothing) " (the watch sent none)" else "")
            }
            return step
        }

        /** What one turn of a type has received so far. */
        private inner class Turn(val type: SyncDataType, val attempt: Int) {
            private var answers = 0
            private var emptyAnswers = 0
            private val seen = mutableSetOf<String>()

            /** The answer to the last close said "has next" 1. */
            var more = false
                private set

            /** Why a drain stops although the watch may say it holds more: an empty answer, or a record received before. */
            var endedBy: String? = null
                private set
            private var closeConfirmed = true

            /** True while every answer of the turn held nothing. */
            val heldNothing: Boolean get() = answers == emptyAnswers

            fun received(records: List<SyncRecord>, output: SyncOutput) {
                answers += records.size
                emptyAnswers += output.empty
                more = false
                // A record with no readable identity is known again by its content.
                val identities = records.map { RecordIdentity.of(it.bytes)?.key ?: contentKey(it.bytes) }
                val repeated = identities.firstOrNull { it in seen }
                endedBy = when {
                    records.isEmpty() || records.all { RecordIdentity.isEmpty(it.bytes) } -> "an empty answer: nothing more stored"
                    repeated != null -> "the watch sent the ${type.label} of $repeated again"
                    else -> null
                }
                seen += identities
                results[type] = result()
            }

            /** The watch confirmed the close; [more] when its answer said "has next" 1. */
            fun closed(more: Boolean) {
                this.more = more
                results[type] = result()
            }

            /** Records saved from a fetch that ended early: counted, but the type's result stays what the stall makes it. */
            fun salvaged(records: List<SyncRecord>, output: SyncOutput) {
                answers += records.size
                emptyAnswers += output.empty
            }

            fun closeUnconfirmed() {
                closeConfirmed = false
                results[type] = result()
            }

            private fun result() = TypeResult.Synced(type, attempt, answers, closeConfirmed, more, empty = heldNothing)
        }

        /** Fetches the turn's type with its round flag, hands out what arrived, then closes it and reads "has next" from the close answer. */
        private suspend fun fetchOnce(turn: Turn): TypeStep {
            val type = turn.type
            if (session.stopRequested) return Step.Stopped(STOPPED_BY_USER)
            val frames = try {
                // Each fetch has its own budget, so a queue of several workouts is not cut short.
                withTimeout(Pacing.TYPE_BUDGET) { session.exchange(SyncRequest.Fetch(type, type.roundFlag)).frames }
            } catch (e: TimeoutCancellationException) {
                val saved = salvage(turn)
                return endStall(type, "the watch took longer than ${Pacing.TYPE_BUDGET} to send ${type.label}$saved")
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    // The one close goes out only once what arrived is saved.
                    try {
                        salvage(turn)
                        session.closeOut()
                    } catch (failed: SaveFailedException) {
                        log?.note("type ${type.label}: ${failed.message}; not closed, so the watch keeps it")
                    }
                }
                throw e
            } catch (e: ExchangeAbortedException) {
                val saved = salvage(turn)
                if (saved.isNotEmpty()) results[type] = TypeResult.Failed(type, turn.attempt, STOPPED_BY_USER + saved)
                session.closeOut()
                return Step.Stopped(STOPPED_BY_USER)
            } catch (e: LinkLostException) {
                val saved = salvage(turn)
                return Step.Stalled((e.message ?: "link lost") + saved, true)
            } catch (e: ExchangeFailedException) {
                val saved = salvage(turn)
                val ended = endStall(type, (e.message ?: "no answer") + saved)
                // Not one frame of a daily type while the link held. The ledger decides this once,
                // for the session and the round alike; when the link went right after, the silence
                // is taken for a hang after all, there as here.
                val silent = session.ledger.state(type) == SyncLedger.State.NONE_RECORDED
                if (silent && ended.linkLost) session.ledger.reopen(type)
                return if (silent && !ended.linkLost) Silent(ended.reason) else ended
            } catch (e: IllegalStateException) {
                return Step.Stopped(stopReason(e))
            }
            val records = SyncRecordAssembler().apply { frames.forEach(::accept) }.finish()
            log?.note("type ${type.label}: ${frames.size} frame(s) made ${records.size} record(s)")
            turn.received(records, handOut(type, records))

            val closeAnswer = try {
                session.exchange(SyncRequest.Close(type, type.roundFlag)).frames.first()
            } catch (e: ExchangeAbortedException) {
                turn.closeUnconfirmed()
                session.closeOut()
                return Step.Stopped(STOPPED_BY_USER)
            } catch (e: LinkLostException) {
                turn.closeUnconfirmed()
                return Step.Stalled("the watch did not confirm the end of ${type.label}: ${e.message}", true)
            } catch (e: ExchangeFailedException) {
                turn.closeUnconfirmed()
                session.closeOut()
                return Step.Stalled("the watch did not confirm the end of ${type.label}: ${e.message}", false)
            } catch (e: IllegalStateException) {
                turn.closeUnconfirmed()
                return Step.Stopped(stopReason(e))
            }
            val more = IdoCommands.hasNext(closeAnswer)
            log?.note("type ${type.label}: close answered, has next ${IdoCommands.hasNextByte(closeAnswer) ?: "absent"}" + if (more) ": the watch holds more" else "")
            turn.closed(more)
            return Step.Ok
        }

        /**
         * Ends a fetch that stalled with the one close for its type. When even that close cannot be
         * written (the watch never stopped sending, or the link went), the type is left open on
         * this connection, so only a fresh connection can go on: the stall counts as a lost link.
         */
        private suspend fun endStall(type: SyncDataType, reason: String): Step.Stalled {
            session.closeOut()
            if (session.linkLost) return Step.Stalled("$reason; then the link went", true)
            if (!session.typeOpen) return Step.Stalled(reason, false)
            log?.note("type ${type.label}: its close could not be written, so this connection cannot go on")
            return Step.Stalled("$reason; the type could not be closed", true)
        }

        /**
         * Hands out the complete frames a fetch received before it ended early (a stop, its budget,
         * a corrupt piece, a lost link), before anything is written to the watch: the watch hands a
         * workout over only once, so what arrived must be saved whatever happens next.
         */
        private suspend fun salvage(turn: Turn): String {
            val frames = session.takeUnfinishedAnswer()
            if (frames.isEmpty()) return ""
            val records = SyncRecordAssembler().apply { frames.forEach(::accept) }.finish()
            log?.note("type ${turn.type.label}: saving the ${records.size} record(s) of ${frames.size} frame(s) that arrived before the fetch ended")
            turn.salvaged(records, handOut(turn.type, records))
            return "; the ${records.size} record(s) that had arrived were saved"
        }

        private fun stopReason(e: IllegalStateException): String =
            if (session.stopRequested) STOPPED_BY_USER else e.message ?: "the session cannot be used"

        /**
         * Hands out what one fetch of [type] produced to be saved, and returns the type's own
         * output once it is saved. Throws [SaveFailedException] when saving failed; then nothing
         * may be written to the watch after it, least of all the close.
         */
        suspend fun handOut(type: SyncDataType, records: List<SyncRecord>): SyncOutput = when (type) {
            SyncDataType.TRAINING -> {
                val output = trainingOutput(records)
                roundSessions = (roundSessions + output.sessions).associateBy { it.session.id }.values.toList()
                save(output)
                // Tracks that came before their workouts (the workouts stalled the first time).
                if (pendingTracks.isNotEmpty()) {
                    val late = joinTracks(pendingTracks, emptyList(), reportUnmatched = false)
                    if (late.sessions.isNotEmpty()) save(late)
                }
                output
            }
            SyncDataType.GPS -> gpsOutput(records).also { save(it) }
            SyncDataType.SWIM -> swimOutput(records).also { save(it) }
            else -> dailyOutput(type, records, stored = false).also { save(it) }
        }

        private suspend fun save(output: SyncOutput) = try {
            onOutput(output)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SaveFailedException(output.type, e)
        }

        /**
         * Pool swims, decoded as Hub decodes them ([SwimRecordParser]); the store lays a swim onto
         * a workout the watch recorded with the same start, if there is one. A swim this version
         * cannot read is kept raw, every byte, for a later decoder; an empty answer says the watch
         * holds none.
         */
        private fun swimOutput(records: List<SyncRecord>): SyncOutput.Sessions {
            val sessions = mutableListOf<SessionWithRaw>()
            val failures = mutableListOf<RecordFailure>()
            val empty = mutableListOf<RawWatchRecord>()
            for (record in records) {
                val raw = raw(RawRecordKind.SWIM, record)
                val text = when (val verdict = sessionVerdict(record)) {
                    Verdict.Empty -> EMPTY.also { empty += raw }
                    is Verdict.Unreadable -> keptRaw(raw, verdict.reason, failures)
                    Verdict.Readable -> try {
                        val swim = swimParser.parse(record.bytes, zone)
                        sessions += SessionWithRaw(swim, listOf(raw))
                        "decoded: pool swim of ${swim.summary.durationSeconds} s at ${swim.startLocal}" +
                            swim.swim?.let { ", ${it.lengths} length(s) of ${it.poolLengthMeters} m, ${it.laps.size} lap(s)" }.orEmpty()
                    } catch (e: RecordFormatException) {
                        keptRaw(raw, e.message, failures)
                    }
                }
                noteRecord(SyncDataType.SWIM, record, text)
            }
            return SyncOutput.Sessions(SyncDataType.SWIM, sessions, emptyList(), failures, empty)
        }

        private fun gpsOutput(records: List<SyncRecord>): SyncOutput.Sessions {
            val tracks = mutableListOf<Pair<GpsTrack, RawWatchRecord>>()
            val failures = mutableListOf<RecordFailure>()
            val empty = mutableListOf<RawWatchRecord>()
            for (record in records) {
                val raw = raw(RawRecordKind.GPS, record)
                val text = when (val verdict = sessionVerdict(record)) {
                    Verdict.Empty -> EMPTY.also { empty += raw }
                    is Verdict.Unreadable -> keptRaw(raw, verdict.reason, failures)
                    Verdict.Readable -> try {
                        val track = gpsParser.parse(record.bytes, zone)
                        tracks += track to raw
                        "decoded: track of ${track.points.size} point(s), one every ${track.intervalSeconds} s"
                    } catch (e: RecordFormatException) {
                        keptRaw(raw, e.message, failures)
                    }
                }
                noteRecord(SyncDataType.GPS, record, text)
            }
            return joinTracks(tracks, failures, emptyAnswers = empty)
        }

        /** Joins [tracks] to this sync's workouts; unmatched ones are kept for workouts that may still come. */
        private fun joinTracks(
            tracks: List<Pair<GpsTrack, RawWatchRecord>>,
            failures: List<RecordFailure>,
            reportUnmatched: Boolean = true,
            emptyAnswers: List<RawWatchRecord> = emptyList(),
        ): SyncOutput.Sessions {
            val joined = SessionAssembler.attach(roundSessions.map { it.session }, tracks.map { it.first })
            val rawByTrack = tracks.associate { (track, raw) -> track to raw }
            val updated = joined.sessions.mapIndexedNotNull { i, session ->
                val track = session.gpsTrack ?: return@mapIndexedNotNull null
                if (roundSessions[i].session.gpsTrack == track) return@mapIndexedNotNull null
                SessionWithRaw(session, roundSessions[i].raw + listOfNotNull(rawByTrack[track]))
            }
            // A session keeps the track it took, so the same track sent again is not handed out twice.
            val updatedById = updated.associateBy { it.session.id }
            roundSessions = roundSessions.map { updatedById[it.session.id] ?: it }
            pendingTracks = joined.unmatchedTracks.mapNotNull { track -> rawByTrack[track]?.let { track to it } }
            if (!reportUnmatched) return SyncOutput.Sessions(SyncDataType.GPS, updated, emptyList(), failures, emptyAnswers)
            val unmatchedRaw = pendingTracks.map { (_, raw) -> RecordFailure(raw, "no session of this sync matches the track") }
            return SyncOutput.Sessions(SyncDataType.GPS, updated, joined.unmatchedTracks, failures + unmatchedRaw, emptyAnswers)
        }

        private fun report(stopReason: String?): SyncReport {
            val all = plan.map { type -> results[type] ?: TypeResult.NotReached(type, stopReason ?: "not reached") }
            return SyncReport(all, stopReason, reconnects, dataHeld).also { report ->
                log?.note("sync: " + (if (report.finished) "complete" else "ended") + (stopReason?.let { " ($it)" } ?: ""))
                report.results.forEach { log?.note("  ${report.line(it)}") }
            }
        }
    }

    /** What a training or GPS answer holds, judged from its sync header before any decoding. */
    private sealed interface Verdict {
        data object Readable : Verdict
        data object Empty : Verdict
        data class Unreadable(val reason: String) : Verdict
    }

    private fun sessionVerdict(record: SyncRecord): Verdict = when {
        !record.complete -> Verdict.Unreadable(INCOMPLETE)
        else -> try {
            if (SyncAnswerHeader.readComplete(record.bytes).holdsNoSession(record.bytes)) Verdict.Empty else Verdict.Readable
        } catch (e: RecordFormatException) {
            Verdict.Unreadable(e.message ?: "unreadable record")
        }
    }

    /** Adds a failure for [raw] and returns the log verdict for it. */
    private fun keptRaw(raw: RawWatchRecord, reason: String?, failures: MutableList<RecordFailure>): String {
        val failure = RecordFailure(raw, reason ?: "unreadable record")
        failures += failure
        return "$KEPT_RAW${failure.reason}"
    }

    /**
     * Notes one record in the log: its sync header, what became of it and, for training and GPS
     * answers and for anything kept raw, every byte, so a capture from a user's watch can be
     * decoded later without another sync.
     */
    private fun noteRecord(type: SyncDataType, record: SyncRecord, verdict: String, stored: Boolean = false) {
        val log = log ?: return
        val header = try {
            SyncAnswerHeader.read(record.bytes).describe()
        } catch (e: RecordFormatException) {
            "no readable sync header"
        }
        val identity = RecordIdentity.of(record.bytes)?.let { ", $it" } ?: ""
        log.note("record ${if (stored) "stored " else ""}${type.label}, ${record.bytes.size} B ($header$identity): $verdict")
        if (verdict.startsWith(KEPT_RAW) || stored || !type.daily) {
            log.note("  record bytes: ${SyncLog.hex(record.bytes, Int.MAX_VALUE)}")
        }
    }

    private fun raw(kind: RawRecordKind, record: SyncRecord) = RawWatchRecord(kind, nowMillis(), record.bytes)

    /** What a record holds after its sync header, as a key: the same record sent again has the same one. */
    private fun contentKey(bytes: ByteArray): String =
        "content " + bytes.copyOfRange(minOf(bytes.size, SyncAnswerHeader.HEAD_START), bytes.size).contentHashCode().toString(16)

    /** Decodes the daily [records] of one fetch; [stored] for the past days or nights of the history phase. */
    private fun dailyOutput(type: SyncDataType, records: List<SyncRecord>, stored: Boolean): SyncOutput.Daily {
        val parsed = mutableListOf<DailyRecord>()
        val raws = mutableListOf<RawWatchRecord>()
        val failures = mutableListOf<RecordFailure>()
        for (record in records) {
            val raw = raw(RawRecordKind.DAILY, record).also { raws += it }
            val verdict = if (!record.complete) {
                keptRaw(raw, INCOMPLETE, failures)
            } else {
                try {
                    val day = dailyParser.parse(record.bytes).also { parsed += it }
                    when {
                        day == DailyRecord.Empty -> if (type == SyncDataType.SLEEP) EMPTY_NIGHT else EMPTY_DAILY
                        day is DailyRecord.Health && day.notes.isNotEmpty() -> "decoded; " + day.notes.joinToString("; ")
                        else -> "decoded"
                    }
                } catch (e: RecordFormatException) {
                    keptRaw(raw, e.message, failures)
                }
            }
            noteRecord(type, record, verdict, stored)
        }
        return SyncOutput.Daily(type, parsed, raws, failures, stored)
    }

    private fun trainingOutput(records: List<SyncRecord>): SyncOutput.Sessions {
        val sessions = mutableListOf<SessionWithRaw>()
        val failures = mutableListOf<RecordFailure>()
        val empty = mutableListOf<RawWatchRecord>()
        for (record in records) {
            val raw = raw(RawRecordKind.ACTIVITY, record)
            val text = when (val verdict = sessionVerdict(record)) {
                Verdict.Empty -> EMPTY.also { empty += raw }
                is Verdict.Unreadable -> keptRaw(raw, verdict.reason, failures)
                Verdict.Readable -> try {
                    val session = activityParser.parse(record.bytes, zone)
                    sessions += SessionWithRaw(session, listOf(raw))
                    "decoded: ${session.sport.kind.name.lowercase()} session of ${session.summary.durationSeconds} s at ${session.startLocal}" +
                        if (session.decodeGaps.isEmpty()) "" else "; not decoded: ${session.decodeGaps.joinToString("; ")}"
                } catch (e: RecordFormatException) {
                    keptRaw(raw, e.message, failures)
                }
            }
            noteRecord(SyncDataType.TRAINING, record, text)
        }
        return SyncOutput.Sessions(SyncDataType.TRAINING, sessions, emptyList(), failures, empty)
    }

    private companion object {
        const val STOPPED_BY_USER = SyncReport.STOPPED_BY_USER
        const val INCOMPLETE = "record incomplete: a continuation frame was missing"
        const val EMPTY = "empty: the watch holds none (no detail, start date not set)"
        const val EMPTY_DAILY = "empty: the watch holds nothing of the day it has not handed over"

        /** A night the watch handed over before is on the phone; it is not served twice. */
        const val EMPTY_NIGHT = "empty: the watch has no night it has not handed over yet (a night it handed over before is kept on the phone)"
        const val KEPT_RAW = "kept raw only: "
    }
}
