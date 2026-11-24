package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.parse.RecordIdentity
import app.fit100companion.protocol.parse.SyncAnswerHeader
import app.fit100companion.protocol.parse.SyncRecord
import app.fit100companion.protocol.parse.SyncRecordAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import kotlin.time.TimeMark

/** How the stored past days or nights of one daily type, or the rest of the workout or track queue, went in a sync's history phase. */
data class HistoryResult(
    val type: SyncDataType,
    val outcome: Outcome,
    /** What arrived, each saved before its close: the day, for sleep the night's falling asleep, for a workout or track its start, in the watch's order. */
    val records: List<String> = emptyList(),
    /** Stored-record fetches written for the type. */
    val fetches: Int = 0,
    /** Why the type asked no more, or did not run. */
    val reason: String? = null,
) {
    enum class Outcome {
        /** Not asked in this sync: the round did not end cleanly, or the phase ended before the type. */
        NOT_RUN,

        /** The watch handed over every stored record it holds: its close said "has next" 0, or it sent an empty answer, today's day (a daily type), or a record again. */
        DRAINED,

        /** [Pacing.MAX_STORED_RECORDS] arrived while the watch still said "has next" 1; the rest waits for the next sync. */
        CAPPED,

        /** The phase's [Pacing.HISTORY_BUDGET] ran out while the watch may hold more; the rest waits for the next sync. */
        OUT_OF_TIME,

        /** Not one frame within [Pacing.FETCH_FIRST_FRAME]: one blind close and the settle followed. */
        SILENT,

        /** A broken or slow answer, a lost link, a failed save or an unconfirmed close; what was open is not closed, so the watch keeps it. */
        FAILED,

        /** The user stopped the sync. */
        STOPPED,
    }

    /** True when the watch still holds stored records of this type that this sync did not fetch. */
    val moreWaiting: Boolean
        get() = outcome == Outcome.NOT_RUN || outcome == Outcome.CAPPED || outcome == Outcome.OUT_OF_TIME || outcome == Outcome.FAILED

    /** One readable line for the log and its header. */
    val line: String
        get() = "stored ${type.label}: " + when (outcome) {
            Outcome.NOT_RUN -> "not asked (${reason ?: "not run"})"
            Outcome.SILENT -> "not answered: nothing within ${Pacing.FETCH_FIRST_FRAME}, one blind close, then the settle"
            Outcome.STOPPED -> "stopped by the user" + arrived()
            else -> "${records.size} record(s)${dates()} in ${if (fetches == 1) "1 fetch" else "$fetches fetches"}; ${reason ?: outcome.name.lowercase()}"
        }

    private fun dates(): String = if (records.isEmpty()) "" else " (${records.joinToString(", ")})"

    private fun arrived(): String = if (records.isEmpty()) "" else "; ${records.size} record(s) saved before it: ${records.joinToString(", ")}"
}

/**
 * The history phase (section 6.5 of `docs/fit100-protocol.md`): right after a round that finished
 * on its first connection, on that same connection, each type of [types] in turn drains the stored
 * records the watch has not handed over yet, whatever their date: past days of steps, heart rate
 * and SpO2, past nights of sleep, and the workouts and tracks the round's follow-ups left queued
 * (only those the round left with a close answer saying "has next" 1; workouts and tracks are
 * asked with their round flag, which is the stored flag already).
 *
 * One stored record per fetch, `00 <code> 00 00 00`, under the round's pacing (1.5 s quiet before
 * it, the first frame within 15 s, complete after 3 s of quiet, at most [Pacing.TYPE_BUDGET] of its
 * own): what arrives is handed out to be saved under its own identity ([RecordIdentity]), and only
 * then closed with `01 <code> 00 00 00`, whose answer says "has next". The type is fetched again
 * after the usual pause only while that close answer said "has next" 1. A type ends when:
 *
 * - the close answer says "has next" 0, or the answer is empty (no detail, or a zero date): closed,
 *   as an empty answer always is;
 * - a record repeats one received before in this drain (the watch did not drop it), or, for a daily
 *   type, is dated today or later (the running day; for a night, one that ended after today), or
 *   its date (a workout's or track's start) cannot be read: saved, closed, and nothing more asked
 *   of the type;
 * - [Pacing.MAX_STORED_RECORDS] arrived: what is left is not fetched, so the watch keeps it for the
 *   next sync;
 * - not one frame comes within [Pacing.FETCH_FIRST_FRAME]: the round's one blind close and the
 *   settle (rule 4), and the next type; a second such silence in a row ends the phase.
 *
 * No close on doubt: a broken or too slow answer, a lost link, a save that failed or an unconfirmed
 * close end the whole phase, and the record that was open is not closed, so the watch keeps it. No
 * fetch starts once [Pacing.HISTORY_BUDGET] has passed since the phase began. Stop ends the
 * running fetch at once with at most one close (rule 6). The session's [SyncLedger] admits each
 * stored fetch by the same rules, so a mistake here is refused before it reaches the watch.
 */
