package app.fit100companion.meditation

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GongEnvelopeTest {
    private val envelope = GongEnvelope(durationMillis = 12_800, fadeInMillis = 350, fadeOutMillis = 3_000, gain = 0.7f)

    @Test
    fun `the gong fades in, holds at a moderate level and fades out to silence`() {
        assertEquals(0f, envelope.volumeAt(0))
        assertTrue(envelope.volumeAt(100) in 0.01f..0.35f, "the strike is softened")
        assertEquals(0.7f, envelope.volumeAt(350), 1e-4f)
        assertEquals(0.7f, envelope.volumeAt(6_000), 1e-4f)
        assertTrue(envelope.volumeAt(12_400) < 0.1f, "nearly silent before the end")
        assertEquals(0f, envelope.volumeAt(12_800))
    }

    @Test
    fun `both fades only ever rise and fall`() {
        val rising = (0..350 step 10).map { envelope.volumeAt(it.toLong()) }
        assertEquals(rising.sorted(), rising)
        val falling = (9_800..12_800 step 50).map { envelope.volumeAt(it.toLong()) }
        assertEquals(falling.sortedDescending(), falling)
    }

    @Test
    fun `the curve points start and end silent, in order, for the player`() {
        val points = envelope.points()
        assertEquals(0f to 0f, points.first())
        assertEquals(1f to 0f, points.last())
        assertEquals(points.map { it.first }.distinct().sorted(), points.map { it.first }, "strictly in order")
        assertTrue(points.all { it.second in 0f..0.7f })
    }

    @Test
    fun `the curve never has more points than Android takes, whatever the recording and the steps asked for`() {
        val envelopes = listOf(
            envelope,
            GongEnvelope(durationMillis = 1_000, fadeInMillis = 800, fadeOutMillis = 800),
            GongEnvelope(durationMillis = 90_000, fadeInMillis = 5_000, fadeOutMillis = 20_000),
            GongEnvelope(durationMillis = 5_000, fadeInMillis = 0, fadeOutMillis = 0),
        )
        for (e in envelopes) for (steps in listOf(1, 7, 24, 1_000)) {
            val points = e.points(steps)
            assertTrue(points.size <= GongEnvelope.MAX_CURVE_POINTS, "$e with $steps steps gave ${points.size} points")
            assertEquals(0f to 0f, points.first())
            assertEquals(1f to 0f, points.last())
        }
    }

    @Test
    fun `the few points still follow the fades closely and reach the full gain`() {
        val points = envelope.points()
        fun interpolated(t: Float): Float {
            val after = points.indexOfFirst { it.first >= t }
            if (after <= 0) return points.first().second
            val (t0, v0) = points[after - 1]
            val (t1, v1) = points[after]
            return v0 + (v1 - v0) * (t - t0) / (t1 - t0)
        }
        for (at in 0..12_800 step 50) {
            val exact = envelope.volumeAt(at.toLong())
            assertTrue(abs(exact - interpolated(at / 12_800f)) < 0.03f, "at $at ms: exact $exact, from the points ${interpolated(at / 12_800f)}")
        }
        assertEquals(0.7f, points.maxOf { it.second })
    }

    @Test
    fun `a short recording shortens the fades rather than overlapping them`() {
        val short = GongEnvelope(durationMillis = 1_000, fadeInMillis = 800, fadeOutMillis = 800)
        assertTrue(short.volumeAt(500) > 0f)
        assertEquals(short.points().map { it.first }.distinct().sorted(), short.points().map { it.first })
    }

    @Test
    fun `the gong's own envelope strikes at once, keeps its level, and fades out over its last part`() {
        val gong = GongEnvelope(durationMillis = 2_800)
        assertEquals(gong.gain, gong.volumeAt(20), 1e-4f, "a brief fade-in, no swell")
        assertEquals(gong.gain, gong.volumeAt(2_200), 1e-4f)
        assertTrue(gong.volumeAt(2_700) < gong.gain / 2)
        assertTrue(gong.points().size <= GongEnvelope.MAX_CURVE_POINTS)
    }
}
