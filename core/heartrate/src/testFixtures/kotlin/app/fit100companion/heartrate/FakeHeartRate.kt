package app.fit100companion.heartrate

import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A watch's Heart Rate Service played by a test: it sends measurements and breaks the link on cue. */
class FakeHeartRateLink : HeartRateLink {
    /** How often a connection was opened. */
    var opens = 0
        private set

    /** Whether a connection is open right now. */
    var connected = false
        private set

    /** Problems the next connections fail with, one each, before they connect. */
    val failNext = ArrayDeque<HeartRateProblem>()

    /** The next connections never come about, as with a watch out of reach. */
    var unreachable = false

    private var current: Channel<HeartRateLinkEvent>? = null

    override fun open(): Flow<HeartRateLinkEvent> = flow {
        opens++
        failNext.removeFirstOrNull()?.let { throw HeartRateLinkException(it) }
        if (unreachable) awaitCancellation()
        val events = Channel<HeartRateLinkEvent>(Channel.UNLIMITED)
        current = events
        connected = true
        try {
            emit(HeartRateLinkEvent.Subscribed)
            for (event in events) emit(event)
        } finally {
            connected = false
            current = null
        }
    }

    /** Sends a measurement in the standard 8-bit form. */
    fun send(bpm: Int) = sendRaw(byteArrayOf(0x00, bpm.toByte()))

    fun sendRaw(value: ByteArray) {
        val events = checkNotNull(current) { "not connected" }
        events.trySend(HeartRateLinkEvent.Measurement(value))
    }

    /** The link breaks off, as when the watch goes out of reach. */
    fun drop() {
        checkNotNull(current) { "not connected" }.close(HeartRateLinkException(HeartRateProblem.LOST))
    }
}

/** Recordings kept in memory, with the same rules as the phone's database. */
class InMemoryHeartRateRecordings : HeartRateRecordings {
    private data class Stored(val startedAt: Long, val summary: HeartRateSummary?, val samples: List<HeartRateSample>)

    private val stored = MutableStateFlow<Map<Long, Stored>>(emptyMap())
    private var nextId = 1L

    override fun recordings(): Flow<List<HeartRateRecording>> = stored.map { all ->
        all.mapNotNull { (id, s) -> s.summary?.let { HeartRateRecording(id, it) } }.sortedByDescending { it.summary.startedAtEpochMillis }
    }

    override suspend fun recording(id: Long): HeartRateRecording? = stored.value[id]?.summary?.let { HeartRateRecording(id, it) }

    override suspend fun samples(id: Long): List<HeartRateSample> = stored.value[id]?.samples?.sortedBy { it.atEpochMillis }.orEmpty()

    override suspend fun begin(startedAtEpochMillis: Long): Long {
        val id = nextId++
        stored.update { it + (id to Stored(startedAtEpochMillis, null, emptyList())) }
        return id
    }

    override suspend fun append(id: Long, samples: List<HeartRateSample>) = change(id) { it.copy(samples = it.samples + samples) }

    override suspend fun finish(id: Long, summary: HeartRateSummary, samples: List<HeartRateSample>) =
        change(id) { it.copy(summary = summary, samples = it.samples + samples) }

    override suspend fun delete(id: Long) {
        stored.update { it - id }
    }

    override suspend fun finishInterrupted() {
        stored.value.filterValues { it.summary == null }.forEach { (id, recording) ->
            val end = recording.samples.maxOfOrNull { it.atEpochMillis } ?: recording.startedAt
            val summary = HeartRateSummary.of(recording.startedAt, end, recording.samples)
            if (summary == null) delete(id) else finish(id, summary, emptyList())
        }
    }

    /** Begun but not finished, as after the app stopped while recording. */
    fun unfinished(): List<Long> = stored.value.filterValues { it.summary == null }.keys.toList()

    private fun change(id: Long, edit: (Stored) -> Stored) {
        stored.update { all -> all[id]?.let { all + (id to edit(it)) } ?: all }
    }
}
