package app.fit100companion.importer

import app.fit100companion.model.LapTrigger
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** What reading a FIT file for import gave. */
sealed interface FitReadResult {
    /** One session per recorded session in the file (several in a multisport file), in time order. */
    data class Sessions(val sessions: List<TrainingSession>) : FitReadResult

    /** The bytes do not start like a FIT file. */
    data class NotFit(val reason: String) : FitReadResult

    /** The file starts like FIT but is cut short, fails its checksum, or breaks the format. */
    data class Damaged(val reason: String) : FitReadResult

    /** The file is FIT but no activity: a course, a workout plan, settings, or an activity without any data. */
    data object NoRecording : FitReadResult
}

/**
 * Reads a FIT activity file into sessions ready to save; see [FitDecoder] and [ActivitySessionBuilder].
 *
 * It reads the common activity messages of the public FIT profile:
 * - `file_id`: the file type (only activity files are recordings), manufacturer and product name;
 * - `session`: start, sport and sub-sport, timer time, distance, calories, heart rate, cadence and
 *   speed as the device summed them up; each session becomes one session here;
 * - `lap`: start, end, timer time, distance, calories, heart rate, cadence, top speed and trigger;
 * - `record`: time, position, altitude, distance, speed, heart rate and cadence;
 * - `activity`: its local time, which gives the UTC offset the activity was recorded in.
 *
 * Other messages (events, device information, HRV, power, running dynamics, swimming lengths,
 * developer data, and the old compressed speed and distance) are passed over, so what only they
 * carry stays empty. Cadence is kept as FIT writes it (strides per minute on foot), with its
 * fractional part; the session builder turns it into steps per minute.
 */
object FitImporter {

    fun read(bytes: ByteArray, zone: ZoneId): FitReadResult {
        if (!FitDecoder.looksLikeFit(bytes)) return FitReadResult.NotFit("no FIT header")
        val messages = try {
            FitDecoder.decode(bytes, WANTED)
        } catch (e: FitFormatException) {
            return FitReadResult.Damaged(e.message ?: "damaged")
        }
        val fileId = messages.firstOrNull { it.number == Message.FILE_ID }
        if (fileId?.long(FileIdField.TYPE)?.let { it != FILE_TYPE_ACTIVITY } == true) return FitReadResult.NoRecording

        val records = messages.filter { it.number == Message.RECORD }.mapNotNull(::sampleOf).sortedBy { it.time }
        val laps = messages.filter { it.number == Message.LAP }
        val sessions = messages.filter { it.number == Message.SESSION }.sortedBy { it.long(SessionField.START_TIME) ?: Long.MAX_VALUE }
        val sports = messages.filter { it.number == Message.SPORT }
        val origin = SessionOrigin.fit(fileId?.let(::creatorOf))
        val utcOffset = messages.firstOrNull { it.number == Message.ACTIVITY }?.let(::utcOffsetOf)

        val activities = if (sessions.isEmpty()) {
            // A file without a session message (cut off before the device summed up) still holds its records and laps.
            val sport = sports.firstOrNull()?.let { sportOf(it.long(SportField.SPORT), it.long(SportField.SUB_SPORT)) }
                ?: laps.firstNotNullOfOrNull { lap -> lap.long(LapField.SPORT)?.let { sportOf(it, lap.long(LapField.SUB_SPORT)) } }
                ?: SportKind.UNKNOWN
            listOf(RecordedActivity(origin, null, sport, listOf(records), laps.mapNotNull(::lapOf), utcOffsetSeconds = utcOffset))
        } else {
            sessions.mapIndexed { i, session ->
                val window = windowOf(session)
                val sessionRecords = if (sessions.size == 1 || window == null) records else records.filter { it.time in window }
                RecordedActivity(
                    origin = origin,
                    title = null,
                    sport = sportOf(session.long(SessionField.SPORT), session.long(SessionField.SUB_SPORT)),
                    segments = listOf(sessionRecords),
                    laps = lapsOf(session, i, sessions.size, laps, window).mapNotNull(::lapOf),
                    totals = totalsOf(session),
                    utcOffsetSeconds = utcOffset,
                    statedStart = session.long(SessionField.START_TIME)?.let(::instantOf),
                )
            }
        }
        // Two sessions starting in the same second are the same recording written twice.
        val built = activities.mapNotNull { ActivitySessionBuilder.build(it, zone) }.distinctBy { it.id }
        return if (built.isEmpty()) FitReadResult.NoRecording else FitReadResult.Sessions(built)
    }

