package app.fit100companion.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HeartRateSummaryTest {
    private val start = 1_794_844_800_000L

    private fun series(vararg bpm: Int) = bpm.mapIndexed { i, value -> HeartRateSample(start + 1_000L * (i + 1), value) }

    @Test
    fun `min, max, average and duration over a series`() {
        val samples = series(80, 95, 120, 150, 140, 110)
        val summary = HeartRateSummary.of(start, start + 7 * 60_000L, samples)
        assertEquals(
            HeartRateSummary(
                startedAtEpochMillis = start,
                endedAtEpochMillis = start + 7 * 60_000L,
                minBpm = 80,
                maxBpm = 150,
                averageBpm = 116, // 695 / 6 = 115.83
                sampleCount = 6,
            ),
            summary,
        )
        assertEquals(7 * 60_000L, summary?.durationMillis)
    }

    @Test
    fun `the average rounds to the nearest whole beat`() {
        assertEquals(81, HeartRateSummary.of(start, start + 3_000, series(80, 81, 81, 82))?.averageBpm, "81.0")
        assertEquals(81, HeartRateSummary.of(start, start + 3_000, series(80, 81))?.averageBpm, "80.5 rounds up")
        assertEquals(80, HeartRateSummary.of(start, start + 3_000, series(80, 80, 81))?.averageBpm, "80.33")
    }

    @Test
    fun `one reading is its own minimum, maximum and average`() {
        val summary = HeartRateSummary.of(start, start + 1_500, series(72))
        assertEquals(listOf(72, 72, 72, 1), listOf(summary?.minBpm, summary?.maxBpm, summary?.averageBpm, summary?.sampleCount))
        assertEquals(1_500L, summary?.durationMillis)
    }

    @Test
    fun `the duration runs from start to end, also across a gap without readings`() {
        val samples = listOf(HeartRateSample(start + 1_000, 100), HeartRateSample(start + 600_000, 120))
        assertEquals(15 * 60_000L, HeartRateSummary.of(start, start + 15 * 60_000L, samples)?.durationMillis)
    }

    @Test
    fun `the order of the readings does not matter`() {
        val ordered = series(90, 130, 110)
        assertEquals(HeartRateSummary.of(start, start + 5_000, ordered), HeartRateSummary.of(start, start + 5_000, ordered.reversed()))
    }

    @Test
    fun `an end before the start is no negative duration`() {
        assertEquals(0L, HeartRateSummary.of(start, start - 5_000, series(90))?.durationMillis)
    }

    @Test
    fun `no readings sum up to nothing`() {
        assertNull(HeartRateSummary.of(start, start + 60_000, emptyList()))
    }
}
