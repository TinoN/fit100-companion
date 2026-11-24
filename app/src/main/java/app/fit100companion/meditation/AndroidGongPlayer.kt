package app.fit100companion.meditation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.VolumeShaper
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import app.fit100companion.R

/**
 * Strikes the gong: a short, clean singing-bowl tone of 2.8 s, synthesized by `tools/make_gong.py`
 * (see ASSET-LICENSES.md), played at a moderate level with a brief fade-in and a fade-out over its
 * last part ([GongEnvelope]).
 *
 * It plays as an alarm sound, so it rings at the phone's alarm volume also when the phone is set
 * to silent or vibrate, and gets through Do Not Disturb, which lets alarms through. The volume keys
 * on the meditation screen set that volume. While it rings, it keeps the processor awake.
 *
 * The recording is loaded once per sit, at [prepare], by the media framework off the main thread,
 * and the same player strikes every gong of the sit. A gong that cannot sound is logged under
 * [TAG] and never stops the sit.
 *
 * Call it from the main thread.
 */
class AndroidGongPlayer internal constructor(
    private val context: Context,
    private val newPlayer: () -> MediaPlayer,
    private val load: (MediaPlayer) -> Unit,
) : GongPlayer {
    constructor(context: Context) : this(context, ::MediaPlayer, { mp ->
        context.resources.openRawResourceFd(R.raw.gong).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
    })

    override val ringOutMillis: Long = RECORDING_MILLIS

    private enum class Stage { IDLE, PREPARING, READY }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var stage = Stage.IDLE
    private var shaper: VolumeShaper? = null

    /** A gong asked for while the recording was still loading; it sounds as soon as it is ready. */
    private var waiting: Gong? = null
    private val fadeOutDone = Runnable { stopRinging() }

    override fun prepare() {
        if (player != null) return
        val mp = newPlayer()
        player = mp
        stage = Stage.PREPARING
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            mp.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            load(mp)
            mp.setOnPreparedListener {
                stage = Stage.READY
                waiting?.let { gong ->
                    waiting = null
                    strike(it, gong)
                }
            }
            mp.setOnCompletionListener { closeShaper() }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "the gong player failed (what=$what, extra=$extra)")
                discard()
                true
            }
            // Loads on the framework's own thread; the main thread is not held up.
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.e(TAG, "the gong could not be prepared", e)
            discard()
        }
    }

    override fun play(gong: Gong) {
        // A player lost to an error is made again, so a later gong still gets its chance.
        if (player == null) prepare()
        val mp = player ?: return
        when (stage) {
            Stage.READY -> strike(mp, gong)
            Stage.PREPARING -> waiting = gong
            Stage.IDLE -> Unit
        }
    }

    private fun strike(mp: MediaPlayer, gong: Gong) {
        try {
            handler.removeCallbacks(fadeOutDone)
            closeShaper()
            val duration = mp.duration.toLong().takeIf { it > 0 } ?: RECORDING_MILLIS
            val curve = fadeCurve(duration)
            val volume = mp.createVolumeShaper(curve)
            // Applied before the start, so the very first sample already follows the curve.
            volume.apply(VolumeShaper.Operation.PLAY)
            shaper = volume
            if (mp.isPlaying) mp.seekTo(0)
            mp.start()
        } catch (e: Exception) {
            // A gong that cannot sound must not stop the sit; the timer goes on, and the cause is on record.
            Log.e(TAG, "the $gong gong could not sound", e)
            discard()
        }
    }

    override fun silence() {
        val volume = shaper ?: return
        try {
            volume.replace(
                VolumeShaper.Configuration.Builder()
                    .setDuration(SILENCE_MILLIS)
                    .setCurve(floatArrayOf(0f, 1f), floatArrayOf(1f, 0f))
                    .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_CUBIC)
                    .build(),
                VolumeShaper.Operation.PLAY,
                // From the volume the gong has now, without a jump.
                true,
            )
        } catch (e: IllegalStateException) {
            Log.w(TAG, "the gong could not be faded out", e)
            stopRinging()
            return
        }
        handler.removeCallbacks(fadeOutDone)
        handler.postDelayed(fadeOutDone, SILENCE_MILLIS)
    }

    override fun release() = discard()

    /** Stops a gong that rings, keeping the loaded recording for the next one. */
    private fun stopRinging() {
        closeShaper()
        val mp = player ?: return
        try {
            if (mp.isPlaying) mp.pause()
            mp.seekTo(0)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "the gong could not be stopped", e)
            discard()
        }
    }

    private fun closeShaper() {
        shaper?.close()
        shaper = null
    }

    private fun discard() {
        handler.removeCallbacks(fadeOutDone)
        waiting = null
        closeShaper()
        player?.release()
        player = null
        stage = Stage.IDLE
    }

    companion object {
        /** The tag of the log lines about the gong. */
        const val TAG = "Fit100Gong"

        /** The length of the gong sound, 2.8 s. */
        const val RECORDING_MILLIS = 2_800L
        const val SILENCE_MILLIS = 1_200L

        /** The volume stream the gong plays on, for the volume keys on the meditation screen. */
        const val STREAM = AudioManager.STREAM_ALARM

        /** The gong's fade in and out as Android's volume curve; at most [VolumeShaper.Configuration.MAXIMUM_CURVE_POINTS] points. */
        fun fadeCurve(durationMillis: Long): VolumeShaper.Configuration {
            val points = GongEnvelope(durationMillis = durationMillis).points()
            return VolumeShaper.Configuration.Builder()
                .setDuration(durationMillis)
                .setCurve(points.map { it.first }.toFloatArray(), points.map { it.second }.toFloatArray())
                .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
                .build()
        }

        /** Whether the alarm volume is turned all the way down, so the gong would not be heard. */
        fun isMuted(context: Context): Boolean {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            return audio.getStreamVolume(STREAM) == 0
        }
    }
}
