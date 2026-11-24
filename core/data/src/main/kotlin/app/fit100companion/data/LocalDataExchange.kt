package app.fit100companion.data

import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionArchive
import app.fit100companion.export.backup.BackupHeartRateRecording
import app.fit100companion.export.backup.BackupMeditation
import app.fit100companion.export.backup.BackupSink
import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.TrainingSession
import kotlinx.coroutines.flow.first
import java.time.LocalDate

/**
 * The phone's stored data as exports and backups read it, and where a restored backup goes.
 * Live heart-rate recordings are read and added only through [heartRate]'s own interface.
 */
class LocalDataExchange(
    private val training: TrainingRepository,
    private val meditation: MeditationRepository,
    private val heartRate: HeartRateRecordings,
) : ExportSource, BackupSink {

    override suspend fun sessions(): List<SessionOverview> = training.observeSessions().first()

    override suspend fun session(id: String): TrainingSession? = training.session(id)

    override suspend fun rawRecords(sessionId: String): List<RawWatchRecord> = training.rawRecordsFor(sessionId)

    override suspend fun rawRecordsWithoutSession(): List<RawWatchRecord> = training.unparsedRawRecords()

    override suspend fun dailyActivity(from: LocalDate, to: LocalDate): List<DailyActivity> = training.dailyBetween(from.toString(), to.toString())

    override suspend fun dailyHealth(from: LocalDate, to: LocalDate): List<DailyHealth> = training.healthBetween(from.toString(), to.toString())

    override suspend fun meditations(): List<MeditationSession> = meditation.all()

    override suspend fun meditationHeartRate(id: String): List<HeartRateSample> = meditation.heartRate(id)

    override suspend fun heartRateRecordings(): List<HeartRateRecording> = heartRate.recordings().first()

    override suspend fun heartRateSamples(recordingId: Long): List<HeartRateSample> = heartRate.samples(recordingId)

    override suspend fun session(archive: SessionArchive): Boolean = training.restoreSession(archive.session, archive.rawRecords)

    override suspend fun rawRecordsWithoutSession(records: List<RawWatchRecord>): Int = training.restoreUnlinked(records)

    override suspend fun dailyActivity(day: DailyActivity): Boolean = training.restoreDaily(day)

    override suspend fun dailyHealth(day: DailyHealth): Boolean = training.restoreHealth(day)

    override suspend fun heartRateRecording(recording: BackupHeartRateRecording): Boolean {
        if (heartRate.recordings().first().any { it.summary.startedAtEpochMillis == recording.startedAtEpochMillis }) return false
        val samples = recording.samples.map { it.toSample() }
        val summary = HeartRateSummary.of(recording.startedAtEpochMillis, recording.endedAtEpochMillis, samples) ?: return false
        val id = heartRate.begin(recording.startedAtEpochMillis)
        heartRate.finish(id, summary, samples)
        return true
    }

    override suspend fun meditation(meditation: BackupMeditation): Boolean =
        this.meditation.restore(meditation.session, meditation.heartRate.map { it.toSample() })
}
