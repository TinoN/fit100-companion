package app.fit100companion.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The phone keeps the better copy of a day or a night: a copy replaces the stored one only when it
 * holds at least as much, so the watch's final copy of a day replaces a snapshot taken during it,
 * and an older or shorter copy never replaces a better one.
 */
class DailyMergeTest {
    private val snapshot = DailyActivity("2015-11-15", 3308, 187, 2915, 1500, 15, List(70) { MinuteActivity(47, 3, 42) })
    private val wholeDay = DailyActivity("2015-11-15", 4492, 265, 3734, 1860, 15, List(96) { MinuteActivity(47, 3, 39) })

    @Test
    fun `a day covers another when it has at least as many items and no smaller total`() {
        assertTrue(wholeDay.covers(snapshot))
        assertFalse(snapshot.covers(wholeDay))
        assertTrue(wholeDay.covers(wholeDay), "a copy covers itself")
        assertFalse(wholeDay.copy(calories = 100).covers(snapshot), "one smaller total is enough to keep the stored copy")
        assertFalse(wholeDay.copy(items = wholeDay.items.take(50)).covers(snapshot), "fewer items is no superset")
    }

    @Test
    fun `a night covers another when it has as many stages and lasts as long`() {
        val night = SleepSummary(1396, 467, 80, 365, 66, 0, List(28) { SleepStage(SleepStageKind.LIGHT, 1) })
        assertTrue(night.covers(night.copy(stages = emptyList())), "the night with its stages covers the night without")
        assertFalse(night.copy(stages = emptyList()).covers(night))
        assertFalse(night.copy(lightMinutes = 300).covers(night))
    }

    @Test
    fun `each block of a health day is laid on its own, and only where it covers the stored block`() {
        val stored = DailyHealth(
            "2015-11-16",
            sleep = SleepSummary(1396, 467, 80, 365, 66, 0),
            heartRate = DailyHeartRate(55, 48, 131, readings = 600),
            spo2 = DailySpo2(96, 94, 98, readings = 4),
        )
        val morning = DailyHealth("2015-11-16", heartRate = DailyHeartRate(57, 52, 110, readings = 100), stress = DailyStress(30, 10, 70))
        assertEquals(stored.copy(stress = DailyStress(30, 10, 70)), morning.mergedOnto(stored), "the thinner heart rate stays out, the new stress block goes in")

        val fuller = DailyHealth("2015-11-16", spo2 = DailySpo2(95, 92, 99, readings = 9))
        assertEquals(stored.copy(spo2 = DailySpo2(95, 92, 99, readings = 9)), fuller.mergedOnto(stored))
        assertEquals(fuller, fuller.mergedOnto(null))
        assertFailsWith<IllegalArgumentException> { fuller.mergedOnto(stored.copy(date = "2015-11-17")) }
    }
}
