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
import androidx.annotation.RawRes
import app.fit100companion.R

/**
 * Strikes the gong: a bell of 3.5 s in the tone the user chose (see ASSET-LICENSES.md). The
 * recording is played as it is, with its own strike and decay, at a moderate level ([GAIN]).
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
    /** The tone to strike, looked at whenever the gong is got ready or struck. */
    private val tone: () -> GongTone,
    private val newPlayer: () -> MediaPlayer,
    private val load: (MediaPlayer, GongTone) -> Unit,
) : GongPlayer {
    constructor(context: Context, tone: () -> GongTone) : this(context, tone, ::MediaPlayer, { mp, chosen ->
        context.resources.openRawResourceFd(recording(chosen)).use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
    })

    override val ringOutMillis: Long = RECORDING_MILLIS

    private enum class Stage { IDLE, PREPARING, READY }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var stage = Stage.IDLE
    private var shaper: VolumeShaper? = null

    /** The tone [player] holds. */
    private var loaded: GongTone? = null

    /** A gong asked for while the recording was still loading; it sounds as soon as it is ready. */
    private var waiting: Gong? = null
    private val fadeOutDone = Runnable { stopRinging() }

    override fun prepare() {
        val chosen = tone()
        if (player != null) {
            if (loaded == chosen) return
            discard()
        }
        loaded = chosen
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
            load(mp, chosen)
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
        prepare()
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
            val volume = mp.createVolumeShaper(level())
            // Applied before the start, so the very first sample already has this level.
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

        /** The length of the gong sound, 3.5 s. */
        const val RECORDING_MILLIS = 3_500L

        /** The level the gong is played at, as a share of the recording's own. */
        const val GAIN = 0.7f
        const val SILENCE_MILLIS = 1_200L

        /** The volume stream the gong plays on, for the volume keys on the meditation screen. */
        const val STREAM = AudioManager.STREAM_ALARM

        /** The raw resource of [tone]. */
        @RawRes
        fun recording(tone: GongTone): Int = when (tone) {
            GongTone.BRIGHT -> R.raw.gong_bright
            GongTone.DEEP -> R.raw.gong_deep
        }

        /**
         * The level over one strike: [GAIN] throughout, since the recording has its own strike and
         * decay into silence. It is a volume curve so that [silence] can fade on from it.
         */
        fun level(): VolumeShaper.Configuration = VolumeShaper.Configuration.Builder()
            .setDuration(RECORDING_MILLIS)
            .setCurve(floatArrayOf(0f, 1f), floatArrayOf(GAIN, GAIN))
            .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
            .build()

        /** Whether the alarm volume is turned all the way down, so the gong would not be heard. */
        fun isMuted(context: Context): Boolean {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            return audio.getStreamVolume(STREAM) == 0
        }
    }
}
