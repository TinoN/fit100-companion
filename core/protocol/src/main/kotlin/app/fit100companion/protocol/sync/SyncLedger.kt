package app.fit100companion.protocol.sync

/**
 * Every fetch of one sync, across all its connections: rule 8 ("never spray request variants")
 * and the limits of rule 9, kept where requests are written.
 *
 * One ledger belongs to one sync and is handed to every [WatchSession] the sync opens, so a fresh
 * connection cannot start the count over. The session asks [admitFetch] inside its gate, right
 * before it makes a fetch frame, and reports what the watch did with it; a fetch the ledger does
 * not admit is refused with [RequestRefusedException] and never written.
 *
 * **The round** fetches each type with its round flag ([SyncDataType.roundFlag]) once. A type is
 * fetched again in the round only when:
 * - it drains its queue in the round (workouts and tracks, [SyncDataType.drainsInRound]) and the
 *   watch's answer to its last close said "has next" 1, at most [Pacing.MAX_FOLLOW_UPS] times per
 *   sync; or
 * - its attempt stalled (no complete answer), once per sync ([Pacing.MAX_RETRIES]), and only after
 *   every type of the sync had its first turn ([firstPassDone]).
 *
 * What the watch's answers mean is decided here, once (section 8 of `docs/fit100-protocol.md`):
 * an answer, empty or not, settles the type; total silence to the first fetch of a daily type is
 * how the watch says it has nothing to send for it, which settles it too; silence about workouts
 * or tracks, a broken answer or a lost link is a stall. A silent type is taken for a stall after
 * all only when the sync says so ([reopen]), because the watch then stopped answering altogether.
 *
 * **The history phase** comes once the round is over ([roundEnded]): no daily type may be fetched
 * with its round flag or announced any more, and each daily type of the sync may be fetched with
 * [SyncFlag.STORED] (section 6.5): a first time, then again only while the answer to its last
 * stored close said "has next" 1, at most [Pacing.MAX_STORED_RECORDS] times per sync, and never
 * again once a stored fetch of it went unanswered, broke or was stopped. Workouts and tracks,
 * whose round flag is already the stored flag, go on draining their queue there only where the
 * round left it: their first fetch after the round only when the last thing the round heard of
 * them was a close answer saying "has next" 1 ([moreAfterRound]), then by the same rules as a
 * daily type. Never before the round ended.
 */
class SyncLedger {
    /** What a type's turns in the round have come to so far. */
    enum class State {
        /** Not fetched yet in this sync. */
        NOT_ASKED,

        /** A fetch was written and its answer is not in yet. */
        OPEN,

        /** Answered (with data or empty); never asked again in the round. */
        SETTLED,

        /** Its close answer said the watch holds more: one follow-up fetch is admitted. */
        MORE_WAITING,

        /** A daily type the watch did not answer at all. Never asked again in the round unless reopened. */
        NONE_RECORDED,

        /** The attempt stalled: one more attempt is admitted once every type had its turn. */
        STALLED,

        /** The user stopped the sync during this type. */
        STOPPED,
    }

    /** How a fetch the ledger admitted relates to the type's earlier fetches. */
    enum class FetchKind {
        FIRST,
        FOLLOW_UP,
        RETRY,

        /** A stored-day fetch of the history phase. */
        STORED,
    }

    private class Entry {
        var state = State.NOT_ASKED
        var fetches = 0
        var followUps = 0
        var retries = 0
        var answered = false
        var lastKind = FetchKind.FIRST

        /** The last thing heard of the type in the round was a close answer saying "has next" 1. */
        var lastMore = false
    }

    private class StoredEntry {
        var fetches = 0
        var moreWaiting = false
        var ended = false
    }

    private var plan: List<SyncDataType>? = null
    private var firstPassOver = false
    private var roundOver = false
    private val entries = LinkedHashMap<SyncDataType, Entry>()
    private val stored = LinkedHashMap<SyncDataType, StoredEntry>()

    /** The types of this sync, fixed by its first announcement; null before it. */
    val types: List<SyncDataType>? @Synchronized get() = plan

    /** The state of [type] in the round. */
    @Synchronized
    fun state(type: SyncDataType): State = entries[type]?.state ?: State.NOT_ASKED

    /** Round fetches written for [type] in this sync. */
    @Synchronized
    fun fetches(type: SyncDataType): Int = entries[type]?.fetches ?: 0

