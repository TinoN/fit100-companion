package app.fit100companion.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * One training session as recorded by the watch, fully parsed and self-contained.
 *
 * Every number is kept in the watch's own unit (see [WatchUnits]) so the model is lossless.
 * Times are stored as UTC epoch seconds plus the UTC offset the watch was running on.
 *
 * A session imported from a file ([origin]) uses the same model and units; every value the file
 * does not carry stays at its "no value" (zero or empty), never estimated.
 */
@Serializable
data class TrainingSession(
    /** Stable key derived from the start time and the origin: [idFor] for the watch, [importedIdFor] for a file import. */
    val id: String,
    val startEpochSecond: Long,
    val utcOffsetSeconds: Int,
    /** End time as reported by the watch, or null when it reported none. */
    val endEpochSecond: Long?,
    val sport: SportType,
    /** How the session was started on the watch (raw code). */
    val startType: Int,
    /** Whether the watch flagged the session as recorded while connected to the phone. */
    val connectedToApp: Boolean,
    val summary: SessionSummary,
    val series: SessionSeries,
    val gpsTrack: GpsTrack? = null,
    val recordFormat: RecordFormat,
    /** User-chosen title; null until the user names the session. */
    val title: String? = null,
    /**
     * Parts of the watch record the parser left undecoded although they carry data, one
     * readable note each (for example undocumented head bytes that are not zero). The raw record
     * stays linked to the session, so a later decoder can read them without a new sync.
     */
    val decodeGaps: List<String> = emptyList(),
    /** Where the session came from: synced from the watch, or imported from a file. */
    val origin: SessionOrigin = SessionOrigin.Watch,
    /** The pool and lap details of a pool swim, from the watch's own swim record; null for any other session. */
    val swim: PoolSwim? = null,
) {
    val startInstant: Instant get() = Instant.ofEpochSecond(startEpochSecond)

    val startLocal: LocalDateTime
        get() = LocalDateTime.ofEpochSecond(startEpochSecond, 0, ZoneOffset.ofTotalSeconds(utcOffsetSeconds))

    /** End of the session: the watch's end stamp, or start plus duration. */
    val effectiveEndEpochSecond: Long get() = endEpochSecond ?: (startEpochSecond + summary.durationSeconds)

    val hasGpsTrack: Boolean get() = gpsTrack != null && gpsTrack.points.isNotEmpty()

    /** True when this session was decoded from the watch's pool-swim record alone, not from a workout record. */
    val isSwimRecordOnly: Boolean get() = recordFormat.dataType == PoolSwim.DATA_TYPE

    companion object {
        private const val ID_PREFIX = "session-"

        /** Prefix of [importedIdFor]; the database migration that renamed the older `gpx-` ids writes it too. */
        const val IMPORTED_ID_PREFIX = "import-"

        fun idFor(startEpochSecond: Long): String = "$ID_PREFIX$startEpochSecond"

        /**
         * The id of a session imported from a file (GPX, TCX or FIT alike): the origin "imported"
         * plus the UTC epoch second of the recording's first timed sample. It is the import's
         * deduplication key, the same for every format, so importing the same file, or another
         * export of the same run in another format, finds the session already there.
         */
        fun importedIdFor(startEpochSecond: Long): String = "$IMPORTED_ID_PREFIX$startEpochSecond"

        /** Whether [id] is the id of a session imported from a file (see [importedIdFor]). */
        fun isImportedId(id: String): Boolean = id.startsWith(IMPORTED_ID_PREFIX)

        /** The start instant (epoch seconds) an id made by [idFor] stands for, or null for any other id. */
        fun startEpochOf(id: String): Long? = id.takeIf { it.startsWith(ID_PREFIX) }?.removePrefix(ID_PREFIX)?.toLongOrNull()
    }
}

/**
 * Where a session came from. [creator] names the program or device that wrote an imported file,
 * as the file itself names it (GPX `creator`, for example "SportsTrackingData" for Decathlon's
 * platform; the TCX recording device or author; the FIT file's manufacturer or product name).
 */
@Serializable
data class SessionOrigin(
    val kind: Kind = Kind.WATCH,
    val creator: String? = null,
) {
    @Serializable
    enum class Kind(
        /** The file format an import read, as its usual short name; null for the watch. */
        val fileFormat: String?,
    ) {
        WATCH(null),
        GPX_IMPORT("GPX"),
        TCX_IMPORT("TCX"),
        FIT_IMPORT("FIT"),
    }

    val isImported: Boolean get() = kind != Kind.WATCH

    companion object {
        val Watch = SessionOrigin()

        fun gpx(creator: String?) = imported(Kind.GPX_IMPORT, creator)

        fun tcx(creator: String?) = imported(Kind.TCX_IMPORT, creator)

        fun fit(creator: String?) = imported(Kind.FIT_IMPORT, creator)

        private fun imported(kind: Kind, creator: String?) = SessionOrigin(kind, creator?.trim()?.takeIf { it.isNotEmpty() })
    }
}

/**
 * Which watch record layout produced a parsed object, kept for re-analysis. Imported sessions,
 * which no watch record produced, carry [NONE].
 */
@Serializable
data class RecordFormat(
    val dataType: Int,
    val version: Int,
) {
    companion object {
        val NONE = RecordFormat(dataType = 0, version = 0)
    }
}

/** The session summary block, in raw watch units. */
@Serializable
data class SessionSummary(
    val durationSeconds: Long,
    val distanceMeters: Long,
    val steps: Long,
    /** Active calories in kcal. */
    val calories: Long,
    val heartRate: HeartRateStats,
    /** The watch's own heart-rate interval field, preserved as reported. */
    val heartRateIntervalRaw: Int,
    /** Step frequency in steps per minute. */
    val stepFrequency: AvgMax,
    /** Stride length in centimetres. */
    val strideLengthCm: AvgMax,
    /** Speed in raw watch units, see [WatchUnits.speedMetersPerSecond]. */
    val speedRaw: AvgMax,
    /** Pace per kilometre in seconds; max holds the fastest (lowest) pace. */
    val kmPaceSeconds: AvgFastest,
    /** The watch's "pace speed" pair, preserved as reported. */
    val paceSpeedRaw: AvgFastest,
    val zoneTimes: HeartRateZoneTimes,
    val trainingEffectRaw: Int,
    val vo2Max: Int,
)

@Serializable
data class HeartRateStats(val avg: Int, val max: Int, val min: Int)

@Serializable
data class AvgMax(val avg: Int, val max: Int)

@Serializable
data class AvgFastest(val avg: Int, val fastest: Int)

/** Time spent in each of the watch's five heart-rate zones, in seconds. */
@Serializable
data class HeartRateZoneTimes(
    val warmUp: Long,
    val fatBurning: Long,
    val aerobic: Long,
    val anaerobic: Long,
    val extreme: Long,
) {
    /** Zone times from lowest to highest zone. */
    val asList: List<Long> get() = listOf(warmUp, fatBurning, aerobic, anaerobic, extreme)

    val total: Long get() = asList.sum()

    companion object {
        val Zero = HeartRateZoneTimes(0, 0, 0, 0, 0)
    }
}
