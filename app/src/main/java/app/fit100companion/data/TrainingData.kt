package app.fit100companion.data

import app.fit100companion.meditation.MeditationStore
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.toOverview
import app.fit100companion.sample.SampleData
import app.fit100companion.sample.SampleDataSet
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

/** Where the screens read training data from. */
interface TrainingSource {
    fun sessions(): Flow<List<SessionOverview>>

    suspend fun session(id: String): TrainingSession?

    suspend fun rawRecords(sessionId: String): List<RawWatchRecord>

    fun daily(from: LocalDate, to: LocalDate): Flow<List<DailyActivity>>

    fun health(from: LocalDate, to: LocalDate): Flow<List<DailyHealth>>

    /** Gives the session the user's [title], or its default title back when [title] is null. */
    suspend fun rename(sessionId: String, title: String?)

    /** Deletes the session together with the raw watch records it was decoded from. */
    suspend fun delete(sessionId: String)
}

/** Data synced from the watch, from the local database. */
class WatchTrainingSource(private val repository: TrainingRepository) : TrainingSource {
    override fun sessions() = repository.observeSessions()

    override suspend fun session(id: String) = repository.session(id)

    override suspend fun rawRecords(sessionId: String) = repository.rawRecordsFor(sessionId)

    override fun daily(from: LocalDate, to: LocalDate) = repository.observeDaily(from.toString(), to.toString())

    override fun health(from: LocalDate, to: LocalDate) = repository.observeHealth(from.toString(), to.toString())

    override suspend fun rename(sessionId: String, title: String?) = repository.rename(sessionId, title)

    override suspend fun delete(sessionId: String) = repository.delete(sessionId)
}

/**
 * Invented sample data, held in memory only. It is never written to the database, so it can
 * never be mistaken for, or mixed with, data from the watch.
 */
class SampleTrainingSource(private val clock: Clock) : TrainingSource {
    private var cached: Pair<LocalDate, SampleDataSet>? = null

    @Synchronized
    private fun data(): SampleDataSet {
        val now = LocalDateTime.now(clock)
        cached?.let { (day, set) -> if (day == now.toLocalDate()) return set }
        return SampleData.generate(now, clock.zone).also { cached = now.toLocalDate() to it }
    }

    override fun sessions(): Flow<List<SessionOverview>> = flowOf(data().sessions.map { it.toOverview() })

    override suspend fun session(id: String) = data().session(id)

    override suspend fun rawRecords(sessionId: String): List<RawWatchRecord> = emptyList()

    override fun daily(from: LocalDate, to: LocalDate) = flowOf(data().dailyBetween(from, to))

    override fun health(from: LocalDate, to: LocalDate) = flowOf(data().healthBetween(from, to))

    override suspend fun rename(sessionId: String, title: String?) = throw UnsupportedOperationException("sample sessions are never stored")

    override suspend fun delete(sessionId: String) = throw UnsupportedOperationException("sample sessions are never stored")
}

/**
 * Switches between the watch's data and sample data, following the sample-mode setting. The
 * user's meditation sits ([meditations]) are listed with the workouts, never among sample data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrainingData(
    private val settings: AppSettings,
    private val watch: TrainingSource,
    private val sample: TrainingSource,
    private val meditations: MeditationStore? = null,
) {
    val isSample: Flow<Boolean> get() = settings.sampleMode

    private fun <T> follow(block: (TrainingSource) -> Flow<T>): Flow<T> =
        settings.sampleMode.flatMapLatest { block(if (it) sample else watch) }

    /** The workouts, and the meditation sits with them, newest first. */
    fun sessions(): Flow<List<SessionOverview>> = follow { source ->
        val sits = meditations
        if (source === sample || sits == null) {
            source.sessions()
        } else {
            combine(source.sessions(), sits.sessions()) { workouts, meditated ->
                (workouts + meditated.map { it.toOverview() }).sortedByDescending { it.startEpochSecond }
            }
        }
    }

    /**
     * How many workouts from the watch sample data hides: the watch's sessions on the phone while
     * sample data is shown, otherwise 0.
     */
    val hiddenWatchSessions: Flow<Int>
        get() = settings.sampleMode.flatMapLatest { sample -> if (sample) watch.sessions().map { it.size } else flowOf(0) }

    /** Turns sample data off, so every screen shows the watch's own data again. */
    fun showWatchData() = settings.setSampleMode(false)

    fun daily(from: LocalDate, to: LocalDate): Flow<List<DailyActivity>> = follow { it.daily(from, to) }

    fun health(from: LocalDate, to: LocalDate): Flow<List<DailyHealth>> = follow { it.health(from, to) }

    /** A session by id; sample ids always resolve to sample data, all others to the watch's. */
    suspend fun session(id: String): TrainingSession? = sourceFor(id).session(id)

    suspend fun rawRecords(id: String): List<RawWatchRecord> = sourceFor(id).rawRecords(id)

    /** Whether the user can rename or delete the session: every session of theirs, never a sample one. */
    fun canEdit(id: String): Boolean = !SampleData.isSample(id)

    /**
     * Names the session [title], trimmed; a blank title gives it its default title back.
     * Only for sessions the user [canEdit].
     */
    suspend fun rename(id: String, title: String?) {
        require(canEdit(id)) { "sample session $id cannot be renamed" }
        val sits = meditations
        if (sits != null && MeditationSession.isMeditationId(id)) sits.rename(id, normalizedTitle(title)) else watch.rename(id, normalizedTitle(title))
    }

    /** Deletes the session and the raw records behind it. Only for sessions the user [canEdit]. */
    suspend fun delete(id: String) {
        require(canEdit(id)) { "sample session $id cannot be deleted" }
        val sits = meditations
        if (sits != null && MeditationSession.isMeditationId(id)) sits.delete(id) else watch.delete(id)
    }

    private fun sourceFor(id: String) = if (SampleData.isSample(id)) sample else watch

    companion object {
        /** The longest title a session can have; longer ones are cut. */
        const val MAX_TITLE_LENGTH = 80

        /** The title as stored: trimmed, at most [MAX_TITLE_LENGTH] characters, null when blank. */
        fun normalizedTitle(title: String?): String? = title?.trim()?.take(MAX_TITLE_LENGTH)?.trim()?.takeIf { it.isNotEmpty() }
    }
}
