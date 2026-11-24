package app.fit100companion.sample

import app.fit100companion.model.SportKind

/** How hard a sample session is, which shapes its heart rate and speed. */
internal enum class Effort {
    /** Calm, low heart rate (yoga, pilates). */
    LOW,

    /** Conversational pace. */
    EASY,

    /** Comfortably hard, steady. */
    STEADY,

    /** Hard and continuous. */
    TEMPO,

    /** Fast efforts with easy recoveries in between. */
    INTERVALS,

    /** Short bursts with rests (strength, HIIT). */
    BURSTS,
}

/** An open area where a sample route is drawn, chosen so made-up loops look plausible. */
internal enum class SampleArea(val latitude: Double, val longitude: Double, val maxRadiusMeters: Double) {
    /** A large open former airfield, now a public park in Berlin. */
    OPEN_FIELD(52.4734, 13.4015, 650.0),

    /** A large public forest in the west of Berlin. */
    FOREST(52.4720, 13.2460, 2600.0),
}

/** The sample sessions: when, what and how far, relative to today. */
internal enum class SamplePlan(
    val daysAgo: Int,
    val hour: Int,
    val minute: Int,
    val sport: SportKind,
    val minutes: Int,
    val distanceMeters: Int,
    val effort: Effort,
    val area: SampleArea? = null,
    val title: String? = null,
    /** The watch's VO2max estimate; 0 for sessions it gives none with. Rises gently, as with regular running. */
    val vo2Max: Int = 0,
) {
    TODAY_RUN(0, 7, 5, SportKind.OUTDOOR_RUNNING, 32, 5_640, Effort.EASY, SampleArea.OPEN_FIELD, vo2Max = 48),
    STRENGTH(1, 18, 30, SportKind.STRENGTH_TRAINING, 40, 0, Effort.BURSTS),
    INTERVAL_RUN(2, 6, 50, SportKind.OUTDOOR_RUNNING, 46, 8_120, Effort.INTERVALS, SampleArea.OPEN_FIELD, "Track intervals 6 x 3 min", vo2Max = 47),
    LUNCH_WALK(3, 12, 15, SportKind.OUTDOOR_WALKING, 36, 3_150, Effort.EASY, SampleArea.OPEN_FIELD),
    YOGA(4, 19, 0, SportKind.YOGA, 30, 0, Effort.LOW),
    RIDE(5, 9, 30, SportKind.OUTDOOR_CYCLING, 76, 28_300, Effort.STEADY, SampleArea.FOREST),
    TREADMILL(6, 7, 30, SportKind.TREADMILL, 30, 5_000, Effort.STEADY),
    HIKE(8, 10, 0, SportKind.HIKING, 131, 11_480, Effort.EASY, SampleArea.FOREST),
    SWIM(9, 18, 0, SportKind.POOL_SWIMMING, 40, 1_600, Effort.STEADY),
    LONG_RUN(11, 8, 0, SportKind.OUTDOOR_RUNNING, 58, 10_240, Effort.STEADY, SampleArea.FOREST, "Sunday long run", vo2Max = 46),
    HIIT(12, 18, 45, SportKind.HIIT, 25, 0, Effort.BURSTS),
    INDOOR_RIDE(14, 17, 30, SportKind.INDOOR_CYCLING, 45, 0, Effort.TEMPO),
    TEMPO_RUN(16, 7, 15, SportKind.OUTDOOR_RUNNING, 29, 5_480, Effort.TEMPO, SampleArea.OPEN_FIELD, vo2Max = 45),
    ROWING(18, 19, 30, SportKind.ROWING_MACHINE, 20, 0, Effort.STEADY),
    ELLIPTICAL(20, 7, 0, SportKind.ELLIPTICAL, 30, 0, Effort.STEADY),
    EVENING_WALK(22, 20, 10, SportKind.OUTDOOR_WALKING, 48, 4_300, Effort.EASY, SampleArea.OPEN_FIELD),
    DANCE(25, 20, 0, SportKind.DANCE, 55, 0, Effort.BURSTS),
    PILATES(29, 9, 0, SportKind.PILATES, 45, 0, Effort.LOW),
    FITNESS(33, 18, 0, SportKind.FITNESS, 50, 0, Effort.BURSTS),
    CROSS_TRAINING(36, 17, 0, SportKind.CROSS_TRAINING, 40, 0, Effort.TEMPO),
    INDOOR_WALK(39, 13, 0, SportKind.INDOOR_WALKING, 25, 2_100, Effort.EASY),
}