    /** The session's laps: the range it names (first lap index, number of laps), else those that start within it. */
    private fun lapsOf(session: FitMessage, index: Int, sessionCount: Int, laps: List<FitMessage>, window: ClosedRange<Instant>?): List<FitMessage> {
        if (sessionCount == 1) return laps
        val first = session.long(SessionField.FIRST_LAP_INDEX)?.toInt()
        val count = session.long(SessionField.NUM_LAPS)?.toInt()
        if (first != null && count != null && first >= 0 && count > 0 && first + count <= laps.size) return laps.subList(first, first + count)
        if (window == null) return if (index == 0) laps else emptyList()
        return laps.filter { lap -> lap.long(LapField.START_TIME)?.let(::instantOf)?.let { it in window } == true }
    }

    /** From the session's start to its end, pauses included. */
    private fun windowOf(session: FitMessage): ClosedRange<Instant>? {
        val start = session.long(SessionField.START_TIME)?.let(::instantOf) ?: return null
        val end = session.double(SessionField.TOTAL_ELAPSED_TIME)?.let { start.plusMillis(it.toLong()) }
            ?: session.long(FitDecoder.TIMESTAMP_FIELD)?.let(::instantOf)
            ?: return null
        return start..maxOf(start, end)
    }

    private fun sampleOf(record: FitMessage): ActivitySample? {
        val time = record.long(FitDecoder.TIMESTAMP_FIELD)?.let(::instantOf) ?: return null
        val lat = Readings.latitude(record.long(RecordField.POSITION_LAT)?.let(::degrees))
        val lon = Readings.longitude(record.long(RecordField.POSITION_LONG)?.let(::degrees))
        val positioned = lat != null && lon != null
        return ActivitySample(
            time = time,
            latitude = lat.takeIf { positioned },
            longitude = lon.takeIf { positioned },
            altitudeMeters = (record.double(RecordField.ENHANCED_ALTITUDE) ?: record.double(RecordField.ALTITUDE))?.let(::altitude),
            heartRateBpm = Readings.heartRate(record.long(RecordField.HEART_RATE)?.toInt()),
            cadence = Readings.cadence(cadence(record.long(RecordField.CADENCE), record.long(RecordField.FRACTIONAL_CADENCE))),
            distanceMeters = record.double(RecordField.DISTANCE)?.let { it / 100 },
            speedMetersPerSecond = (record.double(RecordField.ENHANCED_SPEED) ?: record.double(RecordField.SPEED))?.let { it / 1000 },
        )
    }

    private fun lapOf(lap: FitMessage): ActivityLap? {
        val elapsedMillis = lap.double(LapField.TOTAL_ELAPSED_TIME)?.toLong()
        val end = lap.long(FitDecoder.TIMESTAMP_FIELD)?.let(::instantOf)
        val start = lap.long(LapField.START_TIME)?.let(::instantOf)
            ?: elapsedMillis?.let { ms -> end?.minusMillis(ms) }
            ?: return null
        return ActivityLap(
            start = start,
            end = elapsedMillis?.let { start.plusMillis(it) } ?: end,
            timerSeconds = lap.double(LapField.TOTAL_TIMER_TIME)?.let { it / 1000 },
            distanceMeters = lap.double(LapField.TOTAL_DISTANCE)?.let { it / 100 },
            trigger = triggerOf(lap.long(LapField.LAP_TRIGGER)),
            calories = lap.long(LapField.TOTAL_CALORIES)?.toInt(),
            avgHeartRateBpm = Readings.heartRate(lap.long(LapField.AVG_HEART_RATE)?.toInt()),
            maxHeartRateBpm = Readings.heartRate(lap.long(LapField.MAX_HEART_RATE)?.toInt()),
            avgCadence = Readings.cadence(cadence(lap.long(LapField.AVG_CADENCE), lap.long(LapField.AVG_FRACTIONAL_CADENCE))),
            maxCadence = Readings.cadence(cadence(lap.long(LapField.MAX_CADENCE), lap.long(LapField.MAX_FRACTIONAL_CADENCE))),
            maxSpeedMetersPerSecond = (lap.double(LapField.ENHANCED_MAX_SPEED) ?: lap.double(LapField.MAX_SPEED))?.let { it / 1000 },
        )
    }

