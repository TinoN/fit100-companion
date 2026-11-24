package app.fit100companion.data

import androidx.room.withTransaction
import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Live heart-rate recordings in the app's database, on the phone only. */
class HeartRateRepository(private val db: CompanionDatabase) : HeartRateRecordings {
    private val dao = db.heartRate()

    override fun recordings(): Flow<List<HeartRateRecording>> = dao.observeFinished().map { rows -> rows.mapNotNull { it.toRecording() } }

    override suspend fun recording(id: Long): HeartRateRecording? = dao.get(id)?.toRecording()

    override suspend fun samples(id: Long): List<HeartRateSample> = dao.samples(id).map { HeartRateSample(it.atEpochMillis, it.bpm) }

    override suspend fun begin(startedAtEpochMillis: Long): Long = dao.insert(HeartRateRecordingEntity(startedAtEpochMillis = startedAtEpochMillis))

    override suspend fun append(id: Long, samples: List<HeartRateSample>) {
        if (samples.isNotEmpty()) dao.insertSamples(samples.map { HeartRateSampleEntity(id, it.atEpochMillis, it.bpm) })
    }

    override suspend fun finish(id: Long, summary: HeartRateSummary, samples: List<HeartRateSample>) {
        db.withTransaction {
            append(id, samples)
            dao.finish(id, summary.endedAtEpochMillis, summary.minBpm, summary.maxBpm, summary.averageBpm, summary.sampleCount)
        }
    }

    override suspend fun delete(id: Long) {
        db.withTransaction {
            dao.deleteSamples(id)
            dao.delete(id)
        }
    }

    override suspend fun finishInterrupted() {
        db.withTransaction {
            dao.unfinished().forEach { row ->
                val samples = samples(row.id)
                val end = samples.maxOfOrNull { it.atEpochMillis } ?: row.startedAtEpochMillis
                val summary = HeartRateSummary.of(row.startedAtEpochMillis, end, samples)
                if (summary == null) delete(row.id) else finish(row.id, summary, emptyList())
            }
        }
    }

    private fun HeartRateRecordingEntity.toRecording(): HeartRateRecording? {
        val summary = HeartRateSummary(
            startedAtEpochMillis = startedAtEpochMillis,
            endedAtEpochMillis = endedAtEpochMillis ?: return null,
            minBpm = minBpm ?: return null,
            maxBpm = maxBpm ?: return null,
            averageBpm = averageBpm ?: return null,
            sampleCount = sampleCount,
        )
        return HeartRateRecording(id, summary)
    }
}
