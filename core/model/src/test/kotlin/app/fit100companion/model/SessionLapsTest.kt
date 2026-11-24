package app.fit100companion.model

import kotlin.test.Test
import kotlin.test.assertEquals

class SessionLapsTest {
    @Test
    fun `km splits become distance laps and the rest becomes a final lap`() {
        val run = SampleSessions.outdoorRun()
        val laps = SessionLaps.of(run)
        assertEquals(5, laps.size)
        assertEquals(listOf(0, 360, 715, 1065, 1410), laps.map { it.startOffsetSeconds })
        assertEquals(listOf(360, 355, 350, 345, 120), laps.map { it.durationSeconds })
        assertEquals(listOf(1000.0, 1000.0, 1000.0, 1000.0, 200.0), laps.map { it.distanceMeters })
        assertEquals(List(4) { LapTrigger.DISTANCE } + LapTrigger.SESSION_END, laps.map { it.trigger })
        assertEquals((0..4).toList(), laps.map { it.index })
    }

    @Test
    fun `lap heart rate ignores dropouts and covers only its own window`() {
        val run = SampleSessions.outdoorRun()
        val first = SessionLaps.of(run).first()
        val window = run.series.heartRate.values.take(360 / 5).filter { it > 0 }
        assertEquals(Math.round(window.average()).toInt(), first.avgHeartRateBpm)
        assertEquals(window.max(), first.maxHeartRateBpm)
    }

    @Test
    fun `session without splits is a single lap`() {
        val yoga = SampleSessions.yoga()
        val laps = SessionLaps.of(yoga)
        assertEquals(1, laps.size)
        assertEquals(900, laps.single().durationSeconds)
        assertEquals(0.0, laps.single().distanceMeters)
        assertEquals(null, laps.single().avgCadenceSpm)
    }

    @Test
    fun `exact km distance produces no empty trailing lap`() {
        val treadmill = SampleSessions.treadmillRun()
        assertEquals(3, SessionLaps.of(treadmill).size)
    }
}
