package app.fit100companion.meditation

/** The tones the gong can have: the same bell, as recorded and an octave lower. */
enum class GongTone { BRIGHT, DEEP }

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
