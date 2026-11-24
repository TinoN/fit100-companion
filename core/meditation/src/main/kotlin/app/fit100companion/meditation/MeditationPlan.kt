package app.fit100companion.meditation

/** The gongs of a sit. */
enum class Gong {
    /** After the settle moment: the sit begins. */
    START,

    /** The end of the main sit (Vipassana) and, at the same moment, the start of Metta. Only with Metta. */
    MID,

    /** The end of the sit. */
    END,
}

/** The parts of a running sit. */
enum class SitPhase {
    /** The short moment after Start, before the start gong. */
    SETTLING,

    /** The main sit (Vipassana). */
    MAIN,

    /** Metta (loving-kindness), after the main sit. */
    METTA,
}

/** A gong of the plan, [atMillis] after the user pressed Start. */
data class GongCue(val gong: Gong, val atMillis: Long)

/** Where a sit stands, some time after Start. */
data class SitPosition(
    val phase: SitPhase,
    /** How long the current phase lasts in all. */
    val phaseMillis: Long,
    /** How much of the current phase is left. */
    val phaseRemainingMillis: Long,
    /** How much is left until the end gong. */
    val remainingMillis: Long,
)

/**
 * One sit as the user set it up: a settle moment, the main sit (Vipassana), and Metta after it
 * when the user turned it on ([mettaMinutes] not null).
 *
 * Its gongs: without Metta the start gong after the settle moment and the end gong after the main
 * sit; with Metta also a gong between them, which ends the main sit and starts Metta.
 */
data class MeditationPlan(
    val settleSeconds: Int,
    val mainMinutes: Int,
    val mettaMinutes: Int? = null,
) {
    init {
        require(settleSeconds in SETTLE_SECONDS) { "settle moment must be in $SETTLE_SECONDS s, was $settleSeconds" }
        require(mainMinutes in MAIN_MINUTES) { "main sit must be in $MAIN_MINUTES min, was $mainMinutes" }
        require(mettaMinutes == null || mettaMinutes in METTA_MINUTES) { "Metta must be in $METTA_MINUTES min, was $mettaMinutes" }
    }

    val settleMillis: Long get() = settleSeconds * 1_000L

    val mainMillis: Long get() = mainMinutes * MINUTE

    /** Metta's length; 0 without Metta. */
    val mettaMillis: Long get() = (mettaMinutes ?: 0) * MINUTE

    /** From Start to the end gong. */
    val totalMillis: Long get() = settleMillis + mainMillis + mettaMillis

    /** The gongs in the order they sound. */
    val gongs: List<GongCue>
        get() = listOfNotNull(
            GongCue(Gong.START, settleMillis),
            if (mettaMinutes != null) GongCue(Gong.MID, settleMillis + mainMillis) else null,
            GongCue(Gong.END, totalMillis),
        )

    /** Where the sit stands [elapsedMillis] after Start; null once the end gong is due. */
    fun positionAt(elapsedMillis: Long): SitPosition? {
        val at = elapsedMillis.coerceAtLeast(0)
        val remaining = totalMillis - at
        if (remaining <= 0) return null
        val mainEnd = settleMillis + mainMillis
        return when {
            at < settleMillis -> SitPosition(SitPhase.SETTLING, settleMillis, settleMillis - at, remaining)
            at < mainEnd -> SitPosition(SitPhase.MAIN, mainMillis, mainEnd - at, remaining)
            else -> SitPosition(SitPhase.METTA, mettaMillis, remaining, remaining)
        }
    }

    /**
     * How much of the main sit and of Metta had passed [elapsedMillis] after Start, in whole
     * seconds; the settle moment counts for neither.
     */
    fun satAt(elapsedMillis: Long): Pair<Long, Long> {
        val sat = (elapsedMillis - settleMillis).coerceIn(0, mainMillis + mettaMillis)
        val main = sat.coerceAtMost(mainMillis)
        return main / 1_000 to (sat - main) / 1_000
    }

    companion object {
        private const val MINUTE = 60_000L

        val SETTLE_SECONDS = 0..60
        val MAIN_MINUTES = 1..240
        val METTA_MINUTES = 1..60

        const val DEFAULT_SETTLE_SECONDS = 8
        const val DEFAULT_MAIN_MINUTES = 60
        const val DEFAULT_METTA_MINUTES = 10

        /** The next larger value for a stepper: one at a time below 10, then on to the next multiple of 5. */
        fun stepUp(value: Int, range: IntRange): Int = (if (value < 10) value + 1 else (value / 5 + 1) * 5).coerceIn(range)

        /** The next smaller value for a stepper: down to the multiple of 5 below, one at a time from 10 down. */
        fun stepDown(value: Int, range: IntRange): Int = when {
            value <= 10 -> value - 1
            value % 5 != 0 -> value / 5 * 5
            else -> value - 5
        }.coerceIn(range)
    }
}
