package app.fit100companion.sample

import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.SessionAnalysis
import app.fit100companion.model.ModelJson
import app.fit100companion.model.SportKind
import app.fit100companion.model.WatchUnits
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SampleDataTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val evening = LocalDateTime.of(2015, 11, 15, 21, 0)
    private val data = SampleData.generate(evening, zone)

    @Test
    fun `every fit100 sport appears once in the sample sessions`() {
        val sports = data.sessions.map { it.sport.kind }.toSet()
        // A meditation sit is timed on the phone, never a watch workout, so no sample stands for it.
        assertEquals(SportKind.entries.toSet() - SportKind.UNKNOWN - SportKind.MEDITATION, sports)
    }

    @Test
    fun `sample sessions are marked as sample and never look synced`() {
        assertTrue(data.sessions.all { SampleData.isSample(it.id) })
        assertTrue(data.sessions.none { it.connectedToApp })
        assertFalse(SampleData.isSample("session-1700000000"))
    }

    @Test
    fun `the same moment always produces the same data`() {
        assertEquals(data, SampleData.generate(evening, zone))
    }

    @Test
    fun `sessions later today are not shown yet and today's steps grow during the day`() {
        val early = SampleData.generate(LocalDateTime.of(2015, 11, 15, 6, 0), zone)
        assertTrue(early.sessions.none { it.startLocal.toLocalDate() == LocalDate.of(2015, 11, 15) })
        assertTrue(data.sessions.any { it.startLocal.toLocalDate() == LocalDate.of(2015, 11, 15) })
        assertTrue(early.daily.last().steps < data.daily.last().steps)
        assertEquals(SampleData.HISTORY_DAYS, data.daily.size)
        assertEquals("2015-11-15", data.daily.last().date)
    }

    @Test
    fun `sessions are internally consistent`() {
        for (s in data.sessions) {
            val summary = s.summary
            val hr = s.series.heartRate.values
            assertEquals(hr.average().roundToInt(), summary.heartRate.avg, s.sport.kind.name)
            assertTrue(summary.zoneTimes.total <= summary.durationSeconds, "${s.sport.kind} zones exceed duration")
            assertTrue(s.series.kmSplitSeconds.sum() <= summary.durationSeconds, "${s.sport.kind} splits exceed duration")
            assertEquals((summary.distanceMeters / 1000).toInt(), s.series.kmSplitSeconds.size, "${s.sport.kind} split count")
            val minuteMeters = s.series.minuteActivity.sumOf { it.distanceMeters }
            assertTrue(abs(minuteMeters - summary.distanceMeters) <= s.series.minuteActivity.size, "${s.sport.kind} minute distance")
            assertEquals(s.series.minuteActivity.sumOf { it.calories }.toLong(), summary.calories)
            assertTrue(hr.all { it in 45..200 }, "${s.sport.kind} heart rate out of range")
        }
    }

    @Test
    fun `speed series integrates to the session distance`() {
        val run = data.sessions.first { it.sport.kind == SportKind.OUTDOOR_RUNNING }
        val meters = run.series.speed.values.sumOf { WatchUnits.speedMetersPerSecond(it) * 5 }
        assertTrue(abs(meters - run.summary.distanceMeters) < run.summary.distanceMeters * 0.01, "speed integral $meters")
    }

    @Test
    fun `outdoor sessions have a gps track covering the session inside their area`() {
        val outdoor = data.sessions.filter { it.sport.kind in setOf(SportKind.OUTDOOR_RUNNING, SportKind.OUTDOOR_CYCLING, SportKind.HIKING, SportKind.OUTDOOR_WALKING) }
        assertTrue(outdoor.isNotEmpty())
        for (s in outdoor) {
            val track = s.gpsTrack!!
            assertTrue(track.endEpochSecond in (s.effectiveEndEpochSecond - 3)..s.effectiveEndEpochSecond, "${s.sport.kind} track end")
            assertTrue(track.points.all { abs(it.latitude - 52.47) < 0.05 && abs(it.longitude - 13.3) < 0.2 }, "${s.sport.kind} left Berlin")
        }
        assertTrue(data.sessions.filter { it.sport.kind.isIndoor }.all { it.gpsTrack == null })
    }

    @Test
    fun `interval run shows clear fast and easy splits`() {
        val intervals = data.sessions.first { it.title?.contains("intervals") == true }
        val paces = SessionAnalysis(intervals).charts.first { it.kind.name == "PACE" }
        assertTrue(paces.max - paces.min > 90, "pace range ${paces.min}..${paces.max}")
    }

    @Test
    fun `every sample session exports in every available format and survives storage`() {
        val exporter = SessionExporter()
        for (s in data.sessions) {
            for (format in exporter.availableFormats(s)) {
                assertTrue(exporter.export(s, format).bytes.isNotEmpty(), "${s.sport.kind} $format")
            }
            assertEquals(s, ModelJson.decodeSession(ModelJson.encodeSession(s)))
        }
    }

    @Test
    fun `daily health stays in plausible ranges`() {
        for (h in data.health) {
            val sleep = h.sleep!!
            assertTrue(sleep.asleepMinutes in 360..560, "asleep ${sleep.asleepMinutes}")
            assertTrue(h.heartRate!!.restingBpm in 45..65)
            assertTrue(h.stress!!.min <= h.stress!!.average && h.stress!!.average <= h.stress!!.max)
            h.spo2?.let { assertTrue(it.minPercent <= it.latestPercent && it.latestPercent <= it.maxPercent) }
        }
    }

    @Test
    fun `outdoor runs carry a gently rising VO2max and other sessions none`() {
        val oldestFirst = data.sessions.sortedBy { it.startEpochSecond }
        val runs = oldestFirst.filter { it.sport.kind == SportKind.OUTDOOR_RUNNING }
        assertEquals(listOf(45, 46, 47, 48), runs.map { it.summary.vo2Max })
        assertTrue(oldestFirst.filter { it.sport.kind != SportKind.OUTDOOR_RUNNING }.all { it.summary.vo2Max == 0 })
    }

    @Test
    fun `sample data builds on the day a fresh install crashed on its first start`() {
        // On 18 November 2015 the 5 km treadmill run of six days before added up to a hair under
        // 5000 m, its fifth kilometre was never reached, and the app stopped as it opened.
        val day = SampleData.generate(LocalDateTime.of(2015, 11, 18, 15, 9), zone)
        val treadmill = day.sessions.single { it.sport.kind == SportKind.TREADMILL }
        assertEquals(5, treadmill.series.kmSplitSeconds.size)
        assertEquals(treadmill.summary.durationSeconds, treadmill.series.kmSplitSeconds.sum().toLong(), "the fifth kilometre ends the run")
    }

    @Test
    fun `every sample session builds on every day, with all its splits`() {
        // Sample data follows the calendar day and is what a fresh install opens with, so a
        // session that cannot be built on some day stops the app on that day. Four years of days,
        // of which the old split search failed on more than a third.
        val first = LocalDate.of(2024, 1, 1)
        for (day in 0L until 1461L) {
            val date = first.plusDays(day)
            for (plan in SamplePlan.entries) {
                val s = SampleSessionFactory.create(plan, date.atTime(plan.hour, plan.minute), zone)
                val label = "$plan on $date"
                assertEquals(plan.distanceMeters / 1000, s.series.kmSplitSeconds.size, "$label km splits")
                assertEquals((plan.distanceMeters / 1609.344).toInt(), s.series.mileSplitSeconds.size, "$label mile splits")
                assertTrue(s.series.kmSplitSeconds.all { it > 0 }, "$label empty kilometre")
                assertTrue(s.series.kmSplitSeconds.sum() <= s.summary.durationSeconds, "$label splits exceed duration")
            }
        }
    }
}
