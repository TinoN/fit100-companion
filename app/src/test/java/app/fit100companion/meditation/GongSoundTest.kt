package app.fit100companion.meditation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The bundled gong sound itself (`tools/make_gong.py`): short, clean, and without a click at
 * either end, in a format the player loads straight from the APK.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GongSoundTest {
    private val bytes = ApplicationProvider.getApplicationContext<Application>().resources.openRawResource(R.raw.gong).use { it.readBytes() }
    private val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val samples: ShortArray by lazy {
        val data = bytes.indexOfData()
        val size = header.getInt(data - 4)
        ShortArray(size / 2) { header.getShort(data + it * 2) }
    }

    @Test
    fun `it is plain 16-bit PCM, mono, 44_1 kHz`() {
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals("WAVE", String(bytes, 8, 4))
        assertEquals(1, header.getShort(20).toInt(), "PCM")
        assertEquals(1, header.getShort(22).toInt(), "mono")
        assertEquals(RATE, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
    }

    @Test
    fun `it lasts between 2 and 3 seconds, as long as the player says it rings`() {
        val millis = samples.size * 1_000L / RATE
        assertTrue(millis in 2_000..3_000, "$millis ms")
        assertEquals(AndroidGongPlayer.RECORDING_MILLIS, millis)
    }

    @Test
    fun `it starts and ends in silence, so neither end clicks, and it never clips`() {
        val peak = samples.maxOf { abs(it.toInt()) }
        assertTrue(peak in 16_000..31_000, "loud enough, with headroom: peak $peak")
        assertTrue(samples.take(RATE / 1_000).all { abs(it.toInt()) < peak / 10 }, "the first millisecond rises from silence")
        assertTrue(samples.takeLast(RATE / 50).all { abs(it.toInt()) <= 4 }, "the last 20 ms are silent")
        assertEquals(0, samples.last().toInt())
    }

    @Test
    fun `it is a clean tone, not noise`() {
        // A tone of f Hz changes from one sample to the next by about 2 pi f / rate of its level;
        // white noise by about 1.4 times its level. The gong's highest partial is near 2.1 kHz.
        val body = samples.copyOfRange(RATE / 100, samples.size - RATE / 2).map { it.toDouble() }
        val level = sqrt(body.sumOf { it * it } / body.size)
        val change = sqrt(body.zipWithNext { a, b -> (b - a) * (b - a) }.sum() / (body.size - 1))
        assertTrue(change / level < 0.2, "sample-to-sample change ${change / level} of the level")
    }

    private fun ByteArray.indexOfData(): Int {
        var at = 12
        while (at + 8 <= size) {
            val id = String(this, at, 4)
            val length = header.getInt(at + 4)
            if (id == "data") return at + 8
            at += 8 + length + (length and 1)
        }
        error("no data chunk")
    }

    private companion object {
        const val RATE = 44_100
    }
}
