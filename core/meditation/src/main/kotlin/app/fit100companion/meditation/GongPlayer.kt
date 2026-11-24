package app.fit100companion.meditation

/** Sounds the gongs of a sit. */
interface GongPlayer {
    /** How long a gong rings, from its strike until it is silent. */
    val ringOutMillis: Long

    /**
     * Gets the gong ready, once at the start of a sit and without waiting for it, so the first
     * strike does not have to load the recording. Calling it again while ready does nothing.
     */
    fun prepare() {}

    /** Frees what [prepare] got ready, once the sit and its last gong are over. */
    fun release() {}

    /** Strikes [gong]; returns at once, and the gong rings out on its own. */
    fun play(gong: Gong)

    /** Lets a gong that still rings fade away quickly, as when the user ends the sit early. */
    fun silence()
}

/** Silences the phone's interruptions for a sit, where the phone lets the app do so. */
fun interface QuietMode {
    /** Silences interruptions and returns how to bring them back; null when the phone does not let the app. */
    fun hush(): Hush?
}

/** Interruptions silenced for a sit, and how to bring them back as they were. */
fun interface Hush {
    fun restore()
}

/**
 * The volume over one strike of the gong sound: a brief fade-in, the sound's own decay at a
 * moderate [gain], and a fade-out to silence over its last part, so a gong neither starts nor
 * ends abruptly.
 */
data class GongEnvelope(
    /** The recording's length. */
    val durationMillis: Long,
    val fadeInMillis: Long = 20,
    val fadeOutMillis: Long = 600,
    /** The loudest the gong is played, as a share of the recording's own level. */
    val gain: Float = 0.7f,
) {
    init {
        require(durationMillis > 0) { "duration must be positive" }
        require(fadeInMillis >= 0 && fadeOutMillis >= 0) { "fades cannot be negative" }
        require(gain in 0f..1f) { "gain must be in 0..1, was $gain" }
    }

    /** The volume [atMillis] after the strike, from 0 to [gain]; fades shorten when the recording is short. */
    fun volumeAt(atMillis: Long): Float {
        if (atMillis <= 0 || atMillis >= durationMillis) return 0f
        val fadeIn = fadeInMillis.coerceAtMost(durationMillis / 2)
        val fadeOut = fadeOutMillis.coerceAtMost(durationMillis - fadeIn)
        val rising = if (fadeIn == 0L) 1f else (atMillis.toFloat() / fadeIn).coerceAtMost(1f)
        val falling = if (fadeOut == 0L) 1f else ((durationMillis - atMillis).toFloat() / fadeOut).coerceAtMost(1f)
        // Smoothstep, so each fade starts and ends softly rather than in a straight line.
        return gain * smooth(rising) * smooth(falling)
    }

    /**
     * The envelope as points (share of the duration, volume), for a player that interpolates
     * linearly between them: at most [MAX_CURVE_POINTS], from 0 to 1 in time and from silence to
     * silence in volume, with each fade sampled in [steps] steps (fewer when the points would
     * exceed the limit).
     */
    fun points(steps: Int = MAX_CURVE_POINTS / 2 - 1): List<Pair<Float, Float>> {
        val n = steps.coerceIn(1, MAX_CURVE_POINTS / 2 - 1)
        val fadeIn = fadeInMillis.coerceAtMost(durationMillis / 2)
        val fadeOut = fadeOutMillis.coerceAtMost(durationMillis - fadeIn)
        val times = buildSet {
            (0..n).forEach { add(fadeIn * it / n) }
            (0..n).forEach { add(durationMillis - fadeOut + fadeOut * it / n) }
        }.sorted()
        return times.map { t -> t.toFloat() / durationMillis to (if (t == 0L || t == durationMillis) 0f else volumeAt(t)) }
    }

    private fun smooth(x: Float): Float = x * x * (3 - 2 * x)

    companion object {
        /** The most points Android's `VolumeShaper.Configuration` takes for a curve; a longer one is refused outright. */
        const val MAX_CURVE_POINTS = 16
    }
}
