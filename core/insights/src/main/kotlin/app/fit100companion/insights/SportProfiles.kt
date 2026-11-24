package app.fit100companion.insights

import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind

/** The headline values a session can show on cards and at the top of its analysis. */
enum class KeyMetric {
    DISTANCE,
    DURATION,
    AVG_PACE,
    AVG_SPEED,
    CALORIES,
    AVG_HEART_RATE,

    /** A meditation sit's main part (Vipassana). */
    VIPASSANA,

    /** A meditation sit's Metta part. */
    METTA,
}

/**
 * Which values and curves make sense for each sport.
 *
 * A sport the app cannot name yet ([SportKind.UNKNOWN], for example a watch code not yet seen
 * on a real Fit100 M) hides nothing: every curve the watch recorded is shown, and a session
 * with a distance leads with distance and pace, so a run whose code is still unknown is never
 * reduced to its heart rate.
 */
object SportProfiles {

    /** The three headline values for a sport, most important first. */
    fun keyMetrics(kind: SportKind, distanceMeters: Long = 0): List<KeyMetric> = when {
        kind.isRunLike -> listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.AVG_PACE)
        kind.isCycling -> listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.AVG_SPEED)
        kind == SportKind.POOL_SWIMMING -> listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.CALORIES)
        kind == SportKind.UNKNOWN && distanceMeters > 0 -> listOf(KeyMetric.DISTANCE, KeyMetric.DURATION, KeyMetric.AVG_PACE)
        else -> listOf(KeyMetric.DURATION, KeyMetric.CALORIES, KeyMetric.AVG_HEART_RATE)
    }

    /**
     * The headline values of [session]: as [keyMetrics] for its sport, and for a meditation sit its
     * length, its main sit and Metta when it was planned with Metta, and its heart rate when recorded.
     */
    fun keyMetrics(session: SessionOverview): List<KeyMetric> {
        val split = session.meditation ?: return keyMetrics(session.sportKind, session.distanceMeters)
        return buildList {
            add(KeyMetric.DURATION)
            if (split.mettaSeconds != null) {
                add(KeyMetric.VIPASSANA)
                add(KeyMetric.METTA)
            }
            if (session.avgHeartRate > 0) add(KeyMetric.AVG_HEART_RATE)
        }.take(3)
    }

    /** Whether a pace curve means anything for the sport (on foot, or not known). */
    fun showsPace(kind: SportKind): Boolean = kind.isRunLike || kind == SportKind.UNKNOWN

    /** Whether a step-cadence curve means anything for the sport (on foot, or not known). */
    fun showsCadence(kind: SportKind): Boolean = kind.isRunLike || kind == SportKind.UNKNOWN

    /** Whether a speed curve means anything for the sport. */
    fun showsSpeed(kind: SportKind): Boolean = kind.isRunLike || kind.isCycling || kind == SportKind.UNKNOWN

    /** Whether the sport is measured by distance, so km splits apply. */
    fun usesDistance(kind: SportKind): Boolean = kind.isRunLike || kind.isCycling || kind == SportKind.POOL_SWIMMING

    /** Average pace in seconds per kilometre from total time and distance, or null without distance. */
    fun averagePace(durationSeconds: Long, distanceMeters: Long): Double? =
        if (distanceMeters > 0 && durationSeconds > 0) durationSeconds * 1000.0 / distanceMeters else null

    /** Average speed in m/s from total time and distance, or null without time. */
    fun averageSpeed(durationSeconds: Long, distanceMeters: Long): Double? =
        if (distanceMeters > 0 && durationSeconds > 0) distanceMeters.toDouble() / durationSeconds else null

    /** Formats one headline value of a session. */
    fun format(metric: KeyMetric, session: SessionOverview, formatter: MetricFormatter): Quantity = when (metric) {
        KeyMetric.DISTANCE -> formatter.distance(session.distanceMeters)
        KeyMetric.DURATION -> formatter.duration(session.durationSeconds)
        KeyMetric.AVG_PACE -> formatter.pace(averagePace(session.durationSeconds, session.distanceMeters))
        KeyMetric.AVG_SPEED -> formatter.speed(averageSpeed(session.durationSeconds, session.distanceMeters))
        KeyMetric.CALORIES -> formatter.calories(session.calories)
        KeyMetric.AVG_HEART_RATE -> formatter.heartRate(session.avgHeartRate)
        KeyMetric.VIPASSANA -> session.meditation?.let { formatter.hoursMinutes(it.mainSeconds) } ?: Quantity.Missing
        KeyMetric.METTA -> session.meditation?.mettaSeconds?.let { formatter.hoursMinutes(it) } ?: Quantity.Missing
    }
}
