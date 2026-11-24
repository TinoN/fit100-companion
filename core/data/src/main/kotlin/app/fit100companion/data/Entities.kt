package app.fit100companion.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A parsed session. Summary columns serve lists and the calendar; [json] holds the complete,
 * lossless session model.
 */
@Entity(tableName = "sessions", indices = [Index("start_epoch_second")])
data class SessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "start_epoch_second") val startEpochSecond: Long,
    @ColumnInfo(name = "utc_offset_seconds") val utcOffsetSeconds: Int,
    @ColumnInfo(name = "sport_kind") val sportKind: String,
    @ColumnInfo(name = "sport_code") val sportCode: Int,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Long,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Long,
    val calories: Long,
    @ColumnInfo(name = "avg_heart_rate") val avgHeartRate: Int,
    @ColumnInfo(name = "has_gps") val hasGps: Boolean,
    val title: String?,
    @ColumnInfo(name = "model_version") val modelVersion: Int,
    val json: String,
    /** The watch's VO2max estimate, null when it gave none; serves the VO2max trend (since version 3). */
    @ColumnInfo(name = "vo2_max") val vo2Max: Int? = null,
)

/** Bytes exactly as received from the watch, stored once (deduplicated by hash). */
@Entity(
    tableName = "raw_records",
    indices = [Index(value = ["sha256"], unique = true), Index("session_id"), Index("kind")],
)
data class RawRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    @ColumnInfo(name = "received_at_epoch_millis") val receivedAtEpochMillis: Long,
    val sha256: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val bytes: ByteArray,
    /** The session parsed from this record; null while it is unparsed or unparseable. */
    @ColumnInfo(name = "session_id") val sessionId: String?,
) {
    override fun equals(other: Any?): Boolean =
        other is RawRecordEntity && id == other.id && kind == other.kind && sha256 == other.sha256 &&
            receivedAtEpochMillis == other.receivedAtEpochMillis && sessionId == other.sessionId && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = sha256.hashCode()
}

/** Daily activity totals for one local calendar day. */
@Entity(tableName = "daily_activity")
data class DailyActivityEntity(
    @PrimaryKey val date: String,
    val steps: Long,
    val calories: Long,
    @ColumnInfo(name = "distance_meters") val distanceMeters: Long,
    @ColumnInfo(name = "active_seconds") val activeSeconds: Long,
    val json: String,
)

/** Health readings (sleep, heart rate, stress, SpO2) for one local calendar day; [json] holds the full model. */
@Entity(tableName = "daily_health")
data class DailyHealthEntity(
    @PrimaryKey val date: String,
    val json: String,
)

/**
 * A live heart-rate recording (since version 5). The summary columns are null while it is being
 * recorded and filled when it is finished.
 */
@Entity(tableName = "heart_rate_recordings", indices = [Index("started_at_epoch_millis")])
data class HeartRateRecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "started_at_epoch_millis") val startedAtEpochMillis: Long,
    @ColumnInfo(name = "ended_at_epoch_millis") val endedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "min_bpm") val minBpm: Int? = null,
    @ColumnInfo(name = "max_bpm") val maxBpm: Int? = null,
    @ColumnInfo(name = "average_bpm") val averageBpm: Int? = null,
    @ColumnInfo(name = "sample_count") val sampleCount: Int = 0,
)

/** One reading of a live heart-rate recording, at the phone's time it arrived (since version 5). */
@Entity(
    tableName = "heart_rate_samples",
    primaryKeys = ["recording_id", "at_epoch_millis"],
    foreignKeys = [
        ForeignKey(
            entity = HeartRateRecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recording_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class HeartRateSampleEntity(
    @ColumnInfo(name = "recording_id") val recordingId: Long,
    @ColumnInfo(name = "at_epoch_millis") val atEpochMillis: Long,
    val bpm: Int,
)

/**
 * A meditation sit timed on the phone (since version 6). It is kept from its start gong on, with
 * [finished] false while it runs; [endEpochMillis], [mainSeconds] and [mettaSeconds] then say how
 * far it got when last noted, so a sit the app could not finish keeps its time.
 */
@Entity(tableName = "meditation_sessions", indices = [Index("start_epoch_millis")])
data class MeditationSessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "start_epoch_millis") val startEpochMillis: Long,
    @ColumnInfo(name = "utc_offset_seconds") val utcOffsetSeconds: Int,
    @ColumnInfo(name = "end_epoch_millis") val endEpochMillis: Long,
    @ColumnInfo(name = "settle_seconds") val settleSeconds: Int,
    @ColumnInfo(name = "planned_main_seconds") val plannedMainSeconds: Long,
    /** Null when the sit was planned without Metta. */
    @ColumnInfo(name = "planned_metta_seconds") val plannedMettaSeconds: Long?,
    @ColumnInfo(name = "main_seconds") val mainSeconds: Long,
    @ColumnInfo(name = "metta_seconds") val mettaSeconds: Long,
    val completed: Boolean,
    val finished: Boolean,
    val title: String?,
    /** The heart rate during the sit; null without readings. */
    @ColumnInfo(name = "average_bpm") val averageBpm: Int? = null,
    @ColumnInfo(name = "min_bpm") val minBpm: Int? = null,
    @ColumnInfo(name = "max_bpm") val maxBpm: Int? = null,
    @ColumnInfo(name = "heart_rate_count") val heartRateCount: Int = 0,
)

/** One heart-rate reading during a meditation sit, at the phone's time it arrived (since version 6). */
@Entity(
    tableName = "meditation_heart_rate",
    primaryKeys = ["meditation_id", "at_epoch_millis"],
    foreignKeys = [
        ForeignKey(
            entity = MeditationSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["meditation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MeditationHeartRateEntity(
    @ColumnInfo(name = "meditation_id") val meditationId: String,
    @ColumnInfo(name = "at_epoch_millis") val atEpochMillis: Long,
    val bpm: Int,
)
