package app.fit100companion.meditation

import android.app.Application
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.VolumeShaper
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowMediaPlayer.MediaInfo
import org.robolectric.shadows.util.DataSource
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The gong against the real framework classes: Android refuses a volume curve of more than 16
 * points outright, and that once made every gong fail without a sound.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidGongPlayerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val players = mutableListOf<MediaPlayer>()

    @Before
    fun recording() {
        ShadowLog.clear()
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(RECORDING), MediaInfo(AndroidGongPlayer.RECORDING_MILLIS.toInt(), 0))
    }

    private fun gong(load: (MediaPlayer) -> Unit = { it.setDataSource(RECORDING) }) =
        AndroidGongPlayer(context, newPlayer = { MediaPlayer().also { players += it } }, load = load)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private val ringing get() = players.last().let { shadowOf(it).state }

    private fun errors() = ShadowLog.getLogsForTag(AndroidGongPlayer.TAG).filter { it.type >= android.util.Log.WARN }

    @Test
    fun `the fade curve is accepted by the real VolumeShaper, within its 16 points`() {
        val curve = AndroidGongPlayer.fadeCurve(AndroidGongPlayer.RECORDING_MILLIS)
        assertTrue(curve.times.size <= FRAMEWORK_MAX_POINTS, "${curve.times.size} points")
        assertEquals(0f, curve.times.first())
        assertEquals(1f, curve.times.last())
        assertEquals(0f, curve.volumes.first())
        assertEquals(0f, curve.volumes.last())
        assertTrue(curve.volumes.max() > 0.5f, "the gong is not played silently")
    }

    @Test
    fun `the framework takes 16 points and refuses a 17th, as it refused the 50 the gong once sent`() {
        fun curveOf(points: Int) = VolumeShaper.Configuration.Builder()
            .setDuration(12_800)
            .setCurve(FloatArray(points) { it / (points - 1f) }, FloatArray(points) { 0.5f })
            .build()
        assertEquals(FRAMEWORK_MAX_POINTS, curveOf(FRAMEWORK_MAX_POINTS).times.size)
        assertFailsWith<IllegalArgumentException> { curveOf(FRAMEWORK_MAX_POINTS + 1) }
        assertFailsWith<IllegalArgumentException> { curveOf(50) }
        assertEquals(FRAMEWORK_MAX_POINTS, GongEnvelope.MAX_CURVE_POINTS)
    }

    @Test
    fun `a gong asked for after the recording is loaded starts, and nothing is logged as a failure`() {
        val gong = gong()
        gong.prepare()
        idle()
        gong.play(Gong.START)
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
        assertEquals(emptyList(), errors())
    }

    @Test
    fun `a gong asked for while the recording still loads sounds as soon as it is ready`() {
        val gong = gong()
        gong.prepare()
        gong.play(Gong.START)
        assertTrue(ringing != ShadowMediaPlayer.State.STARTED, "not before it is loaded")
        idle()
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
        assertEquals(1, players.size)
    }

    @Test
    fun `a gong without a prepared player prepares itself and sounds`() {
        val gong = gong()
        gong.play(Gong.END)
        idle()
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
    }

    @Test
    fun `the one player strikes every gong of the sit, each from its start`() {
        val gong = gong()
        gong.prepare()
        idle()
        gong.play(Gong.START)
        shadowOf(players.single()).invokeCompletionListener()
        gong.play(Gong.MID)
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
        gong.play(Gong.END)
        assertEquals(1, players.size, "loaded once for the sit")
        assertEquals(emptyList(), errors())
    }

    @Test
    fun `a gong that cannot load is logged, and a later gong tries again`() {
        var fail = true
        val gong = gong { mp -> if (fail) throw IOException("no recording") else mp.setDataSource(RECORDING) }
        gong.prepare()
        gong.play(Gong.START)
        val logged = errors()
        assertTrue(logged.any { it.msg.contains("could not be prepared") && it.throwable is IOException }, "logged: ${logged.map { it.msg }}")

        fail = false
        gong.play(Gong.END)
        idle()
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
    }

    @Test
    fun `a player the framework reports an error for is logged and replaced for the next gong`() {
        val gong = gong()
        gong.prepare()
        idle()
        shadowOf(players.single()).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        assertTrue(errors().any { it.msg.contains("what=") })
        gong.play(Gong.END)
        idle()
        assertEquals(2, players.size)
        assertEquals(ShadowMediaPlayer.State.STARTED, ringing)
    }

    @Test
    fun `silencing fades the gong and stops it, and releasing frees the player`() {
        val gong = gong()
        gong.prepare()
        idle()
        gong.play(Gong.START)
        gong.silence()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(AndroidGongPlayer.SILENCE_MILLIS + 50))
        assertEquals(ShadowMediaPlayer.State.PAUSED, ringing)
        gong.release()
        assertEquals(ShadowMediaPlayer.State.END, ringing)
    }

    @Test
    fun `the alarm volume turned down is noticed`() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        assertTrue(AndroidGongPlayer.isMuted(context))
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 3, 0)
        assertEquals(false, AndroidGongPlayer.isMuted(context))
    }

    private companion object {
        const val RECORDING = "gong-test-recording"

        /** `VolumeShaper.Configuration.MAXIMUM_CURVE_POINTS`, which the SDK does not expose. */
        const val FRAMEWORK_MAX_POINTS = 16
    }
}
