package app.fit100companion.heartrate

import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Where the live heart rate stands. */
sealed interface LiveStatus {
    /** The live screen is not shown, so the app holds no connection for it. */
    data object Idle : LiveStatus

    /** A watch sync is running; the live connection waits until it has ended, so the sync runs exactly as without it. */
    data object WaitingForSync : LiveStatus
    data object Connecting : LiveStatus

    /** Connected and listening; no reading yet. */
    data object Listening : LiveStatus

    /** Readings arrive. */
    data object Live : LiveStatus

    /** Connected, but no reading for a while: the watch's heart rate broadcast is most likely off. */
    data object NoSignal : LiveStatus

    /** The watch sends measurements but measures nothing, as when it is not worn. */
    data object NoContact : LiveStatus

    /** The watch was not reached or the link broke off; trying again on its own. */
    data object Reconnecting : LiveStatus

    /** Given up; the user can try again, after acting on [problem] where it asks for that. */
    data class Failed(val problem: HeartRateProblem) : LiveStatus
}

/** A recording in progress: since when, and what it holds so far. */
data class LiveRecording(
    val startedAtEpochMillis: Long,
    val elapsedMillis: Long,
    /** Null until the first reading. */
    val soFar: HeartRateSummary?,
)

/** How the last recording ended. */
sealed interface RecordingResult {
    data class Saved(val summary: HeartRateSummary) : RecordingResult

    /** Stopped before any reading arrived, so there was nothing to keep. */
    data object Empty : RecordingResult

    /** The phone could not store it; the summary is all that is left. */
    data class NotSaved(val summary: HeartRateSummary) : RecordingResult
}

data class LiveHeartRateState(
    val status: LiveStatus = LiveStatus.Idle,
    /** The current reading; null whenever none is arriving. */
    val bpm: Int? = null,
    /** The readings of the last [LiveHeartRateTiming.trendWindow], oldest first. */
    val trend: List<HeartRateSample> = emptyList(),
    /** The moment this state describes: the latest reading's, or when the status last changed. */
    val atEpochMillis: Long? = null,
    val recording: LiveRecording? = null,
    val lastResult: RecordingResult? = null,
) {
    /** A recording can start while readings arrive. */
    val canRecord: Boolean get() = recording == null && status == LiveStatus.Live
}

data class LiveHeartRateTiming(
    /** How long connecting and switching on the measurements may take. */
    val connectTimeout: Duration = 15.seconds,
    /** The watch sends about once a second; this long without a reading means none is coming. */
    val quietWindow: Duration = 8.seconds,
    val retryPause: Duration = 2.seconds,
    /** Connection attempts in a row before giving up; an attempt that heard the watch starts the count again. */
    val attempts: Int = 3,
    val trendWindow: Duration = 2.minutes,
    /** Readings kept in memory before they are written to the phone's storage. */
    val flushBatch: Int = 10,
)

/**
 * The live heart rate of the paired watch, read from its standard Heart Rate Service over a
 * connection of its own, and recorded on request.
 *
 * It connects only while the live screen is shown ([setShown]) and no watch sync is running
 * ([syncRunning]); a sync that starts closes the live connection at once, and the live
 * connection opens again when the sync has ended. So a sync never shares the watch with it.
 *
 * A recording keeps every reading with the time it arrived, written to [recordings] in small
 * batches as it goes; stopping it, or leaving the screen, saves it with its summary.
 *
 * Call it from [scope]'s thread. Writes run in order on [persistScope], which outlives the
 * screen, so a recording stopped by leaving the screen is still saved.
 */
