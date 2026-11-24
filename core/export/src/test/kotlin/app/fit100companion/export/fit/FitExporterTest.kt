package app.fit100companion.export.fit

import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionTimeline
import com.garmin.fit.Event
import com.garmin.fit.EventType
import com.garmin.fit.File
import com.garmin.fit.LapTrigger
import com.garmin.fit.Sport
import com.garmin.fit.SubSport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FitExporterTest {
    private val run = SampleSessions.outdoorRun()
    private val fit = GarminFitReader(FitExporter().export(run))

    private fun fitTime(unix: Long) = unix - FitProfile.FIT_EPOCH_OFFSET

    @Test
    fun `file passes the reference decoder integrity check`() {
        assertTrue(fit.isIntact())
    }

    @Test
    fun `file id marks an activity file created at session start`() {
        val fileId = fit.fileIds.single()
        assertEquals(File.ACTIVITY, fileId.type)
        assertEquals(fitTime(run.startEpochSecond), fileId.timeCreated.timestamp)
    }

    @Test
    fun `session carries every summary value`() {
        val s = fit.sessions.single()
        val sum = run.summary
        assertEquals(Sport.RUNNING, s.sport)
        assertEquals(SubSport.GENERIC, s.subSport)
        assertEquals(fitTime(run.startEpochSecond), s.startTime.timestamp)
        assertEquals(fitTime(run.effectiveEndEpochSecond), s.timestamp.timestamp)
        assertEquals(sum.durationSeconds.toFloat(), s.totalElapsedTime)
        assertEquals(sum.durationSeconds.toFloat(), s.totalTimerTime)
        assertEquals(sum.distanceMeters.toFloat(), s.totalDistance)
        assertEquals(sum.calories.toInt(), s.totalCalories)
        assertEquals(sum.heartRate.avg.toShort(), s.avgHeartRate)
        assertEquals(sum.heartRate.max.toShort(), s.maxHeartRate)
        assertEquals(sum.heartRate.min.toShort(), s.minHeartRate)
        assertEquals(3.2f, s.totalTrainingEffect)
        assertEquals(sum.steps / 2, s.totalCycles)
        assertEquals(5, s.numLaps)
        // Running cadence is stored per leg: 165 spm -> 82 strides + 0.5.
        assertEquals(82.toShort(), s.avgCadence)
        assertEquals(0.5f, s.avgFractionalCadence)
        assertEquals(90.toShort(), s.maxCadence)
        assertEquals(0.5f, s.maxFractionalCadence)
        assertEquals(988 / 100.0 / 3.6, s.enhancedAvgSpeed.toDouble(), 0.001)
        assertEquals(1240 / 100.0 / 3.6, s.enhancedMaxSpeed.toDouble(), 0.001)
    }

    @Test
    fun `session carries time in all five heart rate zones`() {
        val zones = fit.sessions.single().timeInHrZone.map { it.toLong() }
        assertEquals(run.summary.zoneTimes.asList, zones)
    }

    @Test
    fun `session carries steps, vo2max, stride, pace and sport code as developer fields`() {
        val dev = fit.developerValues(fit.all(com.garmin.fit.MesgNum.SESSION).single())
        assertEquals(4207L, dev["total_steps"]?.toLong())
        assertEquals(47L, dev["vo2_max"]?.toLong())
        assertEquals(99L, dev["avg_stride_length"]?.toLong())
        assertEquals(121L, dev["max_stride_length"]?.toLong())
        assertEquals(364L, dev["avg_km_pace"]?.toLong())
        assertEquals(345L, dev["fastest_km_pace"]?.toLong())
        assertEquals(1L, dev["watch_sport_code"]?.toLong())
    }

    @Test
    fun `laps follow the watch km splits plus a final partial lap`() {
        val laps = fit.laps
        assertEquals(5, laps.size)
        var start = run.startEpochSecond
        SampleSessions.RUN_KM_SPLITS.forEachIndexed { i, split ->
            val lap = laps[i]
            assertEquals(split.toFloat(), lap.totalTimerTime)
            assertEquals(1000f, lap.totalDistance)
            assertEquals(LapTrigger.DISTANCE, lap.lapTrigger)
            assertEquals(fitTime(start), lap.startTime.timestamp)
            assertNotNull(lap.avgHeartRate)
            assertNotNull(lap.startPositionLat)
            start += split
        }
        val last = laps.last()
        assertEquals((SampleSessions.RUN_DURATION - SampleSessions.RUN_KM_SPLITS.sum()).toFloat(), last.totalTimerTime)
        assertEquals(200f, last.totalDistance)
        assertEquals(LapTrigger.SESSION_END, last.lapTrigger)
        assertEquals(laps.sumOf { it.totalTimerTime.toDouble() }, SampleSessions.RUN_DURATION.toDouble(), 0.001)
    }

    @Test
    fun `one record per timeline sample with matching time and streams`() {
        val timeline = SessionTimeline.build(run)
        val records = fit.records
        assertEquals(timeline.size, records.size)
        timeline.zip(records).forEach { (sample, record) ->
            assertEquals(fitTime(run.startEpochSecond + sample.offsetSeconds), record.timestamp.timestamp)
            assertEquals(sample.heartRateBpm?.toShort(), record.heartRate)
            assertEquals(sample.cadenceSpm?.let { (it / 2).toShort() }, record.cadence)
            val speed = sample.speedMetersPerSecond
            if (speed == null) assertNull(record.enhancedSpeed) else assertEquals(speed, record.enhancedSpeed.toDouble(), 0.0006)
            val distance = sample.distanceMeters
            if (distance == null) assertNull(record.distance) else assertEquals(distance, record.distance.toDouble(), 0.006)
            val pos = sample.position
            if (pos == null) {
                assertNull(record.positionLat)
            } else {
                assertEquals(pos.latitude, semicirclesToDegrees(record.positionLat), 1e-6)
                assertEquals(pos.longitude, semicirclesToDegrees(record.positionLong), 1e-6)
            }
            assertEquals(sample.paceSecondsPerKm?.toLong(), fit.developerValues(record)["pace"]?.toLong())
        }
    }

    @Test
    fun `every gps point is written at start plus index times interval`() {
        val track = run.gpsTrack!!
        val positioned = fit.records.filter { it.positionLat != null }
        assertEquals(track.points.size, positioned.size)
        positioned.forEachIndexed { i, record ->
            assertEquals(fitTime(track.epochSecondOf(i)), record.timestamp.timestamp)
        }
    }

    @Test
    fun `heart rate dropouts are omitted rather than written as zero`() {
        val gapTime = fitTime(run.startEpochSecond + SampleSessions.HR_GAP_INDEX * 5L)
        val record = fit.records.single { it.timestamp.timestamp == gapTime }
        assertNull(record.heartRate)
        assertTrue(fit.records.none { it.heartRate?.toInt() == 0 })
    }

    @Test
    fun `timer events bracket the activity and the activity summarises one session`() {
        val events = fit.events
        assertEquals(Event.TIMER, events.first().event)
        assertEquals(EventType.START, events.first().eventType)
        assertEquals(EventType.STOP_ALL, events.last().eventType)
        val activity = fit.activities.single()
        assertEquals(1, activity.numSessions)
        assertEquals(run.summary.durationSeconds.toFloat(), activity.totalTimerTime)
        assertEquals(fitTime(run.effectiveEndEpochSecond + run.utcOffsetSeconds), activity.localTimestamp)
    }

    @Test
    fun `indoor session without gps keeps all its non gps streams`() {
        val treadmill = SampleSessions.treadmillRun()
        val reader = GarminFitReader(FitExporter().export(treadmill))
        assertTrue(reader.isIntact())
        val session = reader.sessions.single()
        assertEquals(Sport.RUNNING, session.sport)
        assertEquals(SubSport.TREADMILL, session.subSport)
        assertNull(session.startPositionLat)
        val records = reader.records
        assertEquals(treadmill.series.heartRate.values.size, records.size)
        assertTrue(records.all { it.positionLat == null })
        assertTrue(records.all { it.heartRate != null && it.enhancedSpeed != null && it.cadence != null && it.distance != null })
        assertEquals(3, reader.laps.size, "3 full km, nothing left for a partial lap")
    }

    @Test
    fun `heart rate only session exports a single lap and no stride cadence`() {
        val yoga = SampleSessions.yoga()
        val reader = GarminFitReader(FitExporter().export(yoga))
        assertTrue(reader.isIntact())
        val session = reader.sessions.single()
        assertEquals(Sport.TRAINING, session.sport)
        assertEquals(SubSport.YOGA, session.subSport)
        assertNull(session.avgCadence)
        assertNull(session.totalTrainingEffect)
        assertEquals(1, reader.laps.size)
        assertEquals(900f, reader.laps.single().totalTimerTime)
        assertTrue(reader.records.all { it.heartRate != null && it.cadence == null })
    }

    @Test
    fun `every sport kind maps to a sport the reference profile knows`() {
        app.fit100companion.model.SportKind.entries.forEach { kind ->
            val (sport, subSport) = FitProfile.sportOf(kind)
            assertNotNull(Sport.getByValue(sport.toShort()), "sport for $kind")
            assertNotNull(SubSport.getByValue(subSport.toShort()), "sub sport for $kind")
            assertTrue(Sport.getByValue(sport.toShort()) != Sport.INVALID)
            assertTrue(SubSport.getByValue(subSport.toShort()) != SubSport.INVALID)
        }
        assertEquals(SubSport.YOGA, SubSport.getByValue(FitProfile.SubSport.YOGA.toShort()))
        assertEquals(SubSport.PILATES, SubSport.getByValue(FitProfile.SubSport.PILATES.toShort()))
        assertEquals(SubSport.INDOOR_WALKING, SubSport.getByValue(FitProfile.SubSport.INDOOR_WALKING.toShort()))
        assertEquals(Sport.MEDITATION, Sport.getByValue(FitProfile.Sport.MEDITATION.toShort()))
    }

    private fun semicirclesToDegrees(value: Int): Double = value * (180.0 / 2147483648.0)
}
