package app.fit100companion.importer

import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.File
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.RecordMesg
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.garmin.fit.SubSport
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The FIT files are synthetic, written by Garmin's reference encoder (see [FitSamples]). */
class FitImporterTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun readOne(bytes: ByteArray, zone: ZoneId = berlin): TrainingSession =
        assertIs<FitReadResult.Sessions>(FitImporter.read(bytes, zone)).sessions.single()

    @Test
    fun `a fit run carries its records, laps and the summary the device wrote`() {
        val run = readOne(FitSamples.withHrCadenceLaps(), ZoneOffset.UTC)
        val start = FitSamples.WITH_HR_CADENCE_LAPS_START.epochSecond
        val s = run.summary

        assertEquals(TrainingSession.importedIdFor(start), run.id)
        assertEquals(start, run.startEpochSecond)
        assertEquals(7200, run.utcOffsetSeconds, "the activity's own local time wins over the phone's zone")
        assertEquals(SportKind.OUTDOOR_RUNNING, run.sport.kind)
        assertEquals(SessionOrigin.fit("Garmin"), run.origin, "named after the manufacturer")
        assertNull(run.title)

        assertEquals(1200, s.durationSeconds, "the timer time; the pause is not moving time")
        assertEquals(start + 1260, run.endEpochSecond)
        assertEquals(3000, s.distanceMeters, "the device's distance, not the GPS track's 2 % shorter one")
        assertEquals(215, s.calories)
        assertEquals(400, s.kmPaceSeconds.avg)
        assertEquals(2.5, WatchUnits.speedMetersPerSecond(s.speedRaw.avg), 0.01)
        assertEquals(2.9, WatchUnits.speedMetersPerSecond(s.speedRaw.max), 0.01)
        assertEquals(149, s.heartRate.avg)
        assertEquals(173, s.heartRate.max)
        assertEquals(125, s.heartRate.min)
        // 85.5 strides per minute (with its fractional part) are 171 steps.
        assertEquals(171, s.stepFrequency.avg)
        assertEquals(176, s.stepFrequency.max)
        assertEquals(HeartRateZoneTimes.Zero, s.zoneTimes)
        assertEquals(0, s.steps)
        assertEquals(0, s.vo2Max)
        assertEquals(0, s.trainingEffectRaw)
    }

    @Test
    fun `records give the route, altitude, heart rate, cadence and speed`() {
        val run = readOne(FitSamples.withHrCadenceLaps())
        val track = run.gpsTrack!!
        assertEquals(1202, track.points.size, "one record a second, none in the pause")
        assertEquals(1, track.intervalSeconds)
        assertEquals(600, track.offsetOf(600))
        assertEquals(660, track.offsetOf(601))
        assertEquals(47.0, track.points.first().latitude, 1e-6)
        assertEquals(300.0, track.points.first().altitudeMeters!!, 0.2)
        assertEquals(324.0, track.points.last().altitudeMeters!!, 0.2)

        val hr = run.series.heartRate
        assertEquals(253, hr.values.size)
        assertEquals(FitSamples.heartRateAt(0), hr.exactlyAt(0))
        assertEquals(FitSamples.heartRateAt(500), hr.exactlyAt(500))
        assertEquals(0, hr.exactlyAt(630), "no reading carried into the pause")
        assertEquals(FitSamples.heartRateAt(1260), hr.exactlyAt(1260))
        assertTrue(run.series.cadence.values.filter { it > 0 }.all { it == 171 })
        assertEquals(400, run.series.pace.exactlyAt(100))
        assertEquals(0, run.series.speed.exactlyAt(630))
    }

    @Test
    fun `the device's laps are kept as it wrote them`() {
        val laps = readOne(FitSamples.withHrCadenceLaps()).series.laps
        assertEquals(listOf(0, 400, 860), laps.map { it.startOffsetSeconds })
        assertEquals(listOf(400, 460, 400), laps.map { it.elapsedSeconds })
        assertEquals(listOf(400, 400, 400), laps.map { it.timerSeconds })
        assertEquals(listOf(1000.0, 1000.0, 1000.0), laps.map { it.distanceMeters })
        assertEquals(listOf(LapTrigger.DISTANCE, LapTrigger.DISTANCE, LapTrigger.SESSION_END), laps.map { it.trigger })
        assertEquals(listOf(70, 72, 73), laps.map { it.calories })
        assertEquals(listOf(171, 171, 171), laps.map { it.avgCadence })
        assertEquals(listOf(176, 176, 176), laps.map { it.maxCadence })
        assertEquals(FitSamples.heartRateAt(399), laps[0].maxHeartRateBpm)
        assertEquals(FitSamples.heartRateAt(1260), laps[2].maxHeartRateBpm)
    }

    @Test
    fun `a bare fit derives time, distance and pace from its positions and leaves the rest empty`() {
        val ride = readOne(FitSamples.bare())
        val s = ride.summary
        assertEquals(TrainingSession.importedIdFor(FitSamples.BARE_START.epochSecond), ride.id)
        assertEquals(7200, ride.utcOffsetSeconds, "no local time in the file: the phone's zone (CEST in May)")
        assertEquals(SportKind.OUTDOOR_CYCLING, ride.sport.kind)
        assertEquals(SessionOrigin.fit(null), ride.origin, "an unregistered app's manufacturer names nothing")
        assertEquals(900, s.durationSeconds)
        assertEquals(3600.0, s.distanceMeters.toDouble(), 2.0)
        assertEquals(301, ride.gpsTrack!!.points.size)
        assertTrue(ride.gpsTrack!!.points.all { it.altitudeMeters == null })
        assertTrue(ride.series.speed.values.all { WatchUnits.speedMetersPerSecond(it) in 3.95..4.05 })
        assertTrue(ride.series.heartRate.isEmpty)
        assertTrue(ride.series.cadence.isEmpty)
        assertTrue(ride.series.laps.isEmpty())
        assertEquals(0, s.heartRate.avg)
        assertEquals(0, s.calories)
        assertEquals(0, s.stepFrequency.avg)
    }

    @Test
    fun `each session of a multisport file is a session of its own`() {
        val t0 = Instant.parse("2026-06-07T08:00:00Z")
        val bytes = encode {
            fileId(it)
            for (t in 0..600 step 10) it.write(record(t0, t, lat = 47.0 + t * 1e-5))
            for (t in 700..1300 step 10) it.write(record(t0, t, lat = 47.1 + t * 1e-5))
            it.write(session(t0, 0, 600, Sport.RUNNING, SubSport.TREADMILL))
            it.write(session(t0, 700, 600, Sport.CYCLING, SubSport.INDOOR_CYCLING))
        }
        val sessions = assertIs<FitReadResult.Sessions>(FitImporter.read(bytes, berlin)).sessions
        assertEquals(listOf(SportKind.TREADMILL, SportKind.INDOOR_CYCLING), sessions.map { it.sport.kind })
        assertEquals(listOf(t0.epochSecond, t0.epochSecond + 700), sessions.map { it.startEpochSecond })
        assertEquals(listOf(61, 61), sessions.map { it.gpsTrack!!.points.size }, "each takes the records within its own time")
    }

    @Test
    fun `records without a session message still make a session`() {
        val t0 = Instant.parse("2026-06-08T08:00:00Z")
        val bytes = encode { enc ->
            fileId(enc)
            for (t in 0..60 step 5) enc.write(record(t0, t, lat = 47.0 + t * 1e-5).apply { heartRate = 120 })
        }
        val run = readOne(bytes)
        assertEquals(60, run.summary.durationSeconds)
        assertEquals(120, run.summary.heartRate.max)
        assertEquals(SportKind.UNKNOWN, run.sport.kind)
    }

    @Test
    fun `courses, empty activities and damaged files are told apart`() {
        val course = encode { enc ->
            enc.write(FileIdMesg().apply { type = File.COURSE; manufacturer = 1 })
            enc.write(record(Instant.parse("2026-01-01T00:00:00Z"), 0, lat = 47.0))
            enc.write(record(Instant.parse("2026-01-01T00:00:00Z"), 10, lat = 47.001))
        }
        assertEquals(FitReadResult.NoRecording, FitImporter.read(course, berlin))
        assertEquals(FitReadResult.NoRecording, FitImporter.read(encode { fileId(it) }, berlin))

        val good = FitSamples.withHrCadenceLaps()
        assertIs<FitReadResult.Damaged>(FitImporter.read(good.copyOf(good.size - 100), berlin), "cut short")
        val flipped = good.copyOf().also { it[5000] = (it[5000].toInt() xor 0x01).toByte() }
        assertIs<FitReadResult.Damaged>(FitImporter.read(flipped, berlin), "a flipped bit fails the checksum")
        assertIs<FitReadResult.NotFit>(FitImporter.read("hello".encodeToByteArray(), berlin))
    }

    @Test
    fun `fit sport codes match the public profile`() {
        assertEquals(Sport.RUNNING.value.toLong(), FitImporter.Sport.RUNNING)
        assertEquals(Sport.CYCLING.value.toLong(), FitImporter.Sport.CYCLING)
        assertEquals(Sport.FITNESS_EQUIPMENT.value.toLong(), FitImporter.Sport.FITNESS_EQUIPMENT)
        assertEquals(Sport.SWIMMING.value.toLong(), FitImporter.Sport.SWIMMING)
        assertEquals(Sport.TRAINING.value.toLong(), FitImporter.Sport.TRAINING)
        assertEquals(Sport.WALKING.value.toLong(), FitImporter.Sport.WALKING)
        assertEquals(Sport.ROWING.value.toLong(), FitImporter.Sport.ROWING)
        assertEquals(Sport.HIKING.value.toLong(), FitImporter.Sport.HIKING)
        assertEquals(Sport.E_BIKING.value.toLong(), FitImporter.Sport.E_BIKING)
        assertEquals(Sport.HIIT.value.toLong(), FitImporter.Sport.HIIT)
        assertEquals(Sport.DANCE.value.toLong(), FitImporter.Sport.DANCE)
        assertEquals(SubSport.TREADMILL.value.toLong(), FitImporter.SubSport.TREADMILL)
        assertEquals(SubSport.SPIN.value.toLong(), FitImporter.SubSport.SPIN)
        assertEquals(SubSport.INDOOR_CYCLING.value.toLong(), FitImporter.SubSport.INDOOR_CYCLING)
        assertEquals(SubSport.INDOOR_ROWING.value.toLong(), FitImporter.SubSport.INDOOR_ROWING)
        assertEquals(SubSport.ELLIPTICAL.value.toLong(), FitImporter.SubSport.ELLIPTICAL)
        assertEquals(SubSport.LAP_SWIMMING.value.toLong(), FitImporter.SubSport.LAP_SWIMMING)
        assertEquals(SubSport.STRENGTH_TRAINING.value.toLong(), FitImporter.SubSport.STRENGTH_TRAINING)
        assertEquals(SubSport.INDOOR_WALKING.value.toLong(), FitImporter.SubSport.INDOOR_WALKING)
        assertEquals(SubSport.YOGA.value.toLong(), FitImporter.SubSport.YOGA)
        assertEquals(SubSport.PILATES.value.toLong(), FitImporter.SubSport.PILATES)
        assertEquals(SubSport.INDOOR_RUNNING.value.toLong(), FitImporter.SubSport.INDOOR_RUNNING)
        assertEquals(SubSport.VIRTUAL_ACTIVITY.value.toLong(), FitImporter.SubSport.VIRTUAL_ACTIVITY)
        assertEquals(SubSport.HIIT.value.toLong(), FitImporter.SubSport.HIIT)
        assertEquals(SportKind.POOL_SWIMMING, FitImporter.sportOf(FitImporter.Sport.SWIMMING, FitImporter.SubSport.LAP_SWIMMING))
        assertEquals(SportKind.UNKNOWN, FitImporter.sportOf(Sport.SOCCER.value.toLong(), null))
    }

    @Test
    fun `manufacturer names match the public profile`() {
        val names = mapOf(
            com.garmin.fit.Manufacturer.GARMIN to "Garmin",
            com.garmin.fit.Manufacturer.SUUNTO to "Suunto",
            com.garmin.fit.Manufacturer.POLAR_ELECTRO to "Polar",
            com.garmin.fit.Manufacturer.COROS to "COROS",
            com.garmin.fit.Manufacturer.DECATHLON to "Decathlon",
            com.garmin.fit.Manufacturer.GEONAUTE to "Geonaute",
            com.garmin.fit.Manufacturer.STRAVA to "Strava",
            com.garmin.fit.Manufacturer.WAHOO_FITNESS to "Wahoo Fitness",
        )
        names.forEach { (id, name) -> assertEquals(name, FitImporter.MANUFACTURERS[id]) }
        assertNull(FitImporter.MANUFACTURERS[com.garmin.fit.Manufacturer.DEVELOPMENT])
    }

    private fun encode(block: (BufferEncoder) -> Unit): ByteArray = BufferEncoder(Fit.ProtocolVersion.V2_0).also(block).close()

    private fun fileId(encoder: BufferEncoder) = encoder.write(FileIdMesg().apply { type = File.ACTIVITY; manufacturer = 1 })

    private fun fitTime(t0: Instant, second: Int) = DateTime(t0.epochSecond + second - 631_065_600L)

    private fun record(t0: Instant, second: Int, lat: Double) = RecordMesg().apply {
        timestamp = fitTime(t0, second)
        positionLat = (lat * (2147483648.0 / 180.0)).toInt()
        positionLong = (9.0 * (2147483648.0 / 180.0)).toInt()
    }

    private fun session(t0: Instant, from: Int, seconds: Int, sport: Sport, subSport: SubSport) = SessionMesg().apply {
        timestamp = fitTime(t0, from + seconds)
        startTime = fitTime(t0, from)
        totalElapsedTime = seconds.toFloat()
        totalTimerTime = seconds.toFloat()
        this.sport = sport
        this.subSport = subSport
    }
}
