package app.fit100companion.protocol.sync

import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * The days the watch should have handed over in this sync, but did not: the sign that another app
 * collected the watch's records first (section 10 of `docs/fit100-protocol.md`).
 *
 * After a finished sync, the watch keeps every later day as a stored day until an app fetches and
 * closes it, and this app's history phase drains them ([HistoryPhase]). So when the stored steps
 * were drained to the end and still brought none of the days between the last finished sync and
 * today, the watch no longer held them: an app that connected in between (the official app, or the
 * watch paired with another phone) took them, and with them any workout recorded before it did.
 * The watch hands each record over only once, so the sync cannot get them back; the user can only
 * be told.
 *
 * Pure logic on what the sync already received: no request is ever sent for it.
 */
object MissedDays {
    /**
     * How many days back from today a day counts. The watch keeps a rolling window and ages old
     * days out; a day older than this may simply have aged out, which is no sign of another app.
     */
    const val WINDOW_DAYS = 7L

    /**
     * The days after [lastSyncDay] (the day of the last finished sync before this one) and before
     * [today], at most [WINDOW_DAYS] back, that no stored daily record of [history] brought.
     *
     * Empty unless the stored steps were drained to the end ([HistoryResult.Outcome.DRAINED]): a
     * phase that did not run, was capped, stopped or failed may have left the days on the watch,
     * for the next sync to bring. Also empty for a first sync ([lastSyncDay] null). The day of the
     * last sync itself is not counted: the phone holds part of it already.
     */
    fun of(lastSyncDay: LocalDate?, today: LocalDate, history: List<HistoryResult>): List<LocalDate> {
        if (lastSyncDay == null) return emptyList()
        val steps = history.firstOrNull { it.type == SyncDataType.STEPS } ?: return emptyList()
        if (steps.outcome != HistoryResult.Outcome.DRAINED) return emptyList()
        val first = maxOf(lastSyncDay.plusDays(1), today.minusDays(WINDOW_DAYS))
        if (first >= today) return emptyList()
        // A day any daily type brought was not taken by another app. A night's key is its falling
        // asleep, not a day, so sleep is left out.
        val brought = history.filter { it.type.daily && it.type != SyncDataType.SLEEP }
            .flatMap { it.records }
            .mapNotNull(::dayOf)
            .toSet()
        return generateSequence(first) { it.plusDays(1) }.takeWhile { it < today }.filter { it !in brought }.toList()
    }

    private fun dayOf(key: String): LocalDate? = try {
        LocalDate.parse(key)
    } catch (e: DateTimeParseException) {
        null
    }
}