    private fun totalsOf(session: FitMessage) = ActivityTotals(
        timerSeconds = session.double(SessionField.TOTAL_TIMER_TIME)?.let { it / 1000 },
        distanceMeters = session.double(SessionField.TOTAL_DISTANCE)?.let { it / 100 },
        calories = session.long(SessionField.TOTAL_CALORIES)?.toInt(),
        avgHeartRateBpm = Readings.heartRate(session.long(SessionField.AVG_HEART_RATE)?.toInt()),
        maxHeartRateBpm = Readings.heartRate(session.long(SessionField.MAX_HEART_RATE)?.toInt()),
        minHeartRateBpm = Readings.heartRate(session.long(SessionField.MIN_HEART_RATE)?.toInt()),
        avgCadence = Readings.cadence(cadence(session.long(SessionField.AVG_CADENCE), session.long(SessionField.AVG_FRACTIONAL_CADENCE))),
        maxCadence = Readings.cadence(cadence(session.long(SessionField.MAX_CADENCE), session.long(SessionField.MAX_FRACTIONAL_CADENCE))),
        avgSpeedMetersPerSecond = (session.double(SessionField.ENHANCED_AVG_SPEED) ?: session.double(SessionField.AVG_SPEED))?.let { it / 1000 },
        maxSpeedMetersPerSecond = (session.double(SessionField.ENHANCED_MAX_SPEED) ?: session.double(SessionField.MAX_SPEED))?.let { it / 1000 },
    )

    /** The local time minus UTC of the activity message, to the quarter hour every real offset is a multiple of. */
    private fun utcOffsetOf(activity: FitMessage): Int? {
        val utc = activity.long(FitDecoder.TIMESTAMP_FIELD) ?: return null
        val local = activity.long(ActivityField.LOCAL_TIMESTAMP) ?: return null
        if (utc < FitDecoder.MIN_UTC_TIMESTAMP || local < FitDecoder.MIN_UTC_TIMESTAMP) return null
        val quarters = ((local - utc) / 900.0).roundToInt()
        return (quarters * 900).takeIf { abs(it) <= MAX_UTC_OFFSET_SECONDS }
    }

    /** The maker or product the file names; a number this app has no name for names nothing. */
    private fun creatorOf(fileId: FitMessage): String? =
        fileId.string(FileIdField.PRODUCT_NAME) ?: fileId.long(FileIdField.MANUFACTURER)?.let { MANUFACTURERS[it.toInt()] }

    private fun instantOf(timestamp: Long): Instant? =
        timestamp.takeIf { it >= FitDecoder.MIN_UTC_TIMESTAMP }?.let { Instant.ofEpochSecond(it + FitDecoder.FIT_EPOCH_SECONDS) }

    private fun degrees(semicircles: Long): Double = semicircles * (180.0 / 2147483648.0)

    /** Altitude fields: scale 5, offset 500 m. */
    private fun altitude(raw: Double): Double = raw / 5 - 500

    /** Whole cadence plus its fractional part in 128ths. */
    private fun cadence(whole: Long?, fraction: Long?): Double? = whole?.let { it + (fraction ?: 0) / 128.0 }

