package app.fit100companion.meditation

import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.heartrate.LiveHeartRateMonitor
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** What the user chose for a sit besides its plan. */
data class SitOptions(
    /** Record the watch's live heart rate during the sit. */
    val recordHeartRate: Boolean = false,
    /** Silence the phone's interruptions (Do Not Disturb) during the sit, where the phone lets the app. */
    val quiet: Boolean = true,
)

/** How a sit ended. */
sealed interface SitResult {
    /** Kept on the phone. */
    data class Saved(val session: MeditationSession) : SitResult

    /** The phone could not keep it; [session] is what it came to. */
    data class NotSaved(val session: MeditationSession) : SitResult
}

/** Where the meditation timer stands. */
sealed interface SitState {
    /** No sit: the user sets up the next one. */
    data object Idle : SitState

    data class Running(
        val plan: MeditationPlan,
        val options: SitOptions,
        val position: SitPosition,
        /** The watch's live heart rate, while the user has it recorded; null otherwise. */
        val heartRate: LiveHeartRateState? = null,
        /** Whether the phone's interruptions are silenced. */
        val quiet: Boolean = false,
        /**
         * When the current phase ends, on the timer's own clock ([MeditationSits]'s `elapsedMillis`),
         * so the screen can draw the ring between two ticks; null where there is no such clock.
         */
        val phaseEndsAtMillis: Long? = null,
        /** How long the sit has run since its start gong, in whole seconds; 0 in the settle moment. */
        val ranSeconds: Long = 0,
    ) : SitState {
        /** Whether ending now may discard the sit: it began, and has run less than [MeditationSits.DISCARDABLE_UNDER_SECONDS]. */
        val discardable: Boolean
            get() = position.phase != SitPhase.SETTLING && ranSeconds < MeditationSits.DISCARDABLE_UNDER_SECONDS
    }

    /** The last sit has ended; shown until the user dismisses it or starts the next. */
    data class Finished(val result: SitResult) : SitState
}

/** Opens the watch's live heart rate for a sit, writing what it records into [recordings]. */
fun interface SitHeartRateSource {
    fun monitor(recordings: HeartRateRecordings, scope: CoroutineScope, persistScope: CoroutineScope): LiveHeartRateMonitor
}

/**
 * The meditation timer: runs one sit at a time from Start to its end gong.
 *
 * Every gong is due at a fixed moment after Start, measured on [elapsedMillis], a clock that keeps
 * running while the phone sleeps, so the timer neither drifts nor waits for the screen. The app
 * keeps the processor awake while a sit runs ([keepRunning] starts its foreground service, which
 * follows [active]), and the timer looks at the clock again after every wait, so a gong that
 * could not sound on the dot sounds at once, never twice.
 *
 * The sit is kept from its start gong on ([MeditationStore.begin]), noted every
 * [NOTE_EVERY_MILLIS], and finished at the end gong, or when the user ends it, with the time the
 * main sit and Metta actually ran, marked ended early in the latter case. Only a sit that ran less
 * than [DISCARDABLE_UNDER_SECONDS] may be discarded, and only when the user says so ([stop]); one
 * ended in the settle moment never began, so nothing is kept.
 *
 * With [SitOptions.recordHeartRate], the sit opens the watch's live heart rate through
 * [heartRate] at Start, so it is connected by the start gong, and records it from the start
 * gong to the end, into the sit itself.
 *
 * Call it from [scope]'s thread; [scope] must run one thing at a time, such as the main thread.
 */
