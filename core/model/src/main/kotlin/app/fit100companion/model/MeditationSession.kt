package app.fit100companion.model

import kotlinx.serialization.Serializable
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * One meditation sit, timed on the phone with the app's meditation timer: the main sit
 * (Vipassana) and, when the user chose it, Metta (loving-kindness) right after it.
 *
 * The sit begins with the start gong, after the short settle moment, which is not part of it.
 * Times are UTC epoch milliseconds plus the UTC offset the phone was running on at the start gong.
 */
@Serializable
data class MeditationSession(
    /** [idFor] the start gong's moment. */
    val id: String,
    /** When the start gong sounded. */
    val startEpochMillis: Long,
    val utcOffsetSeconds: Int,
    /** When the sit ended: at the end gong, or when the user ended it early. */
    val endEpochMillis: Long,
    /** The settle moment before the start gong, in seconds. */
    val settleSeconds: Int,
    /** The main sit (Vipassana) as planned. */
    val plannedMainSeconds: Long,
    /** Metta as planned, or null when the user sat without Metta. */
    val plannedMettaSeconds: Long? = null,
    /** How long the main sit actually ran. */
    val mainSeconds: Long,
    /** How long Metta actually ran; 0 without Metta or when the sit ended before it. */
    val mettaSeconds: Long = 0,
    /** Whether the sit ran to its end gong, rather than being ended early. */
    val completed: Boolean,
    /** User-chosen title; null until the user names the sit. */
    val title: String? = null,
    /** The heart rate the watch sent during the sit, when the user had it recorded and readings arrived. */
    val heartRate: MeditationHeartRate? = null,
) {
    /** The time sat: the main sit plus Metta, without the settle moment. */
    val durationSeconds: Long get() = mainSeconds + mettaSeconds

    /** Whether Metta was part of the plan. */
    val withMetta: Boolean get() = plannedMettaSeconds != null

    /** Start in the local time the phone was running on. */
    val startLocal: LocalDateTime
        get() = LocalDateTime.ofEpochSecond(Math.floorDiv(startEpochMillis, 1000L), 0, ZoneOffset.ofTotalSeconds(utcOffsetSeconds))

    /** The row for activity lists, the dashboard and the calendar. */
    fun toOverview(): SessionOverview = SessionOverview(
        id = id,
        startEpochSecond = Math.floorDiv(startEpochMillis, 1000L),
        utcOffsetSeconds = utcOffsetSeconds,
        sportKind = SportKind.MEDITATION,
        durationSeconds = durationSeconds,
        distanceMeters = 0,
        calories = 0,
        avgHeartRate = heartRate?.averageBpm ?: 0,
        hasGps = false,
        title = title,
        meditation = MeditationSplit(mainSeconds = mainSeconds, mettaSeconds = if (withMetta) mettaSeconds else null),
    )

    companion object {
        const val ID_PREFIX = "meditation-"

        /** The id of the sit whose start gong sounded at [startEpochMillis]. */
        fun idFor(startEpochMillis: Long): String = "$ID_PREFIX$startEpochMillis"

        /** Whether [id] is the id of a meditation sit (see [idFor]), not of a workout. */
        fun isMeditationId(id: String): Boolean = id.startsWith(ID_PREFIX)
    }
}

/** What the heart rate came to during a sit, in bpm. */
@Serializable
data class MeditationHeartRate(
    val averageBpm: Int,
    val minBpm: Int,
    val maxBpm: Int,
    val sampleCount: Int,
)

/** How a sit divided into the main sit (Vipassana) and Metta, for list rows and the calendar. */
data class MeditationSplit(
    val mainSeconds: Long,
    /** Metta's length, or null when the sit was planned without Metta. */
    val mettaSeconds: Long?,
)
