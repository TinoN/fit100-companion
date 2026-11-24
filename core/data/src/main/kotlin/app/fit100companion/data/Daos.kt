package app.fit100companion.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Upsert
    suspend fun upsert(session: SessionEntity)

    /** Returns the new row id, or -1 when a session with the same id is already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(session: SessionEntity): Long

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun get(id: String): SessionEntity?

    @Query("SELECT * FROM sessions ORDER BY start_epoch_second DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT id FROM sessions")
    suspend fun ids(): List<String>

    @Query("SELECT * FROM sessions WHERE start_epoch_second >= :fromEpochSecond AND start_epoch_second < :toEpochSecond ORDER BY start_epoch_second")
    suspend fun between(fromEpochSecond: Long, toEpochSecond: Long): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE sport_kind = :sportKind")
    suspend fun ofSportKind(sportKind: String): List<SessionEntity>

    @Query("UPDATE sessions SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String?): Int

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: String): Int
}

@Dao
interface RawRecordDao {
    /** Returns the new row id, or -1 when the same bytes are already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(record: RawRecordEntity): Long

    @Query("UPDATE raw_records SET session_id = :sessionId WHERE sha256 = :sha256")
    suspend fun linkToSession(sha256: String, sessionId: String)

    /** Links the record with [sha256] to [sessionId] only while it belongs to no session. */
    @Query("UPDATE raw_records SET session_id = :sessionId WHERE sha256 = :sha256 AND session_id IS NULL")
    suspend fun linkIfUnlinked(sha256: String, sessionId: String)

    @Query("SELECT * FROM raw_records WHERE session_id = :sessionId ORDER BY received_at_epoch_millis, id")
    suspend fun forSession(sessionId: String): List<RawRecordEntity>

    @Query("SELECT * FROM raw_records WHERE session_id IS NULL ORDER BY received_at_epoch_millis, id")
    suspend fun unlinked(): List<RawRecordEntity>

    @Query("SELECT * FROM raw_records WHERE kind IN (:kinds) ORDER BY received_at_epoch_millis, id")
    suspend fun ofKinds(kinds: List<String>): List<RawRecordEntity>

    /** Gives the record with [sha256] the kind [to] while it is of kind [from]; returns the rows changed. */
    @Query("UPDATE raw_records SET kind = :to WHERE sha256 = :sha256 AND kind = :from")
    suspend fun changeKind(sha256: String, from: String, to: String): Int

    @Query("SELECT * FROM raw_records ORDER BY received_at_epoch_millis, id")
    suspend fun all(): List<RawRecordEntity>

    @Query("DELETE FROM raw_records WHERE session_id = :sessionId")
    suspend fun deleteForSession(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM raw_records")
    suspend fun count(): Int
}

@Dao
interface DailyActivityDao {
    @Upsert
    suspend fun upsert(day: DailyActivityEntity)

