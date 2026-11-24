package app.fit100companion.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Health readings for one calendar day, as the Fit100 M measures them.
 *
 * The watch provides heart rate, sleep, stress and SpO2. Each block is null when the watch
 * recorded nothing of that kind on the day. The watch provides no respiratory rate and no
 * body-energy score, so neither exists here.
 *
 * Each block comes from its own record of the watch, so a day is filled block by block, and a
 * block is replaced only by a copy of it that holds at least as much ([mergedOnto]).
 */
@Serializable
data class DailyHealth(
    /** Local calendar date, ISO-8601 (yyyy-MM-dd). */
    val date: String,
    /** The night that ended on the morning of [date]. */
    val sleep: SleepSummary? = null,
    val heartRate: DailyHeartRate? = null,
    val stress: DailyStress? = null,
    val spo2: DailySpo2? = null,
)

/**
 * This copy of a day laid onto [stored], the copy the phone holds: each block of this copy
 * replaces the stored block only when it covers it (holds at least as much), and a block this copy
 * lacks stays as stored. So a partial snapshot taken during the day is replaced by the watch's
 * final copy of that day, and an older or shorter copy never replaces a better one.
 */
fun DailyHealth.mergedOnto(stored: DailyHealth?): DailyHealth {
    if (stored == null) return this
    require(stored.date == date) { "the copy of $date cannot be laid onto ${stored.date}" }
    return DailyHealth(
        date = date,
        sleep = pick(sleep, stored.sleep, SleepSummary::covers),
        heartRate = pick(heartRate, stored.heartRate, DailyHeartRate::covers),
        stress = pick(stress, stored.stress, DailyStress::covers),
        spo2 = pick(spo2, stored.spo2, DailySpo2::covers),
    )
}

private inline fun <T : Any> pick(copy: T?, stored: T?, covers: (T, T) -> Boolean): T? = when {
    copy == null -> stored
    stored == null || covers(copy, stored) -> copy
    else -> stored
}

/** One night of sleep, with the time in each stage in minutes. */
@Serializable
data class SleepSummary(
    /** Local time the user fell asleep, minutes after midnight of the previous day (may exceed 1440). */
    val fallAsleepMinuteOfDay: Int,
    /** Local time the user woke up, minutes after midnight of [DailyHealth.date]. */
    val wakeUpMinuteOfDay: Int,
    val deepMinutes: Int,
    val lightMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
    /** The night's stages in the order the watch recorded them; empty for a night kept without them. */
    val stages: List<SleepStage> = emptyList(),
    /** The watch's own sleep score (0 to 100); null when it gave none or the night was stored before it was read. */
    val score: Int? = null,
    /** How often the watch counted the user awake during the night; null for a night stored before it was read. */
    val wakeCount: Int? = null,
    /** The watch's average heart rate while asleep, in bpm; null when it gave none. */
    val averageHeartRate: Int? = null,
) {
    /** Time actually asleep: every stage except awake. */
    val asleepMinutes: Int get() = deepMinutes + lightMinutes + remMinutes

    /** The whole night, from falling asleep to waking, awake time included. */
    val totalMinutes: Int get() = asleepMinutes + awakeMinutes

    /**
     * True when this copy of a night holds at least what [stored] holds: at least as many stages
     * and no shorter night. A copy that does may replace [stored]; one that does not never does.
     */
    fun covers(stored: SleepSummary): Boolean = stages.size >= stored.stages.size && totalMinutes >= stored.totalMinutes
}

/** One stretch of a night in one sleep stage. */
@Serializable
data class SleepStage(val kind: SleepStageKind, val minutes: Int)

/** The watch's sleep stages; [OTHER] is a stage code the watch's own app knows no name for either. */
@Serializable
enum class SleepStageKind { AWAKE, LIGHT, DEEP, REM, OTHER }

/** One reading of a day's series: the local time of day it was taken, in seconds after midnight, and its value. */
@Serializable
data class TimedReading(
    @SerialName("s") val secondOfDay: Int,
    @SerialName("v") val value: Int,
)

/** The minutes of a day the watch counted in one heart-rate zone, with the zone's lower bound. */
@Serializable
data class HeartRateZoneMinutes(val lowerBoundBpm: Int, val minutes: Int)

/**
 * One entry of the heart-rate head's second block, which the watch declares apart from its readings:
 * the local time of day, a kind code whose meaning is not known yet, and the heart rate.
 */
@Serializable
data class HeartRateMark(val minuteOfDay: Int, val kind: Int, val bpm: Int)

/** Heart rate over one day in bpm. */
@Serializable
data class DailyHeartRate(
    /**
     * The watch's own resting heart rate of the day, as its heart-rate screen shows it; null when
     * the watch gave none (it was not worn enough to tell).
     */
    val restingBpm: Int?,
    val minBpm: Int,
    val maxBpm: Int,
    /** The readings of the day the values come from; 0 for a day stored before they were counted. */
    val readings: Int = 0,
    /** The minutes in each of the watch's five heart-rate zones, lowest first; empty when not known. */
    val zoneMinutes: List<HeartRateZoneMinutes> = emptyList(),
    /** The day's readings with their times, in order; empty for a day stored before they were kept. */
    val samples: List<TimedReading> = emptyList(),
    /** The second block of the watch's heart-rate record, never seen filled so far. */
    val marks: List<HeartRateMark> = emptyList(),
) {
    /** True when this copy of a day holds at least what [stored] holds: as many readings and a range at least as wide. */
    fun covers(stored: DailyHeartRate): Boolean = readings >= stored.readings && minBpm <= stored.minBpm && maxBpm >= stored.maxBpm
}

/** Stress over one day on the watch's 0 to 100 scale. */
@Serializable
data class DailyStress(
    val average: Int,
    val min: Int,
    val max: Int,
    /** The readings of the day the values come from; 0 for a day stored before they were counted. */
    val readings: Int = 0,
    /** The day's readings with their times, in order; empty for a day stored before they were kept. */
    val samples: List<TimedReading> = emptyList(),
) {
    /** True when this copy of a day holds at least what [stored] holds: as many readings and a range at least as wide. */
    fun covers(stored: DailyStress): Boolean = readings >= stored.readings && min <= stored.min && max >= stored.max
}

/** Blood-oxygen saturation in percent. */
@Serializable
data class DailySpo2(
    val latestPercent: Int,
    val minPercent: Int,
    val maxPercent: Int,
    /** The readings of the day the values come from; 0 for a day stored before they were counted. */
    val readings: Int = 0,
    /** The day's readings with their times, in order; empty for a day stored before they were kept. */
    val samples: List<TimedReading> = emptyList(),
) {
    /** True when this copy of a day holds at least what [stored] holds: as many readings and a range at least as wide. */
    fun covers(stored: DailySpo2): Boolean = readings >= stored.readings && minPercent <= stored.minPercent && maxPercent >= stored.maxPercent
}
