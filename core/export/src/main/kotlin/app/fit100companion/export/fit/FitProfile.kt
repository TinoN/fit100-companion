package app.fit100companion.export.fit

import app.fit100companion.model.SportKind
import kotlin.math.roundToLong

/** The parts of the public FIT profile this app writes. */
object FitProfile {
    /** Seconds between the Unix epoch and the FIT epoch (1989-12-31T00:00:00Z). */
    const val FIT_EPOCH_OFFSET = 631_065_600L

    fun timestamp(unixEpochSecond: Long): Long = unixEpochSecond - FIT_EPOCH_OFFSET

    /** Degrees to FIT semicircles. */
    fun semicircles(degrees: Double): Long = (degrees * (2147483648.0 / 180.0)).roundToLong()

    /** Metres to the record's altitude field (scale 5, offset 500 m), or null outside its range. */
    fun altitude(meters: Double): Long? = ((meters + 500.0) * 5.0).roundToLong().takeIf { it in 0L..0xFFFEL }

    object Message {
        const val FILE_ID = 0
        const val SESSION = 18
        const val LAP = 19
        const val RECORD = 20
        const val EVENT = 21
        const val ACTIVITY = 34
        const val FIELD_DESCRIPTION = 206
        const val DEVELOPER_DATA_ID = 207
    }

    object FileType { const val ACTIVITY = 4L }

    /** Manufacturer id reserved for development / unregistered apps. */
    const val MANUFACTURER_DEVELOPMENT = 255L

    object Event {
        const val TIMER = 0L
        const val SESSION = 8L
        const val LAP = 9L
        const val ACTIVITY = 26L
    }

    object EventType {
        const val START = 0L
        const val STOP = 1L
        const val STOP_ALL = 4L
    }

    object LapTrigger {
        const val MANUAL = 0L
        const val TIME = 1L
        const val DISTANCE = 2L
        const val POSITION_LAP = 4L
        const val SESSION_END = 7L
    }

    /** The FIT `lap_trigger` for a lap's trigger; FIT has none for heart rate, and the session end stands for any other reason. */
    fun lapTriggerOf(trigger: app.fit100companion.model.LapTrigger): Long = when (trigger) {
        app.fit100companion.model.LapTrigger.MANUAL -> LapTrigger.MANUAL
        app.fit100companion.model.LapTrigger.TIME -> LapTrigger.TIME
        app.fit100companion.model.LapTrigger.DISTANCE -> LapTrigger.DISTANCE
        app.fit100companion.model.LapTrigger.POSITION -> LapTrigger.POSITION_LAP
        app.fit100companion.model.LapTrigger.SESSION_END,
        app.fit100companion.model.LapTrigger.HEART_RATE,
        app.fit100companion.model.LapTrigger.OTHER,
        -> LapTrigger.SESSION_END
    }

    const val SESSION_TRIGGER_ACTIVITY_END = 0L
    const val ACTIVITY_TYPE_MANUAL = 0L

    /** FIT sport and sub-sport codes for a [SportKind]. */
    fun sportOf(kind: SportKind): Pair<Long, Long> = when (kind) {
        SportKind.OUTDOOR_RUNNING -> Sport.RUNNING to SubSport.GENERIC
        SportKind.TREADMILL -> Sport.RUNNING to SubSport.TREADMILL
        SportKind.OUTDOOR_WALKING -> Sport.WALKING to SubSport.GENERIC
        SportKind.INDOOR_WALKING -> Sport.WALKING to SubSport.INDOOR_WALKING
        SportKind.HIKING -> Sport.HIKING to SubSport.GENERIC
        SportKind.POOL_SWIMMING -> Sport.SWIMMING to SubSport.LAP_SWIMMING
        SportKind.OUTDOOR_CYCLING -> Sport.CYCLING to SubSport.GENERIC
        SportKind.INDOOR_CYCLING -> Sport.CYCLING to SubSport.INDOOR_CYCLING
        SportKind.FITNESS -> Sport.TRAINING to SubSport.CARDIO_TRAINING
        SportKind.ROWING_MACHINE -> Sport.ROWING to SubSport.INDOOR_ROWING
        SportKind.STRENGTH_TRAINING -> Sport.TRAINING to SubSport.STRENGTH_TRAINING
        SportKind.YOGA -> Sport.TRAINING to SubSport.YOGA
        SportKind.PILATES -> Sport.TRAINING to SubSport.PILATES
        SportKind.DANCE -> Sport.TRAINING to SubSport.CARDIO_TRAINING
        SportKind.ELLIPTICAL -> Sport.FITNESS_EQUIPMENT to SubSport.ELLIPTICAL
        SportKind.CROSS_TRAINING -> Sport.TRAINING to SubSport.CARDIO_TRAINING
        SportKind.HIIT -> Sport.TRAINING to SubSport.CARDIO_TRAINING
        SportKind.MEDITATION -> Sport.MEDITATION to SubSport.GENERIC
        SportKind.UNKNOWN -> Sport.GENERIC to SubSport.GENERIC
    }

    object Sport {
        const val GENERIC = 0L
        const val RUNNING = 1L
        const val CYCLING = 2L
        const val FITNESS_EQUIPMENT = 4L
        const val SWIMMING = 5L
        const val TRAINING = 10L
        const val WALKING = 11L
        const val ROWING = 15L
        const val HIKING = 17L
        const val MEDITATION = 67L
    }

    object SubSport {
        const val GENERIC = 0L
        const val TREADMILL = 1L
        const val INDOOR_CYCLING = 6L
        const val INDOOR_ROWING = 14L
        const val ELLIPTICAL = 15L
        const val LAP_SWIMMING = 17L
        const val STRENGTH_TRAINING = 20L
        const val CARDIO_TRAINING = 26L
        const val INDOOR_WALKING = 27L
        const val YOGA = 43L
        const val PILATES = 44L
    }
}
