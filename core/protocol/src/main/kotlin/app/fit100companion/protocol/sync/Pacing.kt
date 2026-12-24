package app.fit100companion.protocol.sync

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * How the phone paces every conversation with the watch: the values of section 1.4 of
 * `docs/fit100-protocol.md`. The gentle sync round ran on a Fit100 M again and again
 * without a hang; its pauses are since brought towards Hub's (70 to 160 ms between requests),
 * while its shape (one request at a time, only documented requests) stays.
 *
 * These are fixed values, not a policy anyone can loosen: gentle, one request at a time, is the
 * only mode. [WatchSession] applies the pauses and answer times to every request it writes, and
 * [WatchSync] applies the budgets and limits to the round. None may be relaxed without a new
 * on-device result that justifies it.
 */
object Pacing {
    /** Longest wait for the answer to the start of a file transfer (Hub's schema: 10 s). */
    val ASSIST_START_ANSWER: Duration = 10.seconds

    /** Longest wait for the answer to the connection mode or PRN request of a file transfer (Hub's schema: 4 s). */
    val ASSIST_ANSWER: Duration = 4.seconds

    /** Longest wait for the watch's notice after a batch of pieces of a file transfer. */
    val ASSIST_NOTICE: Duration = 5.seconds

    /** Longest wait for the answer to the end of a file transfer; the watch may first write the file away. */
    val ASSIST_END_ANSWER: Duration = 10.seconds

    /** Longest wait for the watch's event after an accepted end (in the official app's push it came 0.8 s later). */
    val ASSIST_EVENT: Duration = 3.seconds

    /**
     * Longest a GPS assist push may keep the link busy. The fast transfer takes seconds (the
     * official app: 6.5 s for the same file); even one notice per piece stays within this, which is
     * half the official app's own limit.
     */
    val ASSIST_BUDGET: Duration = 60.seconds

    /**
     * Quiet time before each command of a GPS assist push, as the official app leaves between its
     * own (about 150 ms). The pieces themselves are not paced: see [WatchSession.pushAssistFile].
     */
    val ASSIST_PAUSE: Duration = 150.milliseconds

    /**
     * Quiet time between the end of one step of the sync (an answer, a silence, a write) and the
     * next write: 750 ms in earlier versions, now about twice Hub's slowest gap between requests.
     */
    val PAUSE: Duration = 300.milliseconds

    /**
     * Quiet time before each fetch, measured from the end of the exchange before it (the pause
     * included). It was 1.5 s, what every captured round of the gentle sync left; Hub leaves no
     * more before a fetch than before any other request, so neither does the sync now.
     */
    val QUIET_BEFORE_FETCH: Duration = PAUSE

    /** Longest wait for the first frame of a fetch answer; the watch gathers a whole day first. */
    val FETCH_FIRST_FRAME: Duration = 15.seconds

    /** Longest wait for the first frame of any other framed answer (announcement, close). */
    val FRAMED_FIRST_FRAME: Duration = 10.seconds

    /**
     * Quiet time after the last frame of a fetch answer whose record does not reach the size its
     * header declares (no readable header, too short or too long, a second record): the fallback
     * ending. A record complete by its declared size ends its answer at once.
     */
    val ANSWER_QUIET: Duration = 3.seconds

    /** Longest wait for the answer to a connect command, the bind excepted. */
    val SHORT_ANSWER: Duration = 3.seconds

    /**
     * Longest wait for the answer to the one-time bind of a watch that reports itself not bound:
     * Hub's own answer time for it, since the watch may first ask its wearer to confirm.
     */
    val BIND_ANSWER: Duration = 15.seconds

    /** Longest the BLE stack may take to accept one write. */
    val WRITE: Duration = 5.seconds

    /** Silence after a type stalled and got its one close, before anything else is written. */
    val SETTLE_AFTER_STALL: Duration = 4.seconds

    /** Longest one fetch of a type may keep the link busy, however much the watch sends. */
    val TYPE_BUDGET: Duration = 60.seconds

    /** Quiet time between closing a connection and opening a fresh one, so the watch notices the drop. */
    val RECONNECT_PAUSE: Duration = 3.seconds

    /**
     * Longest wait for the watch to stop sending before a write. A watch that keeps a frame open
     * or keeps streaming past it is not written to at all: rule 5 forbids writing into its stream.
     */
    val STREAM_QUIET_LIMIT: Duration = 10.seconds

    /** Fresh connections one sync may open to recover. */
    const val MAX_RECONNECTS = 3

    /** Stalls in a row on one connection after which the next type gets a fresh connection. */
    const val STALLS_BEFORE_RECONNECT = 2

    /** Further fetches of workouts, and of tracks, per sync while each close answer says the watch holds more. */
    const val MAX_FOLLOW_UPS = 8

    /** More attempts per sync for a type that stalled, after every other type had its turn. */
    const val MAX_RETRIES = 1

    /** Upper bound on frames in one answer, so a misbehaving stream cannot grow forever. */
    const val MAX_ANSWER_FRAMES = 8192

    /**
     * Stored records (past days or nights) one daily type may hand over in one sync's history
     * phase. What is left is not fetched, so it stays on the watch, unacknowledged, for the next sync.
     */
    const val MAX_STORED_RECORDS = 14

    /** No fetch of the history phase starts later than this after the phase began. */
    val HISTORY_BUDGET: Duration = 5.minutes
}
