package app.fit100companion.heartrate

import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.flow.Flow
import java.io.IOException

/**
 * A connection of its own to the watch's standard Heart Rate Service, apart from any sync.
 *
 * [open] is cold: collecting it connects, switches on the Heart Rate Measurement's
 * notifications, emits [HeartRateLinkEvent.Subscribed] and then every measurement as it
 * arrives. Ending the collection switches the notifications off again and disconnects. It fails
 * with a [HeartRateLinkException] when the watch cannot be reached or the link is lost.
 */
fun interface HeartRateLink {
    fun open(): Flow<HeartRateLinkEvent>
}

sealed interface HeartRateLinkEvent {
    /** Connected, and the watch's measurements are switched on. */
    data object Subscribed : HeartRateLinkEvent

    /** One Heart Rate Measurement exactly as received; see [HeartRateMeasurement.decode]. */
    class Measurement(val value: ByteArray) : HeartRateLinkEvent
}

/** Why the live heart rate could not be read. */
enum class HeartRateProblem(
    /** Worth a few automatic attempts more; otherwise the user has to act first. */
    val transient: Boolean,
) {
    /** No watch is paired. */
    NO_WATCH(transient = false),

    /** The app may not use Bluetooth ("Nearby devices" on Android 12 and newer). */
    NO_PERMISSION(transient = false),
    BLUETOOTH_OFF(transient = false),

    /** No connection came about: the watch is out of reach, asleep, or busy with another phone. */
    NOT_REACHED(transient = true),

    /** The connection broke off after it worked. */
    LOST(transient = true),

    /** Connected, but the watch offers no heart rate to listen to. */
    NO_HEART_RATE(transient = false),
}

class HeartRateLinkException(val problem: HeartRateProblem, message: String? = null) : IOException(message ?: problem.name)

/**
 * The live heart-rate recordings kept on the phone. A recording is begun, filled with readings
 * as they arrive, so little is lost if the app stops on its way, and finished with its summary.
 */
interface HeartRateRecordings {
    /** Every finished recording, newest first. */
    fun recordings(): Flow<List<HeartRateRecording>>

    suspend fun recording(id: Long): HeartRateRecording?

    /** The readings of recording [id], oldest first. */
    suspend fun samples(id: Long): List<HeartRateSample>

    /** Starts a recording and returns its id; it stays out of [recordings] until it is finished. */
    suspend fun begin(startedAtEpochMillis: Long): Long

    suspend fun append(id: Long, samples: List<HeartRateSample>)

    /** Adds the last [samples] and stores [summary]; finishing again replaces the summary. */
    suspend fun finish(id: Long, summary: HeartRateSummary, samples: List<HeartRateSample>)

    /** Removes recording [id] with all its readings. */
    suspend fun delete(id: Long)

    /**
     * Finishes the recordings left open when the app stopped while recording, from the readings
     * they kept, ending at their last reading; one that kept none is removed.
     */
    suspend fun finishInterrupted()
}
