package app.fit100companion.sample

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.TrainingSession
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Invented demonstration data, so every screen can be explored without a watch.
 *
 * Sample data is never written to the app's database and never mixed with synced data: the
 * app shows it from memory, clearly labelled, only while sample mode is on. Every session id
 * starts with [ID_PREFIX]. The values are realistic but made up, and the same calendar day
 * always produces the same values.
 */
object SampleData {
    const val ID_PREFIX = "sample-"

    /** How many days back the daily data reaches. */
    const val HISTORY_DAYS = 42

    fun isSample(sessionId: String): Boolean = sessionId.startsWith(ID_PREFIX)

    /**
     * Builds the sample data set as it would look at [now] in [zone]. Sessions planned for later
     * today are left out, and today's daily totals only count the part of the day already passed.
     */
    fun generate(now: LocalDateTime, zone: ZoneId): SampleDataSet {
        val today = now.toLocalDate()
        val sessions = SamplePlan.entries
            .map { it to today.minusDays(it.daysAgo.toLong()).atTime(it.hour, it.minute) }
            .filter { (_, start) -> !start.isAfter(now) }
            .map { (entry, start) -> SampleSessionFactory.create(entry, start, zone) }
            .sortedByDescending { it.startEpochSecond }
        val days = (HISTORY_DAYS - 1 downTo 0).map { today.minusDays(it.toLong()) }
        val daily = days.map { SampleDaily.activity(it, if (it == today) now.toLocalTime() else null, sessions) }
        val health = days.map { SampleDaily.health(it, isToday = it == today, sessions = sessions) }
        return SampleDataSet(sessions, daily, health)
    }
}

/** Everything sample mode shows. */
data class SampleDataSet(
    val sessions: List<TrainingSession>,
    val daily: List<DailyActivity>,
    val health: List<DailyHealth>,
) {
    fun session(id: String): TrainingSession? = sessions.firstOrNull { it.id == id }

    fun dailyBetween(from: LocalDate, to: LocalDate): List<DailyActivity> =
        daily.filter { LocalDate.parse(it.date) in from..to }

    fun healthBetween(from: LocalDate, to: LocalDate): List<DailyHealth> =
        health.filter { LocalDate.parse(it.date) in from..to }
}