    /**
     * True when the round left [type], workouts or tracks, with its queue not drained: the last
     * thing heard of it in the round was a close answer saying "has next" 1, with its follow-ups
     * used up. The history phase goes on with it.
     */
    @Synchronized
    fun moreAfterRound(type: SyncDataType): Boolean = type.drainsInRound && entries[type]?.lastMore == true

    /** Stored-day fetches written for [type] in this sync's history phase. */
    @Synchronized
    fun storedFetches(type: SyncDataType): Int = stored[type]?.fetches ?: 0

    /**
     * Checks an announcement before it is written. The first one fixes the sync's types; a later
     * one, on a fresh connection, may only name types of the sync that may still be fetched.
     */
    @Synchronized
    internal fun admitAnnouncement(types: List<SyncDataType>) {
        if (roundOver) refuse("announce ${types.labels()} after the round ended")
        val known = plan ?: return
        val foreign = types.filter { it !in known }
        if (foreign.isNotEmpty()) refuse("announce ${foreign.labels()}: not types of this sync (${known.labels()})")
        val done = types.filter { !mayStillAsk(it, entry(it)) }
        if (done.isNotEmpty()) refuse("announce ${done.labels()}: already settled in this sync")
    }

    @Synchronized
    internal fun announced(types: List<SyncDataType>) {
        if (plan == null) plan = types.toList()
    }

    /**
     * Admits one fetch of [type] with [flag], or refuses it with [RequestRefusedException]. Called
     * by the session inside its gate, right before it makes the frame.
     */
    @Synchronized
    internal fun admitFetch(type: SyncDataType, flag: SyncFlag): FetchKind {
        val known = plan ?: refuse("fetch ${type.label} before the sync was announced")
        if (type !in known) refuse("fetch ${type.label}: not a type of this sync (${known.labels()})")
        return when {
            // Workouts and tracks after the round: the rest of their queue, in the history phase.
            roundOver && type.drainsInRound && flag == type.roundFlag -> admitStoredFetch(type)
            flag == type.roundFlag -> admitRoundFetch(type)
            type.daily && flag == SyncFlag.STORED -> admitStoredFetch(type)
            else -> refuse("fetch ${type.label} with flag ${flag.byte}: never asked")
        }
    }

    private fun admitRoundFetch(type: SyncDataType): FetchKind {
        if (roundOver) refuse("fetch ${type.label} after the round ended")
        val e = entry(type)
        return when (e.state) {
            State.NOT_ASKED -> FetchKind.FIRST
            State.MORE_WAITING -> if (e.followUps < Pacing.MAX_FOLLOW_UPS) {
                FetchKind.FOLLOW_UP
            } else {
                refuse("fetch ${type.label}: ${Pacing.MAX_FOLLOW_UPS} follow-ups used up")
            }
            State.STALLED -> when {
                type.trial -> refuse("fetch ${type.label}: a trial type gets no second attempt")
                e.retries >= Pacing.MAX_RETRIES -> refuse("fetch ${type.label}: stalled again, its ${Pacing.MAX_RETRIES} more attempt(s) used up")
                !firstPassOver -> refuse("fetch ${type.label} again before every type had its turn")
                else -> FetchKind.RETRY
            }
            State.OPEN -> refuse("fetch ${type.label}: its previous fetch is still open")
            State.SETTLED, State.NONE_RECORDED, State.STOPPED -> refuse("fetch ${type.label}: already asked once in this sync (${e.state.name.lowercase().replace('_', ' ')})")
        }
    }

    private fun admitStoredFetch(type: SyncDataType): FetchKind {
        if (!roundOver) refuse("fetch stored ${type.label} before the round ended")
        val e = stored.getOrPut(type) { StoredEntry() }
        when {
            e.ended -> refuse("fetch stored ${type.label}: its stored records ended for this sync")
            e.fetches == 0 && type.drainsInRound && !moreAfterRound(type) ->
                refuse("fetch stored ${type.label}: the round did not leave it with a close answer saying has next 1")
            e.fetches == 0 -> Unit
            !e.moreWaiting -> refuse("fetch stored ${type.label} again although its last close answer did not say has next 1")
            e.fetches >= Pacing.MAX_STORED_RECORDS -> refuse("fetch stored ${type.label}: its ${Pacing.MAX_STORED_RECORDS} stored records per sync are used up")
        }
        return FetchKind.STORED
    }

    /**
     * Every type of the sync had its turn (asked, or passed over because its connection failed
     * before it could be asked): from now on a stalled type may get its one more attempt.
     */
    @Synchronized
    fun firstPassDone() {
        firstPassOver = true
    }

