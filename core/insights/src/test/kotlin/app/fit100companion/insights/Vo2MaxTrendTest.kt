package app.fit100companion.insights

import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SportKind
import app.fit100companion.model.toOverview
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Vo2MaxTrendTest {
    @Test
    fun `the trend holds one point per workout with an estimate, oldest first`() {
        val trend = Vo2MaxTrends.build(
            listOf(
                overview("latest", "2015-11-15T07:05", vo2Max = 48),
                overview("first", "2015-10-30T07:15", vo2Max = 45),
                overview("middle", "2015-11-04T08:00", vo2Max = 46),
            ),
        )!!
        assertEquals(listOf("first", "middle", "latest"), trend.points.map { it.sessionId })
        assertEquals(listOf(45, 46, 48), trend.points.map { it.value })
        assertEquals(LocalDate.of(2015, 10, 30), trend.first.date)
        assertEquals(48, trend.latest.value)
        assertEquals(3, trend.change)
        assertEquals(45, trend.min)
        assertEquals(48, trend.max)
    }

    @Test
    fun `workouts without an estimate are left out, never filled in`() {
        val trend = Vo2MaxTrends.build(
            listOf(
                overview("run-a", "2015-11-01T08:00", vo2Max = 44),
                overview("yoga", "2015-11-03T19:00", SportKind.YOGA, vo2Max = null),
                overview("imported", "2015-11-05T08:00", vo2Max = null),
                overview("run-b", "2015-11-09T08:00", vo2Max = 46),
            ),
        )!!
        assertEquals(listOf("run-a", "run-b"), trend.points.map { it.sessionId })
        assertEquals(2, trend.change)
    }

    @Test
    fun `an estimate no person can have is left out rather than corrected`() {
        val trend = Vo2MaxTrends.build(
            listOf(
                overview("noise-low", "2015-11-01T08:00", vo2Max = 3),
                overview("real", "2015-11-02T08:00", vo2Max = 51),
                overview("noise-high", "2015-11-03T08:00", vo2Max = 255),
            ),
        )!!
        assertEquals(listOf("real"), trend.points.map { it.sessionId })
    }

    @Test
    fun `a single estimate is a trend without a change`() {
        val trend = Vo2MaxTrends.build(listOf(overview("only", "2015-11-15T07:05", vo2Max = 47)))!!
        assertEquals(1, trend.points.size)
        assertNull(trend.change)
    }

    @Test
    fun `no estimate at all gives no trend`() {
        assertNull(Vo2MaxTrends.build(emptyList()))
        assertNull(Vo2MaxTrends.build(listOf(overview("plain", "2015-11-15T07:05"))))
    }

    @Test
    fun `a session's overview carries the watch's estimate and none when the watch sent 0`() {
        assertEquals(47, SampleSessions.outdoorRun().toOverview().vo2Max)
        assertNull(SampleSessions.yoga().toOverview().vo2Max)
    }

    @Test
    fun `the dashboard shows the trend of the sessions it is given`() {
        val sessions = listOf(overview("a", "2015-11-01T08:00", vo2Max = 44), overview("b", "2015-11-09T08:00"))
        val state = Dashboards.build(LocalDate.of(2015, 11, 15), emptyList(), emptyList(), sessions)
        assertEquals(listOf("a"), state.vo2Max!!.points.map { it.sessionId })
        assertNull(Dashboards.build(LocalDate.of(2015, 11, 15), emptyList(), emptyList(), emptyList()).vo2Max)
    }
}
