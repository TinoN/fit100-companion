package app.fit100companion.insights

import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ActivityFilterTest {
    private val today = LocalDate.of(2015, 11, 15)

    private fun session(date: String, sport: SportKind, hour: Int = 8, km: Long = 5, offset: Int = 3600) = SessionOverview(
        id = "s-$date-$sport",
        startEpochSecond = LocalDateTime.parse("${date}T%02d:00".format(hour)).toEpochSecond(ZoneOffset.ofTotalSeconds(offset)),
        utcOffsetSeconds = offset,
        sportKind = sport,
        durationSeconds = 1800,
        distanceMeters = km * 1000,
        calories = 300,
        avgHeartRate = 140,
        hasGps = true,
        title = null,
    )

    private val sessions = listOf(
        session("2015-11-15", SportKind.OUTDOOR_RUNNING),
        session("2015-11-09", SportKind.YOGA, km = 0),
        session("2015-11-01", SportKind.OUTDOOR_RUNNING),
        session("2015-10-31", SportKind.OUTDOOR_CYCLING, km = 30),
        session("2014-12-31", SportKind.OUTDOOR_RUNNING),
    )

    @Test
    fun `date presets resolve against today inclusively`() {
        assertNull(DateFilter.AllTime.resolve(today))
        assertEquals(today..today, DateFilter.Today.resolve(today))
        assertEquals(LocalDate.of(2015, 11, 9)..today, DateFilter.LastDays(7).resolve(today))
        assertEquals(LocalDate.of(2015, 11, 1)..today, DateFilter.ThisMonth.resolve(today))
        assertEquals(LocalDate.of(2015, 1, 1)..today, DateFilter.ThisYear.resolve(today))
        assertEquals(
            LocalDate.of(2015, 10, 1)..LocalDate.of(2015, 10, 31),
            DateFilter.Between(LocalDate.of(2015, 10, 31), LocalDate.of(2015, 10, 1)).resolve(today),
        )
    }

    @Test
    fun `filter combines sports and dates`() {
        val runsThisMonth = ActivityFilter(setOf(SportKind.OUTDOOR_RUNNING), DateFilter.ThisMonth).apply(sessions, today)
        assertEquals(listOf("2015-11-15", "2015-11-01"), runsThisMonth.map { it.startLocal.toLocalDate().toString() })
        assertEquals(4, ActivityFilter(dates = DateFilter.ThisYear).apply(sessions, today).size)
        assertEquals(2, ActivityFilter(dates = DateFilter.LastDays(7)).apply(sessions, today).size)
        assertEquals(sessions, ActivityFilter().apply(sessions, today))
    }

    @Test
    fun `today keeps only sessions on today's local date`() {
        val lateLastNight = session("2015-11-14", SportKind.YOGA, hour = 23)
        val earlyToday = session("2015-11-15", SportKind.HIKING, hour = 0)
        val shown = ActivityFilter(dates = DateFilter.Today).apply(sessions + lateLastNight + earlyToday, today)
        assertEquals(listOf(sessions[0], earlyToday), shown)
        assertEquals(listOf(sessions[0]), ActivityFilter(setOf(SportKind.OUTDOOR_RUNNING), DateFilter.Today).apply(shown, today))
    }

    @Test
    fun `dates are the watch's local dates, not UTC`() {
        // 00:30 local on Nov 1 at UTC+1 is still Oct 31 in UTC.
        val early = session("2015-11-01", SportKind.HIKING, hour = 0)
        assertEquals(listOf(early), ActivityFilter(dates = DateFilter.ThisMonth).apply(listOf(early), today))
    }

    @Test
    fun `toggling a sport adds and removes it`() {
        val f = ActivityFilter().toggle(SportKind.YOGA).toggle(SportKind.HIIT)
        assertEquals(setOf(SportKind.YOGA, SportKind.HIIT), f.sports)
        assertEquals(setOf(SportKind.HIIT), f.toggle(SportKind.YOGA).sports)
    }

    @Test
    fun `period summary totals duration distance and calories`() {
        assertEquals(PeriodSummary(5, 9000, 45_000, 1500), PeriodSummary.of(sessions))
        assertEquals(PeriodSummary(0, 0, 0, 0), PeriodSummary.of(emptyList()))
    }

    @Test
    fun `sports are ordered by frequency then by the watch's order`() {
        assertEquals(listOf(SportKind.OUTDOOR_RUNNING, SportKind.OUTDOOR_CYCLING, SportKind.YOGA), ActivityLists.sportsIn(sessions))
    }

    @Test
    fun `sessions group by month newest first`() {
        val groups = ActivityLists.byMonth(sessions.shuffled(kotlin.random.Random(1)))
        assertEquals(listOf(YearMonth.of(2015, 11), YearMonth.of(2015, 10), YearMonth.of(2014, 12)), groups.map { it.month })
        assertEquals(listOf("2015-11-15", "2015-11-09", "2015-11-01"), groups[0].sessions.map { it.startLocal.toLocalDate().toString() })
    }

    @Test
    fun `key metrics are formatted from totals`() {
        val f = MetricFormatter(java.util.Locale.US)
        val run = sessions[0]
        assertEquals("6:00 /km", SportProfiles.format(KeyMetric.AVG_PACE, run, f).toString())
        assertEquals("10.0 km/h", SportProfiles.format(KeyMetric.AVG_SPEED, run, f).toString())
        assertEquals("--", SportProfiles.format(KeyMetric.AVG_PACE, sessions[1], f).number)
    }
}
