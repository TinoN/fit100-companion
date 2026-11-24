package app.fit100companion.export

import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Human-readable names for sessions and their export files. */
object SessionNaming {
    private val fileStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.ROOT)
    private val titleStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    fun sportLabel(kind: SportKind): String = when (kind) {
        SportKind.OUTDOOR_RUNNING -> "Outdoor run"
        SportKind.TREADMILL -> "Treadmill run"
        SportKind.OUTDOOR_WALKING -> "Outdoor walk"
        SportKind.INDOOR_WALKING -> "Indoor walk"
        SportKind.HIKING -> "Hike"
        SportKind.POOL_SWIMMING -> "Pool swim"
        SportKind.OUTDOOR_CYCLING -> "Outdoor ride"
        SportKind.INDOOR_CYCLING -> "Indoor ride"
        SportKind.FITNESS -> "Fitness"
        SportKind.ROWING_MACHINE -> "Rowing machine"
        SportKind.STRENGTH_TRAINING -> "Strength training"
        SportKind.YOGA -> "Yoga"
        SportKind.PILATES -> "Pilates"
        SportKind.DANCE -> "Dance"
        SportKind.ELLIPTICAL -> "Elliptical"
        SportKind.CROSS_TRAINING -> "Cross training"
        SportKind.HIIT -> "HIIT"
        SportKind.MEDITATION -> "Meditation"
        SportKind.UNKNOWN -> "Workout"
    }

    fun title(session: TrainingSession): String =
        session.title ?: "${sportLabel(session.sport.kind)} ${titleStamp.format(session.startLocal)}"

    fun fileName(session: TrainingSession, format: ExportFormat): String = fileName(session.startLocal, session.sport.kind, format)

    /** The file name of a session that started at [startLocal], such as `fit100-2026-01-31-0712-outdoor-running.fit`. */
    fun fileName(startLocal: LocalDateTime, kind: SportKind, format: ExportFormat): String {
        val sport = kind.name.lowercase(Locale.ROOT).replace('_', '-')
        return "fit100-${fileStamp.format(startLocal)}-$sport.${format.extension}"
    }
}