class LiveHeartRateMonitor(
    private val link: HeartRateLink,
    private val recordings: HeartRateRecordings,
    syncRunning: Flow<Boolean>,
    private val scope: CoroutineScope,
    persistScope: CoroutineScope,
    private val now: () -> Long,
    private val timing: LiveHeartRateTiming = LiveHeartRateTiming(),
) {
    private val mutable = MutableStateFlow(LiveHeartRateState())
    val state: StateFlow<LiveHeartRateState> = mutable.asStateFlow()

    private val shown = MutableStateFlow(false)
    private val retries = MutableStateFlow(0)
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var active: ActiveRecording? = null
    private var ticker: Job? = null

    init {
        // A recording the app could not finish last time is finished first, from what it kept.
        write { recordings.finishInterrupted() }
        persistScope.launch {
            for (write in writes) {
                try {
                    write()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // A failed write leaves the recording as far as it got.
                }
            }
        }
        scope.launch {
            combine(shown, syncRunning.distinctUntilChanged(), retries) { isShown, syncing, _ -> isShown to syncing }
                .collectLatest { (isShown, syncing) ->
                    when {
                        !isShown -> show(LiveStatus.Idle)
                        syncing -> show(LiveStatus.WaitingForSync)
                        else -> connect()
                    }
                }
        }
    }

    /** The live screen is shown or left; leaving it ends a running recording, which is saved. */
    fun setShown(isShown: Boolean) {
        if (!isShown) stopRecording()
        shown.value = isShown
    }

    /** Tries again after the monitor gave up. */
    fun retry() {
        if (mutable.value.status is LiveStatus.Failed) retries.update { it + 1 }
    }

    fun startRecording() {
        if (active != null || !shown.value) return
        val recording = ActiveRecording(now())
        active = recording
        write { recording.id = recordings.begin(recording.startedAt) }
        ticker = scope.launch {
            while (true) {
                delay(1.seconds)
                mutable.update { it.copy(recording = recording.snapshot(now())) }
            }
        }
        mutable.update { it.copy(recording = recording.snapshot(recording.startedAt), lastResult = null) }
    }

    /** Ends the running recording and saves it with its summary; one without any reading is dropped. */
    fun stopRecording() {
        val recording = active ?: return
        active = null
        ticker?.cancel()
        ticker = null
        val endedAt = now()
        val summary = HeartRateSummary.of(recording.startedAt, endedAt, recording.samples)
        val rest = recording.samples.drop(recording.flushed)
        mutable.update { it.copy(recording = null, lastResult = summary?.let(RecordingResult::Saved) ?: RecordingResult.Empty) }
        write {
            val id = recording.id
            try {
                when {
                    id == null -> summary?.let(::notSaved)
                    summary == null -> recordings.delete(id)
                    else -> recordings.finish(id, summary, rest)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                summary?.let(::notSaved)
            }
        }
    }

    /** The screen is gone for good: saves a running recording and lets the pending writes finish. */
    fun close() {
        setShown(false)
        writes.close()
    }

    private suspend fun connect() {
        var failures = 0
        while (true) {
            show(if (failures == 0) LiveStatus.Connecting else LiveStatus.Reconnecting)
            var heard = false
            val problem = try {
                listen { heard = true }
                HeartRateProblem.LOST
            } catch (e: HeartRateLinkException) {
                e.problem
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                HeartRateProblem.NOT_REACHED
            }
            failures = if (heard) 1 else failures + 1
            if (!problem.transient || failures >= timing.attempts) {
                show(LiveStatus.Failed(problem))
                return
            }
            show(LiveStatus.Reconnecting)
            delay(timing.retryPause)
        }
    }

    /** One connection, until it ends; [onHeard] is called on every measurement from the watch. */
    private suspend fun listen(onHeard: () -> Unit) = coroutineScope {
        val connecting = launch {
            delay(timing.connectTimeout)
            throw HeartRateLinkException(HeartRateProblem.NOT_REACHED, "no connection within ${timing.connectTimeout}")
        }
        var quiet: Job? = null
        fun expectMore() {
            quiet?.cancel()
            quiet = launch {
                delay(timing.quietWindow)
                show(LiveStatus.NoSignal)
            }
        }
        link.open().collect { event ->
            connecting.cancel()
            when (event) {
                HeartRateLinkEvent.Subscribed -> {
                    show(LiveStatus.Listening)
                    expectMore()
                }
                is HeartRateLinkEvent.Measurement -> {
                    val measurement = HeartRateMeasurement.decode(event.value) ?: return@collect
                    onHeard()
                    expectMore()
                    if (measurement.isReading) accept(measurement.bpm) else show(LiveStatus.NoContact)
                }
            }
        }
        connecting.cancel()
        quiet?.cancel()
    }

    private fun accept(bpm: Int) {
        val sample = HeartRateSample(now(), bpm)
        val recording = active
        if (recording != null) {
            recording.samples += sample
            if (recording.samples.size - recording.flushed >= timing.flushBatch) flush(recording)
        }
        mutable.update {
            it.copy(
                status = LiveStatus.Live,
                bpm = bpm,
                trend = (it.trend + sample).since(sample.atEpochMillis),
                atEpochMillis = sample.atEpochMillis,
                recording = recording?.snapshot(sample.atEpochMillis) ?: it.recording,
            )
        }
    }

    /** Shows [status] without a current reading. */
    private fun show(status: LiveStatus) {
        val at = now()
        mutable.update { it.copy(status = status, bpm = null, trend = it.trend.since(at), atEpochMillis = at) }
    }

    private fun List<HeartRateSample>.since(end: Long): List<HeartRateSample> {
        val start = end - timing.trendWindow.inWholeMilliseconds
        return filter { it.atEpochMillis >= start }
    }

    private fun flush(recording: ActiveRecording) {
        val batch = recording.samples.subList(recording.flushed, recording.samples.size).toList()
        recording.flushed = recording.samples.size
        write { recording.id?.let { recordings.append(it, batch) } }
    }

    private fun notSaved(summary: HeartRateSummary) {
        mutable.update { if (it.lastResult == RecordingResult.Saved(summary)) it.copy(lastResult = RecordingResult.NotSaved(summary)) else it }
    }

    private fun write(block: suspend () -> Unit) {
        writes.trySend(block)
    }

    private class ActiveRecording(val startedAt: Long) {
        val samples = mutableListOf<HeartRateSample>()

        /** How many of [samples] are written already. */
        var flushed = 0

        /** Set once the recording is begun in storage; read by the later writes, which run after it. */
        @Volatile var id: Long? = null

        fun snapshot(at: Long) = LiveRecording(startedAt, (at - startedAt).coerceAtLeast(0), HeartRateSummary.of(startedAt, at, samples))
    }
}