    private fun triggerOf(code: Long?): LapTrigger = when (code) {
        0L -> LapTrigger.MANUAL
        1L -> LapTrigger.TIME
        2L -> LapTrigger.DISTANCE
        3L, 4L, 5L, 6L -> LapTrigger.POSITION
        7L -> LapTrigger.SESSION_END
        else -> LapTrigger.OTHER
    }

    /** The sport of a FIT sport and sub-sport; one this app has no kind for stays [SportKind.UNKNOWN]. */
    internal fun sportOf(sport: Long?, subSport: Long?): SportKind = when (sport) {
        Sport.RUNNING -> when (subSport) {
            SubSport.TREADMILL, SubSport.INDOOR_RUNNING, SubSport.VIRTUAL_ACTIVITY -> SportKind.TREADMILL
            else -> SportKind.OUTDOOR_RUNNING
        }
        Sport.CYCLING -> when (subSport) {
            SubSport.INDOOR_CYCLING, SubSport.SPIN, SubSport.VIRTUAL_ACTIVITY -> SportKind.INDOOR_CYCLING
            else -> SportKind.OUTDOOR_CYCLING
        }
        Sport.E_BIKING -> SportKind.OUTDOOR_CYCLING
        Sport.WALKING -> when (subSport) {
            SubSport.INDOOR_WALKING, SubSport.TREADMILL -> SportKind.INDOOR_WALKING
            else -> SportKind.OUTDOOR_WALKING
        }
        Sport.HIKING -> SportKind.HIKING
        Sport.SWIMMING -> if (subSport == SubSport.LAP_SWIMMING) SportKind.POOL_SWIMMING else SportKind.UNKNOWN
        Sport.ROWING -> if (subSport == SubSport.INDOOR_ROWING) SportKind.ROWING_MACHINE else SportKind.UNKNOWN
        Sport.FITNESS_EQUIPMENT -> when (subSport) {
            SubSport.ELLIPTICAL -> SportKind.ELLIPTICAL
            SubSport.INDOOR_ROWING -> SportKind.ROWING_MACHINE
            SubSport.INDOOR_CYCLING, SubSport.SPIN -> SportKind.INDOOR_CYCLING
            SubSport.TREADMILL, SubSport.INDOOR_RUNNING -> SportKind.TREADMILL
            SubSport.INDOOR_WALKING -> SportKind.INDOOR_WALKING
            SubSport.STRENGTH_TRAINING -> SportKind.STRENGTH_TRAINING
            else -> SportKind.FITNESS
        }
        Sport.TRAINING -> when (subSport) {
            SubSport.STRENGTH_TRAINING -> SportKind.STRENGTH_TRAINING
            SubSport.YOGA -> SportKind.YOGA
            SubSport.PILATES -> SportKind.PILATES
            SubSport.HIIT -> SportKind.HIIT
            else -> SportKind.FITNESS
        }
        Sport.HIIT -> SportKind.HIIT
        Sport.DANCE -> SportKind.DANCE
        else -> SportKind.UNKNOWN
    }

    private const val FILE_TYPE_ACTIVITY = 4L

    /** Real UTC offsets lie within -12 h and +14 h. */
    private const val MAX_UTC_OFFSET_SECONDS = 14 * 3600

    /** Global message numbers of the public FIT profile read here. */
    internal object Message {
        const val FILE_ID = 0
        const val SPORT = 12
        const val SESSION = 18
        const val LAP = 19
        const val RECORD = 20
        const val ACTIVITY = 34
    }

    private val WANTED = setOf(Message.FILE_ID, Message.SPORT, Message.SESSION, Message.LAP, Message.RECORD, Message.ACTIVITY)

    private object FileIdField {
        const val TYPE = 0
        const val MANUFACTURER = 1
        const val PRODUCT_NAME = 8
    }

    private object SportField {
        const val SPORT = 0
        const val SUB_SPORT = 1
    }

    private object ActivityField {
        const val LOCAL_TIMESTAMP = 5
    }