    /**
     * The round is over: no type may be fetched with its round flag or announced again in this
     * sync, and the stored records of the daily types may now be fetched.
     */
    @Synchronized
    fun roundEnded() {
        roundOver = true
    }

    @Synchronized
    internal fun fetchWritten(type: SyncDataType, flag: SyncFlag, kind: FetchKind) {
        if (inHistory(type, flag)) {
            stored.getOrPut(type) { StoredEntry() }.apply {
                fetches++
                moreWaiting = false
            }
            return
        }
        val e = entry(type)
        e.fetches++
        when (kind) {
            FetchKind.FIRST, FetchKind.STORED -> Unit
            FetchKind.FOLLOW_UP -> e.followUps++
            FetchKind.RETRY -> e.retries++
        }
        e.lastKind = kind
        e.lastMore = false
        e.state = State.OPEN
    }

    /** The watch answered the fetch of [type] with [flag]; whether it holds more is said by the close answer. */
    @Synchronized
    internal fun answered(type: SyncDataType, flag: SyncFlag) {
        if (inHistory(type, flag)) return
        val e = entry(type)
        e.answered = true
        e.state = State.SETTLED
    }

    /**
     * The watch confirmed the close of [type] with [flag]; [more] when its close answer said
     * "has next" 1. Only workouts and tracks are fetched again in the round for it; a daily type's
     * stored records, and what the round left of a workout or track queue, are fetched again in
     * the history phase.
     */
    @Synchronized
    internal fun closed(type: SyncDataType, flag: SyncFlag, more: Boolean) {
        if (inHistory(type, flag)) {
            stored[type]?.moreWaiting = more
            return
        }
        val e = entry(type)
        if (e.state != State.SETTLED && e.state != State.MORE_WAITING) return
        e.lastMore = more
        e.state = if (more && type.drainsInRound && e.followUps < Pacing.MAX_FOLLOW_UPS) State.MORE_WAITING else State.SETTLED
    }

    /** The watch sent not one frame within the fetch's answer time while the link stayed up. */
    @Synchronized
    internal fun unanswered(type: SyncDataType, flag: SyncFlag) {
        if (endStored(type, flag)) return
        val e = entry(type)
        e.state = if (type.daily && !e.answered && e.lastKind == FetchKind.FIRST) State.NONE_RECORDED else State.STALLED
    }

    /** The fetch broke: a corrupt or unfinished answer, its budget used up, or the link lost. */
    @Synchronized
    internal fun broken(type: SyncDataType, flag: SyncFlag) {
        if (endStored(type, flag)) return
        entry(type).state = State.STALLED
    }

    /** The user stopped the sync while [type] was being fetched. */
    @Synchronized
    internal fun stopped(type: SyncDataType, flag: SyncFlag) {
        if (endStored(type, flag)) return
        entry(type).state = State.STOPPED
    }

    /**
     * Takes a silent daily type for a stall after all, because the watch stopped answering right
     * after it: it is admitted once more, like any type that stalled. Returns false when [type] was
     * not settled by silence.
     */
    @Synchronized
    fun reopen(type: SyncDataType): Boolean {
        val e = entry(type)
        // A trial type the watch left unanswered is settled for good: it is never asked again.
        if (e.state != State.NONE_RECORDED || type.trial) return false
        e.state = State.STALLED
        return true
    }

    /** Ends the stored records of [type] for this sync when the request was one of the history phase; true when it was. */
    private fun endStored(type: SyncDataType, flag: SyncFlag): Boolean {
        if (!inHistory(type, flag)) return false
        stored.getOrPut(type) { StoredEntry() }.ended = true
        return true
    }

    /** True for a request of the history phase: a daily type's stored flag, or any request once the round ended. */
    private fun inHistory(type: SyncDataType, flag: SyncFlag): Boolean = flag != type.roundFlag || roundOver

    private fun mayStillAsk(type: SyncDataType, e: Entry) =
        e.state == State.NOT_ASKED || e.state == State.STALLED && !type.trial && e.retries < Pacing.MAX_RETRIES

    private fun entry(type: SyncDataType) = entries.getOrPut(type) { Entry() }

    private fun refuse(reason: String): Nothing = throw RequestRefusedException(reason)

    private fun List<SyncDataType>.labels() = joinToString(", ") { it.label }
}

/**
 * A request that would break a freeze-safety rule of `docs/fit100-protocol.md` was refused before
 * a single byte of it was written. It means a bug in the sync logic, never a watch problem.
 */
class RequestRefusedException(reason: String) : IllegalStateException("request refused: $reason")
