package app.fit100companion.protocol.parse

import app.fit100companion.model.AvgFastest
import app.fit100companion.model.AvgMax
import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.model.IntervalPhase
import app.fit100companion.model.IntervalValue
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SampledSeries
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SessionSummary
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.RecordFormatException
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/**
 * Parses one training answer of the watch into a [TrainingSession]. Written from our own decoded
 * spec of the record layouts (Hub schema excerpt in our UX study, protocol spec section 6.1).
 *
 * The answer is the sync header ([SyncAnswerHeader]), a head (the session summary, including
 * the item count of every series) and a detail block (the series, back to back). The head size
 * picks the layout; both layouts below are little-endian, offsets in record coordinates:
 * ```
 * "without sport plan", head 112 bytes (r 25..136), the head size the Fit100 M sends for 0x04:
 *  25 version (0x20)   26..32 start: year(2) month day hour minute second (watch local time)
 *  33..34 heart-rate interval   35 connected to app   36 start type   37 sport code
 *  38..41 steps   42..45 duration s   46..49 calories kcal   50..53 distance m
 *  54/55/56 heart rate avg/max/min   57/58 step frequency avg/max   59/60 stride cm avg/max
 *  61..64 speed avg/max (2 each)   65..68 km pace avg/fastest   69..72 pace speed avg/fastest
 *  73..92 five zone times (4 bytes each, s)   93 training effect   94..95 VO2max
 *  96..102 undocumented   103..120 series counts   121..124 end stamp   125..126 real-speed count
 *  127..136 undocumented
 *  detail: HR(1) minute activity(6) km pace(2) frequency(2) mile pace(2) pace(2)
 *          paddle strokes(2) paddle frequency(2) treadmill frequency(2) real speed(2),
 *          then interval phases until the end of the detail
 *
 * "real time", head 118 bytes (r 25..142), the layout of answers coded 0x0D (and 0x0E):
 *  25 version (0x20)   26..32 start   33 training offset   34..35 heart-rate interval
 *  36 connected to app   37 start type   38 sport code   39 activity type   40..41 in-class kcal
 *  42..45 steps   46..49 duration   50..53 calories   54..57 distance   58/59/60 heart rate
 *  61/62 step frequency   63/64 stride   65..68 speed   69..72 km pace   73..76 pace speed
 *  77..96 five zone times   97 training effect   98 VO2max (1 byte)   99 grade
 *  100..106 recovery end time   107..126 series counts (with an action count at 119..120)
 *  127..130 end stamp   131..139 ratings and image ids   140..142 undocumented
 *  detail: HR(1) minute activity(6) km pace(2) frequency(2) mile pace(2) pace(2)
 *          paddle strokes(2) paddle frequency(2) treadmill frequency(2), then action items
 *          whose layout our sources cut short: left undecoded
 * ```
 * The end stamp counts seconds since 1970 on the watch's wall clock (local time read as UTC),
 * as our spec says and the watch's workouts confirm; when only the UTC reading agrees
 * with start plus duration, that one is used.
 *
 * Nothing is guessed: a head that fails a plausibility check (impossible date, a duration over
 * a week, a heart rate out of human range) is rejected, so the record stays raw rather than
 * becoming a wrong session. Bytes this parser does not decode, but that carry data, are named
 * in [TrainingSession.decodeGaps]; the raw record always stays linked to the session.
 *
 * Empty answers (no detail and no start date, see [SyncAnswerHeader.holdsNoSession]) are not
 * sessions; callers check for them first.
 */
