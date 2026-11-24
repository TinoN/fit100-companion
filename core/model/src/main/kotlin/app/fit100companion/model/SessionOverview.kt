package app.fit100companion.model

import java.time.LocalDateTime
import java.time.ZoneOffset

/** A light row for session lists, the dashboard and the calendar. */
data class SessionOverview(
    val id: String,
    val startEpochSecond: Long,
    val utcOffsetSeconds: Int,
    val sportKind: SportKind,
    val durationSeconds: Long,
    val distanceMeters: Long,
    val calories: Long,
    val avgHeartRate: Int,
    val hasGps: Boolean,
    val title: String?,
    /**
     * The watch's VO2max estimate for this session, or null when the watch gave none (it sends 0
     * then, and imported files carry none). Never estimated by the app.
     */
    val vo2Max: Int? = null,
    /** For a meditation sit ([SportKind.MEDITATION]), how it divided into the main sit and Metta; null for a workout. */
    val meditation: MeditationSplit? = null,
) {
    /** Start in the local time the watch was running on. */
    val startLocal: LocalDateTime
        get() = LocalDateTime.ofEpochSecond(startEpochSecond, 0, ZoneOffset.ofTotalSeconds(utcOffsetSeconds))
}

/** The list row for a session. */
fun TrainingSession.toOverview(): SessionOverview = SessionOverview(
    id = id,
    startEpochSecond = startEpochSecond,
    utcOffsetSeconds = utcOffsetSeconds,
    sportKind = sport.kind,
    durationSeconds = summary.durationSeconds,
    distanceMeters = summary.distanceMeters,
    calories = summary.calories,
    avgHeartRate = summary.heartRate.avg,
    hasGps = hasGpsTrack,
    title = title,
    vo2Max = summary.vo2MaxOrNull,
)

/** The watch's VO2max estimate, or null when it gave none (0). */
val SessionSummary.vo2MaxOrNull: Int?
    get() = vo2Max.takeIf { it > 0 }
