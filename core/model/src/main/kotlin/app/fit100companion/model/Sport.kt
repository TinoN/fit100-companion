package app.fit100companion.model

import kotlinx.serialization.Serializable

/**
 * The sports the Fit100 M offers on the watch (17 by default), plus [MEDITATION], a sit timed on
 * the phone with the app's meditation timer, which no watch code ever maps to.
 *
 * The watch reports only a numeric IDO sport code, never a name. [IdoSportCatalog] maps the codes
 * our evidence names to a [SportKind]; any other code maps to [SportKind.UNKNOWN], and the original
 * code is always preserved in [SportType.idoCode].
 */
@Serializable
enum class SportKind(val isRunLike: Boolean = false, val isCycling: Boolean = false, val isIndoor: Boolean = false) {
    OUTDOOR_RUNNING(isRunLike = true),
    TREADMILL(isRunLike = true, isIndoor = true),
    OUTDOOR_WALKING(isRunLike = true),
    INDOOR_WALKING(isRunLike = true, isIndoor = true),
    HIKING(isRunLike = true),
    POOL_SWIMMING(isIndoor = true),
    OUTDOOR_CYCLING(isCycling = true),
    INDOOR_CYCLING(isCycling = true, isIndoor = true),
    FITNESS(isIndoor = true),
    ROWING_MACHINE(isIndoor = true),
    STRENGTH_TRAINING(isIndoor = true),
    YOGA(isIndoor = true),
    PILATES(isIndoor = true),
    DANCE(isIndoor = true),
    ELLIPTICAL(isIndoor = true),
    CROSS_TRAINING,
    HIIT(isIndoor = true),

    /** A meditation sit timed on the phone; never a watch sport. */
    MEDITATION(isIndoor = true),
    UNKNOWN,
}

/** The sport of a session: the watch's raw code plus our interpretation of it. */
@Serializable
data class SportType(
    val idoCode: Int,
    val kind: SportKind,
)

/**
 * Translates IDO sport codes into [SportKind].
 *
 * The watch records a workout with the IDO sport type number its sport list holds, and that list
 * is fixed: Decathlon's Hub sends the Fit100 M its 17 sports after pairing (`setDefaultSports`,
 * each Decathlon sport as the first IDO code of its entry), so the watch records exactly those 17
 * codes ([FIT100_CODES]). Workouts recorded on a Fit100 M confirm two of them: 18 (Yoga) and 48
 * (outdoor running). IDO's generic neighbours of six of these sports ([IDO_NAME_FALLBACKS]) are not this
 * watch's codes; they are mapped by their IDO name only, so a record from another source still
 * reads sensibly. Any other code stays [SportKind.UNKNOWN], since a wrong name is worse than none.
 * The raw code is never lost, so a session saved as unknown gains its sport once a later version
 * maps the code (see `TrainingRepository.resolveUnknownSports`).
 */
class IdoSportCatalog(private val codes: Map<Int, SportKind> = emptyMap()) {
    fun resolve(idoCode: Int): SportType = SportType(idoCode, codes[idoCode] ?: SportKind.UNKNOWN)

    companion object {
        /**
         * The IDO codes of the Fit100 M's 17 sports, as Hub maps its Decathlon sports to IDO codes
         * and sends them to the watch.
         */
        val FIT100_CODES: Map<Int, SportKind> = mapOf(
            // IDO 4 HIKING.
            4 to SportKind.HIKING,
            // IDO 18 YOGA; confirmed on a Fit100 M: a session started as Yoga carried 18.
            18 to SportKind.YOGA,
            // IDO 29 DANCE.
            29 to SportKind.DANCE,
            // IDO 32 PILATES.
            32 to SportKind.PILATES,
            // IDO 39 AEROBICS_BODYBUILDING_EXERCISE, which Hub files as the watch's "Fitness".
            39 to SportKind.FITNESS,
            // IDO 48 OUTDOOR_RUNNING; confirmed on a Fit100 M: an outdoor run with a GPS track carried 48.
            48 to SportKind.OUTDOOR_RUNNING,
            // IDO 49 INDOOR_RUNNING, the watch's "Treadmill".
            49 to SportKind.TREADMILL,
            // IDO 50 OUTDOOR_CYCLING.
            50 to SportKind.OUTDOOR_CYCLING,
            // IDO 51 INDOOR_CYCLING.
            51 to SportKind.INDOOR_CYCLING,
            // IDO 52 OUTDOOR_WALKING.
            52 to SportKind.OUTDOOR_WALKING,
            // IDO 53 INDOOR_WALKING.
            53 to SportKind.INDOOR_WALKING,
            // IDO 54 POOL_SWIMMING.
            54 to SportKind.POOL_SWIMMING,
            // IDO 56 ELLIPTICAL_MACHINE.
            56 to SportKind.ELLIPTICAL,
            // IDO 57 ROWING_MACHINE.
            57 to SportKind.ROWING_MACHINE,
            // IDO 58 HIIT.
            58 to SportKind.HIIT,
            // IDO 101 FUNCTIONAL_STRENGTH_TRAINING, which Hub files as the watch's "Cross training".
            101 to SportKind.CROSS_TRAINING,
            // IDO 110 TRADITIONAL_STRENGTH_TRAINING, which Hub files as the watch's "Bodybuilding".
            110 to SportKind.STRENGTH_TRAINING,
        )

        /**
         * IDO codes that are not the Fit100 M's own, mapped by their IDO name alone: 9 "Fitness",
         * 10 "Spinning bike", 11 "Oval ball" (elliptical), 12 "Treadmill", 33 "Cross training",
         * 66 "Strength training". The watch does not record them; Hub would drop all but 10.
         */
        val IDO_NAME_FALLBACKS: Map<Int, SportKind> = mapOf(
            9 to SportKind.FITNESS,
            10 to SportKind.INDOOR_CYCLING,
            11 to SportKind.ELLIPTICAL,
            12 to SportKind.TREADMILL,
            33 to SportKind.CROSS_TRAINING,
            66 to SportKind.STRENGTH_TRAINING,
        )

        val Default = IdoSportCatalog(IDO_NAME_FALLBACKS + FIT100_CODES)
    }
}
