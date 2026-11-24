package app.fit100companion.export

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.TrainingSession
import java.time.LocalDate

/** Everything on the phone that an export or a backup reads, as stored, never sample data. */
interface ExportSource {
    /** The trainings: workouts from the watch and sessions imported from files, newest first. */
    suspend fun sessions(): List<SessionOverview>

    suspend fun session(id: String): TrainingSession?

    /** The watch's raw records behind session [sessionId]. */
    suspend fun rawRecords(sessionId: String): List<RawWatchRecord>

    /** Raw watch records that belong to no session: daily records, and records not decoded yet. */
    suspend fun rawRecordsWithoutSession(): List<RawWatchRecord>

    /** Daily activity from [from] to [to] inclusive, oldest first. */
    suspend fun dailyActivity(from: LocalDate, to: LocalDate): List<DailyActivity>

    /** Daily health readings from [from] to [to] inclusive, oldest first. */
    suspend fun dailyHealth(from: LocalDate, to: LocalDate): List<DailyHealth>

    /** Every finished meditation sit, newest first. */
    suspend fun meditations(): List<MeditationSession>

    suspend fun meditationHeartRate(id: String): List<HeartRateSample>

    /** Every finished live heart-rate recording, newest first. */
    suspend fun heartRateRecordings(): List<HeartRateRecording>

    suspend fun heartRateSamples(recordingId: Long): List<HeartRateSample>

    companion object {
        /** Earlier than any day the watch, an import or the phone can hold. */
        val FIRST_DAY: LocalDate = LocalDate.of(1970, 1, 1)

        /** Later than any day the phone can hold. */
        val LAST_DAY: LocalDate = LocalDate.of(2999, 12, 31)
    }
}
