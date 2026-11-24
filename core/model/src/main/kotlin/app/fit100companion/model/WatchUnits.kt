package app.fit100companion.model

/**
 * Converts the watch's raw integer values into physical units.
 *
 * The domain model stores every value exactly as the watch reports it, so a correction here
 * never requires re-syncing. The units below follow our decoded spec; the ones marked
 * "provisional" are still to be confirmed against a real recording (blueprint section 7.3).
 */
object WatchUnits {
    /** Provisional: speed fields are hundredths of km/h. */
    const val SPEED_RAW_PER_KMH = 100.0

    /** Provisional: training effect is reported in tenths. */
    const val TRAINING_EFFECT_RAW_PER_UNIT = 10.0

    /** Speed in metres per second from a raw speed value. */
    fun speedMetersPerSecond(raw: Int): Double = raw / SPEED_RAW_PER_KMH / 3.6

    /** Training effect on its usual 0.0 to 5.0 scale. */
    fun trainingEffect(raw: Int): Double = raw / TRAINING_EFFECT_RAW_PER_UNIT

    /** Pace values are seconds per kilometre; zero means "no pace" (standing still). */
    fun paceSecondsPerKm(raw: Int): Int? = raw.takeIf { it > 0 }

    /** Speed in m/s derived from a pace in seconds per kilometre. */
    fun speedFromPace(secondsPerKm: Int): Double = 1000.0 / secondsPerKm

    /** Heart-rate values of zero mean the sensor had no reading. */
    fun heartRateBpm(raw: Int): Int? = raw.takeIf { it > 0 }

    /** Stride lengths are centimetres. */
    fun strideMeters(rawCm: Int): Double = rawCm / 100.0
}