internal class HistoryPhase(
    private val session: WatchSession,
    private val types: List<SyncDataType>,
    /** The phone's calendar day: a stored record of it or later is the running day. */
    private val today: LocalDate,
    private val log: SyncLog?,
    private val onProgress: (SyncProgress) -> Unit,
    /** Decodes the stored records of one fetch and hands the output out to be saved; throws when saving failed. */
    private val handOut: suspend (SyncDataType, List<SyncRecord>) -> Unit,
) {
    init {
        require(types.distinct() == types) { "each type once: $types" }
    }

    suspend fun run(): List<HistoryResult> {
        log?.note("history: the round is complete; the stored records follow on this connection: ${types.joinToString(", ") { it.label }}")
        session.ledger.roundEnded()
        val started = session.markNow()
        val results = mutableListOf<HistoryResult>()
        // Why the types still to come are not asked; null while the phase goes on.
        var ended: String? = null
        var silentInARow = 0
        for (type in types) {
            val current = ended
            if (current != null) {
                results += HistoryResult(type, HistoryResult.Outcome.NOT_RUN, reason = current)
                continue
            }
            val result = drain(type, started)
            results += result
            log?.note("history: ${result.line}")
            when (result.outcome) {
                HistoryResult.Outcome.STOPPED -> ended = SyncReport.STOPPED_BY_USER
                HistoryResult.Outcome.FAILED -> ended = "the stored ${type.label} ended early"
                HistoryResult.Outcome.OUT_OF_TIME -> ended = "the history phase's ${Pacing.HISTORY_BUDGET} are used up"
                HistoryResult.Outcome.SILENT -> {
                    silentInARow++
                    ended = settleAfterSilence() ?: if (silentInARow >= 2) "the watch left two types in a row unanswered" else null
                }
                else -> silentInARow = 0
            }
        }
        return results
    }

    /**
     * The silence after a fetch the watch left unanswered (its one blind close is written): wakes at
     * once on Stop, then readies the session for the next type. Returns why the phase cannot go on, or null.
     */
    private suspend fun settleAfterSilence(): String? {
        log?.note("history: letting the watch settle for ${Pacing.SETTLE_AFTER_STALL}")
        session.settle()
        if (session.stopRequested) return SyncReport.STOPPED_BY_USER
        if (session.linkLost) return "the link went while the watch settled"
        session.reset()
        val state = session.state.value
        return if (state == SessionState.Ready) null else "the session cannot go on ($state)"
    }

    /** The stored records of [type], one fetch after the other, until one of the ends above. */
    private suspend fun drain(type: SyncDataType, started: TimeMark): HistoryResult {
        val received = mutableListOf<String>()
        var fetches = 0
        while (true) {
            if (session.stopRequested) return HistoryResult(type, HistoryResult.Outcome.STOPPED, received, fetches, SyncReport.STOPPED_BY_USER)
            if (started.elapsedNow() >= Pacing.HISTORY_BUDGET) {
                return HistoryResult(type, HistoryResult.Outcome.OUT_OF_TIME, received, fetches, "the history phase's ${Pacing.HISTORY_BUDGET} are used up; the rest waits for the next sync")
            }
            onProgress(SyncProgress.History(type, received.size))
            fetches++
            log?.note("history: stored ${type.label}: fetch $fetches of at most ${Pacing.MAX_STORED_RECORDS}")
            val step = fetchOnce(type, fetches)
            when (step) {
                FetchStep.Silent -> return HistoryResult(type, HistoryResult.Outcome.SILENT, received, fetches)
                is FetchStep.Ended -> return HistoryResult(type, step.outcome, received + step.records, fetches, step.reason)
                is FetchStep.Answered -> Unit
            }
            val keys = step.identities.mapNotNull { it?.key }
            val repeated = keys.firstOrNull { it in received }
            val current = step.identities.firstOrNull { it != null && runningDay(type, it) }
            received += keys.filter { it !in received }
            val endedBy = when {
                step.empty -> "fetch $fetches brought an empty answer: nothing more stored"
                repeated != null -> "fetch $fetches brought $repeated again: the watch repeats itself"
                current != null -> "fetch $fetches brought $current, the running day: the stored ${type.label} end here"
                step.identities.any { it == null } -> "fetch $fetches brought a record whose date cannot be read"
                !step.hasNext -> "the close answer of fetch $fetches said has next 0: nothing more stored"
                else -> null
            }
            if (endedBy != null) return HistoryResult(type, HistoryResult.Outcome.DRAINED, received, fetches, endedBy)
            if (fetches >= Pacing.MAX_STORED_RECORDS) {
                return HistoryResult(
                    type, HistoryResult.Outcome.CAPPED, received, fetches,
                    "the cap of ${Pacing.MAX_STORED_RECORDS} is reached while the watch still says has next 1; the rest waits for the next sync",
                )
            }
            log?.note("history: stored ${type.label}: the close answer said has next 1, so another stored record waits")
        }
    }

    /**
     * True when [identity] is the running day of a daily type: today or later, or for a night, one
     * that ended after today. A workout or track of today is a stored record like any other.
     */
    private fun runningDay(type: SyncDataType, identity: RecordIdentity): Boolean = when {
        !type.daily -> false
        type == SyncDataType.SLEEP -> identity.day.isAfter(today)
        else -> !identity.day.isBefore(today)
    }

    /** How one stored-record fetch ended. */
    private sealed interface FetchStep {
        /** What arrived was saved, closed, and the watch confirmed the close; [hasNext] is its "has next". */
        class Answered(val identities: List<RecordIdentity?>, val empty: Boolean, val hasNext: Boolean) : FetchStep

        /** Not one frame within the answer time: the one blind close was written. */
        data object Silent : FetchStep

        /** The fetch ended early, as [outcome]; the [records] that arrived were saved before anything else was written. */
        class Ended(val outcome: HistoryResult.Outcome, val records: List<String>, val reason: String) : FetchStep
    }

    /** Stored-record fetch number [fetch] of [type]: fetch, save, close. */
    private suspend fun fetchOnce(type: SyncDataType, fetch: Int): FetchStep {
        if (session.stopRequested) return FetchStep.Ended(HistoryResult.Outcome.STOPPED, emptyList(), SyncReport.STOPPED_BY_USER)
        val frames = try {
            withTimeout(Pacing.TYPE_BUDGET) { session.exchange(SyncRequest.Fetch(type, SyncFlag.STORED)).frames }
        } catch (e: TimeoutCancellationException) {
            val saved = salvage(type).orEmpty()
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, saved, "the watch took longer than ${Pacing.TYPE_BUDGET} for fetch $fetch; not closed, so the watch keeps it")
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                // The one close goes out only once what arrived is saved.
                if (salvage(type) != null) session.closeOut()
            }
            throw e
        } catch (e: ExchangeAbortedException) {
            val saved = salvage(type)
            if (saved == null) {
                return FetchStep.Ended(HistoryResult.Outcome.STOPPED, emptyList(), "${SyncReport.STOPPED_BY_USER}; what had arrived could not be saved, so it was not closed and the watch keeps it")
            }
            session.closeOut()
            return FetchStep.Ended(HistoryResult.Outcome.STOPPED, saved, SyncReport.STOPPED_BY_USER)
        } catch (e: LinkLostException) {
            val saved = salvage(type).orEmpty()
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, saved, "${e.message ?: "link lost"}; not closed, so the watch keeps it")
        } catch (e: ExchangeFailedException) {
            val salvaged = salvage(type)
            val saved = salvaged.orEmpty()
            if (salvaged == null) return FetchStep.Ended(HistoryResult.Outcome.FAILED, saved, "saving failed; not closed, so the watch keeps it")
            if (e is ExchangeTimeoutException && e.framesReceived == 0 && saved.isEmpty()) {
                // The round's rule for a fetch left unanswered: one blind close, then the settle.
                session.closeOut()
                log?.note("history: stored ${type.label}: fetch $fetch was not answered within ${Pacing.FETCH_FIRST_FRAME}; one blind close written")
                return FetchStep.Silent
            }
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, saved, "${e.message ?: "no usable answer"}; not closed, so the watch keeps it")
        } catch (e: IllegalStateException) {
            return stoppedOr(emptyList(), e)
        }

        val records = SyncRecordAssembler().apply { frames.forEach(::accept) }.finish()
        val identities = records.map { RecordIdentity.of(it.bytes) }
        val keys = identities.mapNotNull { it?.key }
        log?.note("history: stored ${type.label}: ${frames.size} frame(s) made ${records.size} record(s)" + if (keys.isEmpty()) "" else ": ${keys.joinToString(", ")}")
        val failedSave = save(type, records)
        if (failedSave != null) return FetchStep.Ended(HistoryResult.Outcome.FAILED, emptyList(), "$failedSave; not closed, so the watch keeps it")
        if (records.any { !whole(it) }) {
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, keys, "fetch $fetch brought an incomplete record (kept raw); not closed, so the watch keeps it")
        }

        val close = try {
            session.exchange(SyncRequest.Close(type, SyncFlag.STORED)).frames.first()
        } catch (e: ExchangeAbortedException) {
            session.closeOut()
            return FetchStep.Ended(HistoryResult.Outcome.STOPPED, keys, SyncReport.STOPPED_BY_USER)
        } catch (e: LinkLostException) {
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, keys, "the watch did not confirm the close of fetch $fetch: ${e.message}")
        } catch (e: ExchangeFailedException) {
            // The close was written; nothing is open any more, so this only starts the settle.
            session.closeOut()
            return FetchStep.Ended(HistoryResult.Outcome.FAILED, keys, "the watch did not confirm the close of fetch $fetch: ${e.message}")
        } catch (e: IllegalStateException) {
            return stoppedOr(keys, e)
        }
        val hasNext = IdoCommands.hasNext(close)
        log?.note("history: stored ${type.label}: close answered, has next ${IdoCommands.hasNextByte(close) ?: "absent"}")
        val empty = records.isEmpty() || records.all { RecordIdentity.isEmpty(it.bytes) }
        return FetchStep.Answered(identities, empty, hasNext)
    }

    /** True when [record] holds every byte its header announces, with no frame missing in between. */
    private fun whole(record: SyncRecord): Boolean = record.complete && try {
        SyncAnswerHeader.read(record.bytes).end <= record.bytes.size
    } catch (e: RecordFormatException) {
        false
    }

    private fun stoppedOr(records: List<String>, e: IllegalStateException): FetchStep.Ended =
        if (session.stopRequested) {
            FetchStep.Ended(HistoryResult.Outcome.STOPPED, records, SyncReport.STOPPED_BY_USER)
        } else {
            FetchStep.Ended(HistoryResult.Outcome.FAILED, records, e.message ?: "the session cannot be used")
        }

    /**
     * Saves the complete frames a fetch received before it ended early, before anything else is
     * written to the watch. Returns the identities of the records saved, or null when saving them
     * failed: then not even the one closing write may follow.
     */
    private suspend fun salvage(type: SyncDataType): List<String>? {
        val frames = session.takeUnfinishedAnswer()
        if (frames.isEmpty()) return emptyList()
        val records = SyncRecordAssembler().apply { frames.forEach(::accept) }.finish()
        log?.note("history: stored ${type.label}: saving the ${records.size} record(s) of ${frames.size} frame(s) that arrived before the fetch ended")
        if (save(type, records) != null) return null
        return records.mapNotNull { RecordIdentity.of(it.bytes)?.key }
    }

    /** Hands [records] out to be saved; returns why saving failed, or null. */
    private suspend fun save(type: SyncDataType, records: List<SyncRecord>): String? {
        if (records.isEmpty()) return null
        return try {
            handOut(type, records)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log?.note("history: stored ${type.label}: saving failed: ${e.javaClass.simpleName}: ${e.message}")
            "saving failed: ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
