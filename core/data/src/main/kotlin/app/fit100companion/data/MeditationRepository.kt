package app.fit100companion.data

import androidx.room.withTransaction
import app.fit100companion.meditation.MeditationStore
import app.fit100companion.meditation.meditationHeartRateOf
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Meditation sits in the app's database, on the phone only. */
class MeditationRepository(private val db: CompanionDatabase) : MeditationStore {
    private val dao = db.meditation()

    override fun sessions(): Flow<List<MeditationSession>> = dao.observeFinished().map { rows -> rows.map { it.toModel() } }

    /** Every finished sit, newest first. */
    suspend fun all(): List<MeditationSession> = dao.finished().map { it.toModel() }

    override suspend fun session(id: String): MeditationSession? = dao.get(id)?.takeIf { it.finished }?.toModel()

    override suspend fun heartRate(id: String): List<HeartRateSample> = dao.heartRate(id).map { HeartRateSample(it.atEpochMillis, it.bpm) }

    override suspend fun begin(session: MeditationSession) {
        dao.insertIfAbsent(session.toEntity(finished = false))
    }

    override suspend fun progress(id: String, atEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long) =
        dao.progress(id, atEpochMillis, mainSeconds, mettaSeconds)

    override suspend fun appendHeartRate(id: String, samples: List<HeartRateSample>) {
        if (samples.isNotEmpty()) dao.insertHeartRate(samples.map { MeditationHeartRateEntity(id, it.atEpochMillis, it.bpm) })
    }

    override suspend fun finish(id: String, endEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long, completed: Boolean): MeditationSession? =
        db.withTransaction {
            if (dao.get(id) == null) return@withTransaction null
            val heart = meditationHeartRateOf(heartRate(id))
            dao.finish(id, endEpochMillis, mainSeconds, mettaSeconds, completed, heart?.averageBpm, heart?.minBpm, heart?.maxBpm, heart?.sampleCount ?: 0)
            session(id)
        }

    override suspend fun rename(id: String, title: String?) = dao.setTitle(id, title)

    override suspend fun delete(id: String) {
        db.withTransaction {
            dao.deleteHeartRate(id)
            dao.delete(id)
        }
    }

    override suspend fun finishInterrupted() {
        db.withTransaction {
            dao.unfinished().forEach { row ->
                finish(row.id, row.endEpochMillis, row.mainSeconds, row.mettaSeconds, completed = false)
            }
        }
    }

    /**
     * Adds a finished sit from a backup, with its heart rate, unless a sit with its id is on the
     * phone; returns whether it was new.
     */
    suspend fun restore(session: MeditationSession, heartRate: List<HeartRateSample>): Boolean = db.withTransaction {
        val added = dao.insertIfAbsent(session.toEntity(finished = true)) != -1L
        if (added) appendHeartRate(session.id, heartRate)
        added
    }
}

private fun MeditationSession.toEntity(finished: Boolean) = MeditationSessionEntity(
    id = id,
    startEpochMillis = startEpochMillis,
    utcOffsetSeconds = utcOffsetSeconds,
    endEpochMillis = endEpochMillis,
    settleSeconds = settleSeconds,
    plannedMainSeconds = plannedMainSeconds,
    plannedMettaSeconds = plannedMettaSeconds,
    mainSeconds = mainSeconds,
    mettaSeconds = mettaSeconds,
    completed = completed,
    finished = finished,
    title = title,
    averageBpm = heartRate?.averageBpm,
    minBpm = heartRate?.minBpm,
    maxBpm = heartRate?.maxBpm,
    heartRateCount = heartRate?.sampleCount ?: 0,
)

private fun MeditationSessionEntity.toModel() = MeditationSession(
    id = id,
    startEpochMillis = startEpochMillis,
    utcOffsetSeconds = utcOffsetSeconds,
    endEpochMillis = endEpochMillis,
    settleSeconds = settleSeconds,
    plannedMainSeconds = plannedMainSeconds,
    plannedMettaSeconds = plannedMettaSeconds,
    mainSeconds = mainSeconds,
    mettaSeconds = mettaSeconds,
    completed = completed,
    title = title,
    heartRate = if (averageBpm != null && minBpm != null && maxBpm != null) MeditationHeartRate(averageBpm, minBpm, maxBpm, heartRateCount) else null,
)