    private object SessionField {
        const val START_TIME = 2
        const val SPORT = 5
        const val SUB_SPORT = 6
        const val TOTAL_ELAPSED_TIME = 7
        const val TOTAL_TIMER_TIME = 8
        const val TOTAL_DISTANCE = 9
        const val TOTAL_CALORIES = 11
        const val AVG_SPEED = 14
        const val MAX_SPEED = 15
        const val AVG_HEART_RATE = 16
        const val MAX_HEART_RATE = 17
        const val AVG_CADENCE = 18
        const val MAX_CADENCE = 19
        const val FIRST_LAP_INDEX = 25
        const val NUM_LAPS = 26
        const val MIN_HEART_RATE = 64
        const val AVG_FRACTIONAL_CADENCE = 92
        const val MAX_FRACTIONAL_CADENCE = 93
        const val ENHANCED_AVG_SPEED = 124
        const val ENHANCED_MAX_SPEED = 125
    }

    private object LapField {
        const val START_TIME = 2
        const val TOTAL_ELAPSED_TIME = 7
        const val TOTAL_TIMER_TIME = 8
        const val TOTAL_DISTANCE = 9
        const val TOTAL_CALORIES = 11
        const val MAX_SPEED = 14
        const val AVG_HEART_RATE = 15
        const val MAX_HEART_RATE = 16
        const val AVG_CADENCE = 17
        const val MAX_CADENCE = 18
        const val LAP_TRIGGER = 24
        const val SPORT = 25
        const val SUB_SPORT = 39
        const val AVG_FRACTIONAL_CADENCE = 80
        const val MAX_FRACTIONAL_CADENCE = 81
        const val ENHANCED_MAX_SPEED = 111
    }

    private object RecordField {
        const val POSITION_LAT = 0
        const val POSITION_LONG = 1
        const val ALTITUDE = 2
        const val HEART_RATE = 3
        const val CADENCE = 4
        const val DISTANCE = 5
        const val SPEED = 6
        const val FRACTIONAL_CADENCE = 53
        const val ENHANCED_SPEED = 73
        const val ENHANCED_ALTITUDE = 78
    }

    /** FIT `sport` values this app has a kind for. */
    internal object Sport {
        const val RUNNING = 1L
        const val CYCLING = 2L
        const val FITNESS_EQUIPMENT = 4L
        const val SWIMMING = 5L
        const val TRAINING = 10L
        const val WALKING = 11L
        const val ROWING = 15L
        const val HIKING = 17L
        const val E_BIKING = 21L
        const val HIIT = 62L
        const val DANCE = 83L
    }

    /** FIT `sub_sport` values that tell this app's kinds apart. */
    internal object SubSport {
        const val TREADMILL = 1L
        const val SPIN = 5L
        const val INDOOR_CYCLING = 6L
        const val INDOOR_ROWING = 14L
        const val ELLIPTICAL = 15L
        const val LAP_SWIMMING = 17L
        const val STRENGTH_TRAINING = 20L
        const val INDOOR_WALKING = 27L
        const val YOGA = 43L
        const val PILATES = 44L
        const val INDOOR_RUNNING = 45L
        const val VIRTUAL_ACTIVITY = 58L
        const val HIIT = 70L
    }

    /** Names of the FIT `manufacturer` values most activity files come from. */
    internal val MANUFACTURERS: Map<Int, String> = mapOf(
        1 to "Garmin",
        23 to "Suunto",
        32 to "Wahoo Fitness",
        61 to "Geonaute",
        70 to "Sigma Sport",
        71 to "TomTom",
        89 to "Tacx",
        95 to "Stryd",
        107 to "Magene",
        115 to "iGPSPORT",
        123 to "Polar",
        129 to "COROS",
        140 to "Decathlon",
        144 to "Zwift",
        260 to "Zwift",
        265 to "Strava",
        267 to "Bryton",
        289 to "Hammerhead",
        294 to "COROS",
        305 to "WHOOP",
        310 to "Decathlon",
        348 to "Huawei",
    )
}
