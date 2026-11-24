package app.fit100companion.protocol.sync

import app.fit100companion.protocol.sync.HistoryResult.Outcome
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** [MissedDays]: the days the watch no longer held for this app, because another app took them first. */
class MissedDaysTest {
    private val today = LocalDate.of(2015, 11, 23)

    private fun drained(type: SyncDataType, vararg records: String) = HistoryResult(type, Outcome.DRAINED, records.toList(), fetches = records.size + 1)

    /** The history phase of a sync on 2015-11-23: every stored queue empty at its first fetch. */
    private val allEmpty = listOf(SyncDataType.STEPS, SyncDataType.SLEEP, SyncDataType.HEART_RATE, SyncDataType.SPO2, SyncDataType.STRESS).map { drained(it) }

    private fun days(vararg text: String) = text.map(LocalDate::parse)

    @Test
    fun `on a sync of 2015-11-23 the three days since the sync of 11-19 never came`() {
        assertEquals(days("2015-11-20", "2015-11-21", "2015-11-22"), MissedDays.of(LocalDate.of(2015, 11, 19), today, allEmpty))
    }

    @Test
    fun `days the stored queues brought are not missed, whichever daily type brought them`() {
        val history = listOf(
            drained(SyncDataType.STEPS, "2015-11-20"),
            drained(SyncDataType.SLEEP, "2015-11-21 23:10"),
            drained(SyncDataType.HEART_RATE, "2015-11-20", "2015-11-22"),
        )
        assertEquals(days("2015-11-21"), MissedDays.of(LocalDate.of(2015, 11, 19), today, history), "a night's key is no day")
    }

    @Test
    fun `nothing is missed after a sync yesterday or today, or on a first sync`() {
        assertEquals(emptyList(), MissedDays.of(today.minusDays(1), today, allEmpty))
        assertEquals(emptyList(), MissedDays.of(today, today, allEmpty))
        assertEquals(emptyList(), MissedDays.of(null, today, allEmpty))
    }

    @Test
    fun `only the last seven days count, older ones may have aged out on the watch`() {
        assertEquals(
            days("2015-11-16", "2015-11-17", "2015-11-18", "2015-11-19", "2015-11-20", "2015-11-21", "2015-11-22"),
            MissedDays.of(LocalDate.of(2015, 10, 1), today, allEmpty),
        )
    }

    @Test
    fun `nothing is claimed unless the stored steps were drained to the end`() {
        val last = LocalDate.of(2015, 11, 19)
        assertEquals(emptyList(), MissedDays.of(last, today, emptyList()), "no history phase ran")
        for (outcome in Outcome.entries - Outcome.DRAINED) {
            val history = listOf(HistoryResult(SyncDataType.STEPS, outcome)) + allEmpty.drop(1)
            assertEquals(emptyList(), MissedDays.of(last, today, history), "steps $outcome: the days may still wait on the watch")
        }
    }

    @Test
    fun `workout and track keys never count as days`() {
        val history = allEmpty + drained(SyncDataType.TRAINING, "2015-11-21 10:00:00")
        assertEquals(days("2015-11-20", "2015-11-21", "2015-11-22"), MissedDays.of(LocalDate.of(2015, 11, 19), today, history))
    }
}
