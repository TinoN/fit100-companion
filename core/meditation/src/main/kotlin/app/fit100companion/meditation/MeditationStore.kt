package app.fit100companion.meditation

import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.flow.Flow

/**
 * The meditation sits kept on the phone. A sit is kept from its start gong on, noted as it goes,
 * so little is lost if the app stops on its way, and finished with its times and heart rate.
 */
interface MeditationStore {
    /** Every finished sit, newest first. */
    fun sessions(): Flow<List<MeditationSession>>

    suspend fun session(id: String): MeditationSession?

    /** The heart-rate readings kept for sit [id], oldest first. */
    suspend fun heartRate(id: String): List<HeartRateSample>

    /** Keeps a sit that has just begun, as [session] stands at its start gong; it stays out of [sessions] until finished. */
    suspend fun begin(session: MeditationSession)

    /** Notes how far the running sit [id] got at [atEpochMillis], so a sit the app could not finish keeps its time. */
    suspend fun progress(id: String, atEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long)

    suspend fun appendHeartRate(id: String, samples: List<HeartRateSample>)

    /**
     * Finishes sit [id] with its end and the time it ran, and its heart rate summed up from the
     * readings kept for it; returns the finished sit, or null when it was not kept.
     */
    suspend fun finish(id: String, endEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long, completed: Boolean): MeditationSession?

    /** Gives sit [id] the user's [title], or its default name back when [title] is null. */
    suspend fun rename(id: String, title: String?)

    /** Removes sit [id] with its heart-rate readings, finished or not. */
    suspend fun delete(id: String)

    /**
     * Finishes the sits left running when the app stopped, as ended early at the moment they last
     * noted. Every one is kept, as an ended sit is, however short.
     */
    suspend fun finishInterrupted()
}

/** What [samples] come to as a sit's heart rate, or null without any reading. */
fun meditationHeartRateOf(samples: List<HeartRateSample>): MeditationHeartRate? {
    val first = samples.minOfOrNull { it.atEpochMillis } ?: return null
    val last = samples.maxOf { it.atEpochMillis }
    val summary = HeartRateSummary.of(first, last, samples) ?: return null
    return MeditationHeartRate(summary.averageBpm, summary.minBpm, summary.maxBpm, summary.sampleCount)
}