class MeditationSits(
    private val store: MeditationStore,
    private val gongs: GongPlayer,
    private val quiet: QuietMode,
    private val heartRate: SitHeartRateSource?,
    private val scope: CoroutineScope,
    /** Milliseconds on a clock that never jumps and keeps counting while the phone sleeps. */
    private val elapsedMillis: () -> Long,
    /** The wall clock, for when the sit took place. */
    private val wallMillis: () -> Long,
    private val zone: () -> ZoneId,
    /** Called when a sit starts, so the app keeps running while it does. */
    private val keepRunning: () -> Unit = {},
    /** Called with each sit that was kept. */
    private val onSaved: (MeditationSession) -> Unit = {},
) {
    private val mutable = MutableStateFlow<SitState>(SitState.Idle)
    val state: StateFlow<SitState> = mutable.asStateFlow()

    private val busy = MutableStateFlow(false)

    /** True from Start until the sit has ended and its last gong has rung out. */
    val active: StateFlow<Boolean> = busy.asStateFlow()

    private var current: Sit? = null

    /** Starts a sit, unless one is still running or its last gong still rings. */
    fun start(plan: MeditationPlan, options: SitOptions) {
        if (busy.value) return
        val sit = Sit(plan, options, startedAt = elapsedMillis())
        current = sit
        busy.value = true
        keepRunning()
        gongs.prepare()
        sit.hush = if (options.quiet) quiet.hush() else null
        if (options.recordHeartRate && heartRate != null) openHeartRate(sit, heartRate)
        publish(sit, 0)
        sit.job = scope.launch { run(sit) }
    }

    /**
     * Ends the running sit now: in the settle moment nothing began; later it is kept with the time
     * it ran, as ended early. With [discard], a sit that ran less than [DISCARDABLE_UNDER_SECONDS]
     * is dropped instead; a longer one is kept whatever the user chose.
     */
    fun stop(discard: Boolean = false) {
        // Once the end gong has sounded the sit is over; it only rings out.
        val sit = current ?: return
        if (mutable.value !is SitState.Running) return
        sit.discarding = discard
        sit.job?.cancel()
    }

    /** Back to setting up the next sit after one has ended. */
    fun dismiss() {
        if (mutable.value is SitState.Finished) mutable.value = SitState.Idle
    }

    private suspend fun run(sit: Sit) {
        var completed = false
        try {
            for (cue in sit.plan.gongs) {
                waitFor(sit, cue.atMillis)
                ring(sit, cue.gong)
            }
            completed = true
        } finally {
            // Exactly once, however the sit ended, and not to be cut short itself.
            withContext(NonCancellable) { end(sit, completed) }
        }
    }

    /** Waits until [target] after Start, showing the time left every second and noting the sit now and then. */
    private suspend fun waitFor(sit: Sit, target: Long) {
        while (true) {
            val at = sit.elapsed()
            if (at >= target) return
            val position = publish(sit, at) ?: return
            if (sit.began && at - sit.notedAt >= NOTE_EVERY_MILLIS) note(sit, at)
            // Wake when the shown second changes, or at the target, whichever is sooner.
            val toNextSecond = (position.phaseRemainingMillis - 1) % 1_000 + 1
            delay(minOf(target - at, toNextSecond))
        }
    }

    private suspend fun ring(sit: Sit, gong: Gong) {
        gongs.play(gong)
        sit.lastGongAt = sit.elapsed()
        when (gong) {
            Gong.START -> {
                sit.beganAtWall = wallMillis()
                sit.began = true
                sit.notedAt = sit.elapsed()
                sit.stored = try {
                    store.begin(sit.session(sit.elapsed(), completed = false))
                    true
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    false
                }
                sit.monitor?.startRecording()
            }
            Gong.MID -> note(sit, sit.elapsed())
            Gong.END -> Unit
        }
        publish(sit, sit.elapsed())
    }

    private suspend fun note(sit: Sit, at: Long) {
        sit.notedAt = at
        if (!sit.stored) return
        val (main, metta) = sit.plan.satAt(at)
        try {
            store.progress(sit.id, sit.wallAt(at), main, metta)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // The next note, or the end, tries again.
        }
    }

    /** The sit has ended, at its end gong or because the user ended it. */
    private suspend fun end(sit: Sit, completed: Boolean) {
        val at = sit.elapsed()
        if (!completed) gongs.silence()
        closeHeartRate(sit)
        val result = if (sit.began) keep(sit, at, completed) else null
        mutable.value = result?.let { SitState.Finished(it) } ?: SitState.Idle
        if (result is SitResult.Saved) onSaved(result.session)
        // The phone stays quiet, and awake, until the last gong has rung out.
        val ringing = if (completed) gongs.ringOutMillis - (sit.elapsed() - sit.lastGongAt) else 0
        if (ringing > 0) delay(ringing)
        gongs.release()
        sit.hush?.restore()
        current = null
        busy.value = false
    }

    private suspend fun keep(sit: Sit, at: Long, completed: Boolean): SitResult? {
        val ran = sit.session(at, completed)
        return try {
            if (sit.discarding && !completed && ran.durationSeconds < DISCARDABLE_UNDER_SECONDS) {
                // The user's own choice; if the phone cannot remove it now, the sit stays noted
                // and is kept at the next start, the safe side for a person's data.
                if (sit.stored) store.delete(sit.id)
                null
            } else {
                if (!sit.stored) store.begin(ran.copy(completed = false))
                val saved = store.finish(sit.id, ran.endEpochMillis, ran.mainSeconds, ran.mettaSeconds, completed)
                if (saved == null) SitResult.NotSaved(ran) else SitResult.Saved(saved)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            SitResult.NotSaved(ran)
        }
    }

    private fun openHeartRate(sit: Sit, source: SitHeartRateSource) {
        // The monitor's own work ends with the sit; its writes are let finish first.
        val listening = SupervisorJob(scope.coroutineContext[Job])
        val writes = SupervisorJob(scope.coroutineContext[Job])
        val monitor = source.monitor(
            SitRecordings(store, sit),
            CoroutineScope(scope.coroutineContext + listening),
            CoroutineScope(scope.coroutineContext + writes),
        )
        sit.monitor = monitor
        sit.listening = listening
        sit.writes = writes
        monitor.setShown(true)
        sit.following = scope.launch {
            monitor.state.collect { hr ->
                val shown = mutable.value
                if (current === sit && shown is SitState.Running) mutable.value = shown.copy(heartRate = hr)
            }
        }
    }

    /** Ends the heart-rate recording and waits until all its readings are written. */
    private suspend fun closeHeartRate(sit: Sit) {
        val monitor = sit.monitor ?: return
        sit.following?.cancel()
        monitor.stopRecording()
        monitor.close()
        sit.writes?.let {
            it.complete()
            it.join()
        }
        sit.listening?.cancel()
    }

    private fun publish(sit: Sit, at: Long): SitPosition? {
        val position = sit.plan.positionAt(at) ?: return null
        mutable.value = SitState.Running(
            sit.plan,
            sit.options,
            position,
            sit.monitor?.state?.value,
            quiet = sit.hush != null,
            phaseEndsAtMillis = sit.startedAt + at + position.phaseRemainingMillis,
            ranSeconds = sit.plan.satAt(at).let { (main, metta) -> main + metta },
        )
        return position
    }

    private inner class Sit(val plan: MeditationPlan, val options: SitOptions, val startedAt: Long) {
        var job: Job? = null
        var hush: Hush? = null
        var monitor: LiveHeartRateMonitor? = null
        var listening: Job? = null
        var writes: CompletableJob? = null
        var following: Job? = null

        /** Whether the start gong has sounded. */
        var began = false

        /** Whether the user asked to discard the sit when ending it. */
        var discarding = false

        /** Whether the sit is kept in the store, from its start gong. */
        var stored = false
        var beganAtWall = 0L
        var notedAt = 0L
        var lastGongAt = Long.MIN_VALUE / 2

        val id: String get() = MeditationSession.idFor(beganAtWall)

        fun elapsed(): Long = elapsedMillis() - startedAt

        /** The wall-clock time [at] after Start, counted from the start gong, so a clock change mid-sit does not stretch it. */
        fun wallAt(at: Long): Long = beganAtWall + (at - plan.settleMillis).coerceAtLeast(0)

        fun session(at: Long, completed: Boolean): MeditationSession {
            val (main, metta) = plan.satAt(at)
            return MeditationSession(
                id = id,
                startEpochMillis = beganAtWall,
                utcOffsetSeconds = zone().rules.getOffset(Instant.ofEpochMilli(beganAtWall)).totalSeconds,
                endEpochMillis = wallAt(at),
                settleSeconds = plan.settleSeconds,
                plannedMainSeconds = plan.mainMinutes * 60L,
                plannedMettaSeconds = plan.mettaMinutes?.let { it * 60L },
                mainSeconds = main,
                mettaSeconds = metta,
                completed = completed,
            )
        }
    }

    /**
     * Where the live heart-rate monitor writes what it records during a sit: into the sit itself,
     * not among the live heart-rate recordings.
     */
    private class SitRecordings(private val store: MeditationStore, private val sit: Sit) : HeartRateRecordings {
        override fun recordings(): Flow<List<HeartRateRecording>> = flowOf(emptyList())

        override suspend fun recording(id: Long): HeartRateRecording? = null

        override suspend fun samples(id: Long): List<HeartRateSample> = emptyList()

        override suspend fun begin(startedAtEpochMillis: Long): Long = 1L

        override suspend fun append(id: Long, samples: List<HeartRateSample>) {
            if (sit.stored && samples.isNotEmpty()) store.appendHeartRate(sit.id, samples)
        }

        override suspend fun finish(id: Long, summary: HeartRateSummary, samples: List<HeartRateSample>) = append(id, samples)

        /** A recording without any reading leaves nothing to remove. */
        override suspend fun delete(id: Long) = Unit

        /** The store finishes interrupted sits, readings included, on its own. */
        override suspend fun finishInterrupted() = Unit
    }

    companion object {
        /** A sit that ran less than this after its start gong may be discarded when the user ends it; a longer one is always kept. */
        const val DISCARDABLE_UNDER_SECONDS = 60L

        /** How often a running sit is noted in the store, so one the app could not finish still keeps most of its time. */
        const val NOTE_EVERY_MILLIS = 15_000L
    }
}
