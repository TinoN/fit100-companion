package app.fit100companion.insights

import app.fit100companion.model.SessionOverview
import java.time.LocalDate

/** One VO2max estimate the watch gave with a workout, in ml/kg/min. */
data class Vo2MaxPoint(val sessionId: String, val date: LocalDate, val epochSecond: Long, val value: Int)

/**
 * VO2max over time: one point for each workout the watch gave an estimate with, oldest first.
 * Workouts without an estimate are left out; no value is ever estimated or filled in between.
 */
data class Vo2MaxTrend(val points: List<Vo2MaxPoint>) {
    init {
        require(points.isNotEmpty()) { "a trend needs at least one estimate" }
    }

    val latest: Vo2MaxPoint get() = points.last()

    val first: Vo2MaxPoint get() = points.first()

    /** Change from the first to the latest estimate, or null while there is only one. */
    val change: Int? get() = if (points.size < 2) null else latest.value - first.value

    val min: Int get() = points.minOf { it.value }

    val max: Int get() = points.maxOf { it.value }
}

object Vo2MaxTrends {
    /**
     * Estimates a person can have, in ml/kg/min. A value outside is not something the watch can
     * mean, so it is left out rather than corrected.
     */
    val PLAUSIBLE = 10..100

    /** The trend across [sessions], or null when none of them carries an estimate. */
    fun build(sessions: List<SessionOverview>): Vo2MaxTrend? {
        val points = sessions
            .mapNotNull { session ->
                session.vo2Max?.takeIf { it in PLAUSIBLE }?.let {
                    Vo2MaxPoint(session.id, session.startLocal.toLocalDate(), session.startEpochSecond, it)
                }
            }
            .sortedBy { it.epochSecond }
        return if (points.isEmpty()) null else Vo2MaxTrend(points)
    }
}
