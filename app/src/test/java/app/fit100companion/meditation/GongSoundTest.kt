package app.fit100companion.meditation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The two bundled gong tones: the approved recordings byte for byte (ASSET-LICENSES.md), in a
 * format the player loads straight from the APK.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GongSoundTest {
    private val approved = mapOf(
        GongTone.BRIGHT to "8263219602055025d5f8c9cc6e092cf543c391cf613e70a24c6095e26b5c2b63",
        GongTone.DEEP to "49dfd562c490851c3385b67d82dd30d55f9e708db3b2fdc9ccbad5c7dedb2278",
    )

    private fun bytes(tone: GongTone) =
        ApplicationProvider.getApplicationContext<Application>().resources.openRawResource(AndroidGongPlayer.recording(tone)).use { it.readBytes() }

    @Test
    fun `each tone is the approved file, unchanged`() {
        for (tone in GongTone.entries) {
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes(tone)).joinToString("") { "%02x".format(it) }
            assertEquals(approved.getValue(tone), sha, "$tone")
        }
    }

    @Test
    fun `each is 16-bit PCM that lasts as long as the player says it rings, and ends in silence`() {
        for (tone in GongTone.entries) {
            val bytes = bytes(tone)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
            var at = 12
            var rate = 0
            var channels = 0
            while (String(bytes, at, 4) != "data") {
                if (String(bytes, at, 4) == "fmt ") {
                    assertEquals(1, header.getShort(at + 8).toInt(), "PCM")
                    channels = header.getShort(at + 10).toInt()
                    rate = header.getInt(at + 12)
                    assertEquals(16, header.getShort(at + 22).toInt())
                }
                at += 8 + header.getInt(at + 4).let { it + (it and 1) }
            }
            val size = header.getInt(at + 4)
            assertEquals(AndroidGongPlayer.RECORDING_MILLIS, size / (2L * channels) * 1_000 / rate, "$tone")
            assertTrue(abs(header.getShort(at + 8 + size - 2).toInt()) <= 4, "$tone ends in silence")
        }
    }
}
