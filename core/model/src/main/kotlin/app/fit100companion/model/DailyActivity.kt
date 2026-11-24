package app.fit100companion.model

import kotlinx.serialization.Serializable

/** Activity totals for one calendar day as counted by the watch, decoded from its steps record. */
@Serializable
data class DailyActivity(
    /** Local calendar date, ISO-8601 (yyyy-MM-dd). */
    val date: String,
    val steps: Long,
    /**
     * Active kcal as the watch's own display counts them: what movement burned, without the
     * resting share the watch also reports, so zero on a day without movement. The [items] count
     * theirs the same way.
     */
    val calories: Long,
    val distanceMeters: Long,
    val activeSeconds: Long,
    /** Spacing of [items] in minutes. */
    val itemIntervalMinutes: Int,
    val items: List<MinuteActivity> = emptyList(),
)

/**
 * True when this copy of a day holds at least what [stored] holds: at least as many items and no
 * total smaller. The watch's count of a day only grows, so the copy served once the day is over
 * covers every snapshot taken during it, and a shorter or older copy never replaces a better one.
 */
fun DailyActivity.covers(stored: DailyActivity): Boolean =
    items.size >= stored.items.size && steps >= stored.steps && calories >= stored.calories &&
        distanceMeters >= stored.distanceMeters && activeSeconds >= stored.activeSeconds