class ActivityRecordParser(
    private val sportCatalog: IdoSportCatalog = IdoSportCatalog.Default,
) {
    /**
     * @param zone the time zone the watch clock was set to, used to turn its local start time
     *   into an instant. Normally the phone's zone at sync time.
     */
    fun parse(record: ByteArray, zone: ZoneId): TrainingSession {
        val r = LeReader(record)
        RecordChecks.magic(r)
        val header = SyncAnswerHeader.readComplete(record)
        if (header.dataType == UNIFIED_SPORTS_DATA_TYPE) {
            throw RecordFormatException("a unified sports record (data type 0x15): its layout is not decoded yet")
        }
        if (header.dataType !in TRAINING_DATA_TYPES) {
            throw RecordFormatException("not a training record: data type 0x%02x".format(header.dataType))
        }
        val layout = ActivityLayout.forHeadSize(header.headSize)
            ?: throw RecordFormatException("training head of ${header.headSize} bytes has no known layout")
        val gaps = mutableListOf<String>()
        val version = r.u8(VERSION_OFFSET, "version")
        if (version != ActivityLayout.VERSION) {
            gaps += "record version 0x%02x, decoded with the %s layout its head size matches".format(version, layout.name)
        }

        val startLocal = RecordChecks.localDateTime(r, START_OFFSET)
        val start = startLocal.atZone(zone)
        val startEpoch = start.toEpochSecond()
        val summary = layout.summary(r)
        Plausibility.check(startLocal, summary)
        val end = endEpochSecond(r.u32(layout.endStamp, "end stamp"), startEpoch, start.offset, summary.durationSeconds, gaps)

        layout.undocumented.forEach { range ->
            val bytes = r.slice(range.first, range.last + 1)
            if (bytes.any { it.toInt() != 0 }) gaps += "head bytes ${range.first}..${range.last} carry ${hex(bytes)} (meaning unknown)"
        }
        val series = readSeries(r, header, layout, gaps)

        return TrainingSession(
            id = TrainingSession.idFor(startEpoch),
            startEpochSecond = startEpoch,
            utcOffsetSeconds = start.offset.totalSeconds,
            endEpochSecond = end,
            sport = sportCatalog.resolve(r.u8(layout.sport, "sport")),
            startType = r.u8(layout.startType, "start type"),
            connectedToApp = r.u8(layout.connectedToApp, "connected to app") != 0,
            summary = summary,
            series = series,
            gpsTrack = null,
            recordFormat = RecordFormat(header.dataType, version),
            decodeGaps = gaps,
        )
    }

    /** The series in the detail block, in the layout's order; every read stays inside the detail. */
    private fun readSeries(r: LeReader, header: SyncAnswerHeader, layout: ActivityLayout, gaps: MutableList<String>): SessionSeries {
        val items = ItemCursor(r, header.detailStart, header.end.toInt())
        val values = mutableMapOf<Series, List<Int>>()
        var minutes = emptyList<MinuteActivity>()
        for (series in layout.detailOrder) {
            val count = r.u16(layout.counts.getValue(series), "${series.label} count")
            if (series == Series.MINUTE_ACTIVITY) {
                minutes = items.list(count, series.itemSize, series.label) { at ->
                    MinuteActivity(steps = r.u16(at), calories = r.u16(at + 2), distanceMeters = r.u16(at + 4))
                }
            } else {
                values[series] = items.list(count, series.itemSize, series.label) { at -> if (series.itemSize == 1) r.u8(at) else r.u16(at) }
            }
        }

        val intervals = if (layout.intervalsAfterSeries) {
            val from = items.position
            try {
                items.intervalPhases()
            } catch (e: RecordFormatException) {
                gaps += "interval phases not decoded (bytes $from..${header.end - 1}): ${e.message}"
                items.skipRest()
                emptyList()
            }
        } else {
            emptyList()
        }
        layout.actionCount?.let { at ->
            val actions = r.u16(at, "action count")
            if (actions > 0) gaps += "$actions action item(s) not decoded: their layout is not in our sources"
        }
        if (items.remaining > 0) gaps += "${items.remaining} byte(s) after the series not decoded"

        val fast = SessionSeries.DEFAULT_FAST_INTERVAL_SECONDS
        fun of(series: Series) = values[series].orEmpty()
        return SessionSeries(
            heartRate = SampledSeries(fast, of(Series.HEART_RATE)),
            pace = SampledSeries(fast, of(Series.PACE)),
            cadence = SampledSeries(fast, of(Series.FREQUENCY)),
            speed = SampledSeries(fast, of(Series.REAL_SPEED)),
            minuteActivity = minutes,
            minuteIntervalSeconds = SessionSeries.DEFAULT_MINUTE_INTERVAL_SECONDS,
            kmSplitSeconds = of(Series.KM_PACE),
            mileSplitSeconds = of(Series.MILE_PACE),
            paddleStrokes = of(Series.PADDLE_STROKES),
            paddleFrequency = of(Series.PADDLE_FREQUENCY),
            treadmillFrequency = of(Series.TREADMILL_FREQUENCY),
            intervals = intervals,
        )
    }

    /**
     * The session end from the watch's end stamp: wall-clock seconds by our spec, so the UTC
     * offset is taken off; the stamp read as UTC is used only when that reading alone agrees
     * with start plus duration. A stamp before the start is dropped and noted.
     */
    private fun endEpochSecond(stamp: Long, startEpoch: Long, offset: ZoneOffset, duration: Long, gaps: MutableList<String>): Long? {
        if (stamp == 0L) return null
        val expected = startEpoch + duration
        val asWallClock = stamp - offset.totalSeconds
        val end = if (abs(stamp - expected) <= END_SLACK_SECONDS && abs(asWallClock - expected) > END_SLACK_SECONDS) stamp else asWallClock
        if (end < startEpoch) {
            gaps += "end stamp $stamp lies before the start, left out"
            return null
        }
        return end
    }

    /** The series our layouts know, with their item sizes in bytes. */
    internal enum class Series(val label: String, val itemSize: Int) {
        HEART_RATE("heart rate", 1),
        MINUTE_ACTIVITY("minute activity", 6),
        KM_PACE("km pace", 2),
        FREQUENCY("frequency", 2),
        MILE_PACE("mile pace", 2),
        PACE("pace", 2),
        PADDLE_STROKES("paddle strokes", 2),
        PADDLE_FREQUENCY("paddle frequency", 2),
        TREADMILL_FREQUENCY("treadmill frequency", 2),
        REAL_SPEED("real speed", 2),
    }

    /** Where each summary field and series count of one layout sits (record offsets). */
    internal class ActivityLayout(
        val name: String,
        val headSize: Int,
        val heartRateInterval: Int,
        val connectedToApp: Int,
        val startType: Int,
        val sport: Int,
        val steps: Int,
        val duration: Int,
        val calories: Int,
        val distance: Int,
        /** Average, maximum and minimum heart rate, one byte each. */
        val heartRate: Int,
        val stepFrequency: Int,
        val stride: Int,
        /** Average and fastest speed, pace and pace speed: two 2-byte values each. */
        val speed: Int,
        val kmPace: Int,
        val paceSpeed: Int,
        /** Five 4-byte zone times, lowest zone first. */
        val zones: Int,
        val trainingEffect: Int,
        val vo2Max: Int,
        val vo2MaxSize: Int,
        val endStamp: Int,
        /** The series in the order the detail block carries them. */
        val detailOrder: List<Series>,
        /** Record offset of each series' 2-byte item count. */
        val counts: Map<Series, Int>,
        val intervalsAfterSeries: Boolean,
        val actionCount: Int?,
        /** Head bytes whose meaning our sources do not give. */
        val undocumented: List<IntRange>,
    ) {
        fun summary(r: LeReader): SessionSummary = SessionSummary(
            durationSeconds = r.u32(duration, "duration"),
            distanceMeters = r.u32(distance, "distance"),
            steps = r.u32(steps, "steps"),
            calories = r.u32(calories, "calories"),
            heartRate = HeartRateStats(avg = r.u8(heartRate), max = r.u8(heartRate + 1), min = r.u8(heartRate + 2)),
            heartRateIntervalRaw = r.u16(heartRateInterval, "heart-rate interval"),
            stepFrequency = AvgMax(r.u8(stepFrequency), r.u8(stepFrequency + 1)),
            strideLengthCm = AvgMax(r.u8(stride), r.u8(stride + 1)),
            speedRaw = AvgMax(r.u16(speed), r.u16(speed + 2)),
            kmPaceSeconds = AvgFastest(r.u16(kmPace), r.u16(kmPace + 2)),
            paceSpeedRaw = AvgFastest(r.u16(paceSpeed), r.u16(paceSpeed + 2)),
            zoneTimes = HeartRateZoneTimes(r.u32(zones), r.u32(zones + 4), r.u32(zones + 8), r.u32(zones + 12), r.u32(zones + 16)),
            trainingEffectRaw = r.u8(trainingEffect, "training effect"),
            vo2Max = if (vo2MaxSize == 1) r.u8(vo2Max, "VO2max") else r.u16(vo2Max, "VO2max"),
        )

        companion object {
            /** The version byte both layouts carry in the official app's parsers. */
            const val VERSION = 0x20

            val WITHOUT_SPORT_PLAN = ActivityLayout(
                name = "without-sport-plan", headSize = 112,
                heartRateInterval = 33, connectedToApp = 35, startType = 36, sport = 37,
                steps = 38, duration = 42, calories = 46, distance = 50, heartRate = 54,
                stepFrequency = 57, stride = 59, speed = 61, kmPace = 65, paceSpeed = 69, zones = 73,
                trainingEffect = 93, vo2Max = 94, vo2MaxSize = 2, endStamp = 121,
                detailOrder = listOf(
                    Series.HEART_RATE, Series.MINUTE_ACTIVITY, Series.KM_PACE, Series.FREQUENCY, Series.MILE_PACE, Series.PACE,
                    Series.PADDLE_STROKES, Series.PADDLE_FREQUENCY, Series.TREADMILL_FREQUENCY, Series.REAL_SPEED,
                ),
                counts = mapOf(
                    Series.MINUTE_ACTIVITY to 103, Series.KM_PACE to 105, Series.MILE_PACE to 107, Series.PACE to 109, Series.FREQUENCY to 111,
                    Series.HEART_RATE to 113, Series.PADDLE_STROKES to 115, Series.PADDLE_FREQUENCY to 117,
                    Series.TREADMILL_FREQUENCY to 119, Series.REAL_SPEED to 125,
                ),
                intervalsAfterSeries = true,
                actionCount = null,
                undocumented = listOf(96..102, 127..136),
            )

            val REAL_TIME = ActivityLayout(
                name = "real-time", headSize = 118,
                heartRateInterval = 34, connectedToApp = 36, startType = 37, sport = 38,
                steps = 42, duration = 46, calories = 50, distance = 54, heartRate = 58,
                stepFrequency = 61, stride = 63, speed = 65, kmPace = 69, paceSpeed = 73, zones = 77,
                trainingEffect = 97, vo2Max = 98, vo2MaxSize = 1, endStamp = 127,
                detailOrder = listOf(
                    Series.HEART_RATE, Series.MINUTE_ACTIVITY, Series.KM_PACE, Series.FREQUENCY, Series.MILE_PACE, Series.PACE,
                    Series.PADDLE_STROKES, Series.PADDLE_FREQUENCY, Series.TREADMILL_FREQUENCY,
                ),
                counts = mapOf(
                    Series.MINUTE_ACTIVITY to 107, Series.KM_PACE to 109, Series.MILE_PACE to 111, Series.PACE to 113, Series.FREQUENCY to 115,
                    Series.HEART_RATE to 117, Series.PADDLE_STROKES to 121, Series.PADDLE_FREQUENCY to 123,
                    Series.TREADMILL_FREQUENCY to 125,
                ),
                intervalsAfterSeries = false,
                actionCount = 119,
                undocumented = listOf(140..142),
            )

            fun forHeadSize(size: Int): ActivityLayout? = listOf(WITHOUT_SPORT_PLAN, REAL_TIME).firstOrNull { it.headSize == size }
        }
    }

    /** Reads the detail block front to back; every read stays inside it. */
    private class ItemCursor(private val r: LeReader, start: Int, private val end: Int) {
        var position = start
            private set

        val remaining: Int get() = end - position

        fun skipRest() {
            position = end
        }

        fun <T> list(count: Int, itemSize: Int, name: String, read: (Int) -> T): List<T> {
            val needed = count * itemSize
            if (position + needed > end) {
                throw RecordFormatException("$name: $count item(s) need $needed bytes at $position, the detail ends at $end")
            }
            return List(count) { i -> read(position + i * itemSize) }.also { position += needed }
        }

        /** The interval phases from here to the end of the detail. */
        fun intervalPhases(): List<IntervalPhase> {
            val phases = mutableListOf<IntervalPhase>()
            while (position < end) {
                if (position + INTERVAL_HEAD_SIZE > end) throw RecordFormatException("interval phase head cut short at $position")
                val stageType = r.u8(position)
                val repeat = r.u16(position + 1)
                val valueCount = r.u8(position + 3)
                position += INTERVAL_HEAD_SIZE
                val values = list(valueCount, INTERVAL_VALUE_SIZE, "interval values") { at -> IntervalValue(r.u8(at), r.u32(at + 1)) }
                phases += IntervalPhase(stageType, repeat, values)
            }
            return phases
        }
    }

    /** Ranges outside of which a head is not a real session, but bytes we misread. */
    private object Plausibility {
        private const val MAX_DURATION_SECONDS = 7 * 24 * 3600L
        private val HEART_RATE = 20..250
        private val YEARS = 2015..2099

        fun check(start: LocalDateTime, s: SessionSummary) {
            fail(start.year !in YEARS) { "start year ${start.year}" }
            fail(s.durationSeconds > MAX_DURATION_SECONDS) { "duration ${s.durationSeconds} s" }
            listOf("average" to s.heartRate.avg, "maximum" to s.heartRate.max, "minimum" to s.heartRate.min).forEach { (name, bpm) ->
                fail(bpm != 0 && bpm !in HEART_RATE) { "$name heart rate $bpm" }
            }
            s.zoneTimes.asList.forEach { fail(it > MAX_DURATION_SECONDS) { "zone time $it s" } }
        }

        private inline fun fail(condition: Boolean, what: () -> String) {
            if (condition) throw RecordFormatException("implausible training head: ${what()}")
        }
    }

    companion object {
        /** Codes a training answer may carry: our request code and the two other codes the sources know. */
        val TRAINING_DATA_TYPES = setOf(SyncRecordAssembler.DATA_TYPE_ACTIVITY, 0x0D, 0x0E)

        /**
         * The official app's "unified sports" record: a head of offsets to a dozen series of its
         * own, which it does not use for the Fit100 M. Such an answer is kept raw, never decoded
         * with a training layout.
         */
        const val UNIFIED_SPORTS_DATA_TYPE = 0x15

        const val VERSION_OFFSET = 25
        const val START_OFFSET = 26
        private const val INTERVAL_HEAD_SIZE = 4
        private const val INTERVAL_VALUE_SIZE = 5

        /** How far an end stamp may sit from start plus duration and still count as agreeing. */
        private const val END_SLACK_SECONDS = 60L

        private fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
    }
}

/** Checks shared by all sync record parsers. */
internal object RecordChecks {
    private val MAGIC = intArrayOf(0xDA, 0xAD, 0xDA, 0xAD)

    fun magic(r: LeReader) {
        for (i in MAGIC.indices) {
            if (r.u8(i, "magic") != MAGIC[i]) throw RecordFormatException("bad record magic at byte $i")
        }
        val frameId = r.u16(7, "frame id")
        if (frameId != 0x0004) throw RecordFormatException("not a sync record: frame id 0x%04x".format(frameId))
    }

    fun header(r: LeReader, expectedDataType: Int) {
        magic(r)
        val type = r.u8(SyncRecordAssembler.DATA_TYPE_OFFSET, "data type")
        if (type != expectedDataType) throw RecordFormatException("expected data type 0x%02x, got 0x%02x".format(expectedDataType, type))
    }

    fun localDateTime(r: LeReader, at: Int): LocalDateTime = try {
        LocalDateTime.of(r.u16(at, "year"), r.u8(at + 2), r.u8(at + 3), r.u8(at + 4), r.u8(at + 5), r.u8(at + 6))
    } catch (e: DateTimeException) {
        throw RecordFormatException("invalid start time: ${e.message}")
    }
}
