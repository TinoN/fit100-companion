package app.fit100companion.insights

import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.SportKind
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A session overview starting at [start] (local time on the watch), for the calendar and trend tests. */
internal fun overview(
    id: String,
    start: String,
    sport: SportKind = SportKind.OUTDOOR_RUNNING,
    minutes: Long = 30,
    km: Double = 5.0,
    vo2Max: Int? = null,
    offsetSeconds: Int = 3600,
) = SessionOverview(
    id = id,
    startEpochSecond = LocalDateTime.parse(start).toEpochSecond(ZoneOffset.ofTotalSeconds(offsetSeconds)),
    utcOffsetSeconds = offsetSeconds,
    sportKind = sport,
    durationSeconds = minutes * 60,
    distanceMeters = (km * 1000).toLong(),
    calories = 300,
    avgHeartRate = 140,
    hasGps = true,
    title = null,
    vo2Max = vo2Max,
)

/** A night with [asleep] minutes of sleep. */
internal fun night(asleep: Int) = SleepSummary(1380, 420, deepMinutes = 60, lightMinutes = asleep - 150, remMinutes = 90, awakeMinutes = 15)