    /** Returns the new row id, or -1 when the day is already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(day: DailyActivityEntity): Long

    @Query("SELECT * FROM daily_activity WHERE date = :date")
    suspend fun get(date: String): DailyActivityEntity?

    @Query("SELECT * FROM daily_activity WHERE date >= :fromDate AND date <= :toDate ORDER BY date")
    suspend fun range(fromDate: String, toDate: String): List<DailyActivityEntity>

    @Query("SELECT * FROM daily_activity WHERE date >= :fromDate AND date <= :toDate ORDER BY date")
    fun observeRange(fromDate: String, toDate: String): Flow<List<DailyActivityEntity>>
}

@Dao
interface DailyHealthDao {
    @Upsert
    suspend fun upsert(day: DailyHealthEntity)

    @Query("SELECT * FROM daily_health WHERE date = :date")
    suspend fun get(date: String): DailyHealthEntity?

    @Query("SELECT * FROM daily_health WHERE date >= :fromDate AND date <= :toDate ORDER BY date")
    fun observeRange(fromDate: String, toDate: String): Flow<List<DailyHealthEntity>>

    @Query("SELECT * FROM daily_health WHERE date >= :fromDate AND date <= :toDate ORDER BY date")
    suspend fun range(fromDate: String, toDate: String): List<DailyHealthEntity>
}

@Dao
interface HeartRateDao {
    @Insert
    suspend fun insert(recording: HeartRateRecordingEntity): Long

    /** A reading at a moment already stored for the recording is kept once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSamples(samples: List<HeartRateSampleEntity>)

    @Query(
        "UPDATE heart_rate_recordings SET ended_at_epoch_millis = :endedAt, min_bpm = :minBpm, max_bpm = :maxBpm, " +
            "average_bpm = :averageBpm, sample_count = :sampleCount WHERE id = :id",
    )
    suspend fun finish(id: Long, endedAt: Long, minBpm: Int, maxBpm: Int, averageBpm: Int, sampleCount: Int)

    @Query("SELECT * FROM heart_rate_recordings WHERE ended_at_epoch_millis IS NOT NULL ORDER BY started_at_epoch_millis DESC, id DESC")
    fun observeFinished(): Flow<List<HeartRateRecordingEntity>>

    @Query("SELECT * FROM heart_rate_recordings WHERE id = :id")
    suspend fun get(id: Long): HeartRateRecordingEntity?

    @Query("SELECT * FROM heart_rate_recordings WHERE ended_at_epoch_millis IS NULL")
    suspend fun unfinished(): List<HeartRateRecordingEntity>

    @Query("SELECT * FROM heart_rate_samples WHERE recording_id = :id ORDER BY at_epoch_millis")
    suspend fun samples(id: Long): List<HeartRateSampleEntity>

    @Query("DELETE FROM heart_rate_samples WHERE recording_id = :id")
    suspend fun deleteSamples(id: Long)

    @Query("DELETE FROM heart_rate_recordings WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface MeditationDao {
    /** Returns the new row id, or -1 when a sit with the same id is already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(sit: MeditationSessionEntity): Long

    @Query("SELECT * FROM meditation_sessions WHERE finished = 1 ORDER BY start_epoch_millis DESC")
    fun observeFinished(): Flow<List<MeditationSessionEntity>>

    @Query("SELECT * FROM meditation_sessions WHERE finished = 1 ORDER BY start_epoch_millis DESC")
    suspend fun finished(): List<MeditationSessionEntity>

    @Query("SELECT * FROM meditation_sessions WHERE id = :id")
    suspend fun get(id: String): MeditationSessionEntity?

    @Query("SELECT * FROM meditation_sessions WHERE finished = 0")
    suspend fun unfinished(): List<MeditationSessionEntity>

    @Query(
        "UPDATE meditation_sessions SET end_epoch_millis = :endEpochMillis, main_seconds = :mainSeconds, metta_seconds = :mettaSeconds " +
            "WHERE id = :id AND finished = 0",
    )
    suspend fun progress(id: String, endEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long)

    @Query(
        "UPDATE meditation_sessions SET end_epoch_millis = :endEpochMillis, main_seconds = :mainSeconds, metta_seconds = :mettaSeconds, " +
            "completed = :completed, finished = 1, average_bpm = :averageBpm, min_bpm = :minBpm, max_bpm = :maxBpm, " +
            "heart_rate_count = :heartRateCount WHERE id = :id",
    )
    suspend fun finish(
        id: String,
        endEpochMillis: Long,
        mainSeconds: Long,
        mettaSeconds: Long,
        completed: Boolean,
        averageBpm: Int?,
        minBpm: Int?,
        maxBpm: Int?,
        heartRateCount: Int,
    )

    @Query("UPDATE meditation_sessions SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String?)

    @Query("DELETE FROM meditation_sessions WHERE id = :id")
    suspend fun delete(id: String)

    /** A reading at a moment already stored for the sit is kept once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHeartRate(samples: List<MeditationHeartRateEntity>)

    @Query("SELECT * FROM meditation_heart_rate WHERE meditation_id = :id ORDER BY at_epoch_millis")
    suspend fun heartRate(id: String): List<MeditationHeartRateEntity>

    @Query("DELETE FROM meditation_heart_rate WHERE meditation_id = :id")
    suspend fun deleteHeartRate(id: String)
}
