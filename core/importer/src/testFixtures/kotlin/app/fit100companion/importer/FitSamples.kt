package app.fit100companion.importer

import com.garmin.fit.ActivityMesg
import com.garmin.fit.Activity
import com.garmin.fit.BufferEncoder
import com.garmin.fit.DateTime
import com.garmin.fit.Event
import com.garmin.fit.EventMesg
import com.garmin.fit.EventType
import com.garmin.fit.File
import com.garmin.fit.FileIdMesg
import com.garmin.fit.Fit
import com.garmin.fit.LapMesg
import com.garmin.fit.LapTrigger
import com.garmin.fit.Manufacturer
import com.garmin.fit.RecordMesg
import com.garmin.fit.SessionMesg
import com.garmin.fit.Sport
import com.garmin.fit.SubSport
import java.time.Instant
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Synthetic FIT activity files for tests, written with Garmin's reference encoder, so they do not
 * depend on the decoder under test: made-up coordinates around an arbitrary point, never anyone's
 * real route, in the shapes real device files have.
 */
object FitSamples {
    val WITH_HR_CADENCE_LAPS_START: Instant = Instant.parse("2026-05-03T06:00:00Z")
    val BARE_START: Instant = Instant.parse("2026-05-09T15:00:00Z")

    /** Metres per degree of latitude on the mean sphere the import measures on. */
    private const val METERS_PER_DEGREE = 6_371_008.8 * PI / 180

    /** Moving seconds at elapsed second [t] of [withHrCadenceLaps]: the timer stops from 600 s to 660 s. */
    fun movingAt(t: Int): Int = if (t <= 600) t else t - 60

    /** Heart rate of [withHrCadenceLaps] at elapsed second [t]. */
    fun heartRateAt(t: Int): Int = 125 + movingAt(t) / 25

    /**
     * Running as a Garmin watch records it, local time UTC+2: one record a second for 1260 s, with a
     * 60 s pause (no records, the timer stopped) from 600 s; 2.5 m/s while moving. Records carry
     * position (GPS reads 2 % short of the device's distance), altitude, distance, speed, heart rate
     * ([heartRateAt]) and cadence 85.5 strides per minute. Three 1 km laps (distance, distance,
     * session end; the second spans the pause), each with its timer time of 400 s, calories
     * 70/72/73, heart rate, cadence and top speed. The session states 1200 s timer time over
     * 1260 s, 3000 m, 215 kcal, heart rate 149 average, 173 highest, 125 lowest, cadence 85.5
     * average and 88 highest, 2.5 m/s average and 2.9 m/s top speed. Made by manufacturer Garmin.
     */
    fun withHrCadenceLaps(): ByteArray {
        val start = WITH_HR_CADENCE_LAPS_START
        val end = 1260
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                type = File.ACTIVITY
                manufacturer = Manufacturer.GARMIN
                product = 1234
                serialNumber = 4242L
                timeCreated = at(start, 0)
            },
        )
        encoder.write(timer(start, 0, EventType.START))
        val laps = listOf(Triple(0, 400, LapTrigger.DISTANCE), Triple(400, 860, LapTrigger.DISTANCE), Triple(860, 1260, LapTrigger.SESSION_END))
        val calories = listOf(70, 72, 73)
        laps.forEachIndexed { i, (from, to, trigger) ->
            val seconds = (from until to).filter { it <= 600 || it >= 660 } + listOfNotNull(to.takeIf { i == laps.lastIndex })
            for (t in seconds) {
                if (t == 660) encoder.write(timer(start, 660, EventType.START))
                val distance = 2.5 * movingAt(t)
                encoder.write(
                    RecordMesg().apply {
                        timestamp = at(start, t)
                        positionLat = semicircles(47.0 + 0.98 * distance / METERS_PER_DEGREE)
                        positionLong = semicircles(9.0)
                        enhancedAltitude = (300.0 + movingAt(t) / 50.0).toFloat()
                        heartRate = heartRateAt(t).toShort()
                        cadence = 85
                        fractionalCadence = 0.5f
                        this.distance = distance.toFloat()
                        enhancedSpeed = 2.5f
                    },
                )
                if (t == 600) encoder.write(timer(start, 600, EventType.STOP_ALL))
            }
            val heartRates = seconds.map(::heartRateAt)
            encoder.write(
                LapMesg().apply {
                    messageIndex = i
                    timestamp = at(start, to)
                    event = Event.LAP
                    eventType = EventType.STOP
                    startTime = at(start, from)
                    totalElapsedTime = (to - from).toFloat()
                    totalTimerTime = 400f
                    totalDistance = 1000f
                    totalCalories = calories[i]
                    avgHeartRate = heartRates.average().roundToInt().toShort()
                    maxHeartRate = heartRates.max().toShort()
                    avgCadence = 85
                    avgFractionalCadence = 0.5f
                    maxCadence = 88
                    enhancedMaxSpeed = 2.9f
                    lapTrigger = trigger
                    sport = Sport.RUNNING
                },
            )
        }
        encoder.write(timer(start, end, EventType.STOP_ALL))
        encoder.write(
            SessionMesg().apply {
                messageIndex = 0
                timestamp = at(start, end)
                event = Event.SESSION
                eventType = EventType.STOP
                startTime = at(start, 0)
                sport = Sport.RUNNING
                subSport = SubSport.GENERIC
                totalElapsedTime = end.toFloat()
                totalTimerTime = 1200f
                totalDistance = 3000f
                totalCalories = 215
                avgHeartRate = 149
                maxHeartRate = 173
                minHeartRate = 125
                avgCadence = 85
                avgFractionalCadence = 0.5f
                maxCadence = 88
                enhancedAvgSpeed = 2.5f
                enhancedMaxSpeed = 2.9f
                firstLapIndex = 0
                numLaps = 3
            },
        )
        encoder.write(
            ActivityMesg().apply {
                timestamp = at(start, end)
                totalTimerTime = 1200f
                numSessions = 1
                type = Activity.MANUAL
                event = Event.ACTIVITY
                eventType = EventType.STOP
                localTimestamp = at(start, end).timestamp + 7200
            },
        )
        return encoder.close()
    }

    /**
     * Cycling, written by an unregistered app (manufacturer "development"): records with time and
     * position only, one every 3 s for 900 s at 4 m/s, and a session stating only its start, end
     * and sport. No laps, no activity message, so no local time either.
     */
    fun bare(): ByteArray {
        val start = BARE_START
        val encoder = BufferEncoder(Fit.ProtocolVersion.V2_0)
        encoder.write(
            FileIdMesg().apply {
                type = File.ACTIVITY
                manufacturer = Manufacturer.DEVELOPMENT
                timeCreated = at(start, 0)
            },
        )
        for (t in 0..900 step 3) {
            encoder.write(
                RecordMesg().apply {
                    timestamp = at(start, t)
                    positionLat = semicircles(47.0 + 4.0 * t / METERS_PER_DEGREE)
                    positionLong = semicircles(9.0)
                },
            )
        }
        encoder.write(
            SessionMesg().apply {
                timestamp = at(start, 900)
                startTime = at(start, 0)
                sport = Sport.CYCLING
                subSport = SubSport.GENERIC
            },
        )
        return encoder.close()
    }

    private fun at(start: Instant, second: Int) = DateTime(start.epochSecond + second - 631_065_600L)

    private fun timer(start: Instant, second: Int, type: EventType) = EventMesg().apply {
        timestamp = at(start, second)
        event = Event.TIMER
        eventType = type
    }

    private fun semicircles(degrees: Double): Int = (degrees * (2147483648.0 / 180.0)).roundToInt()
}
