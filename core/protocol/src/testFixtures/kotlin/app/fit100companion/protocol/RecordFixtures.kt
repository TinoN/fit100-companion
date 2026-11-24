package app.fit100companion.protocol

import app.fit100companion.model.GpsTrack
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.frame.V3Frame
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Writes synthetic watch records byte by byte at the offsets of our decoded layout, so the
 * parsers are tested against an independent encoder rather than against themselves.
 */
object RecordFixtures {
    private const val ACTIVITY_HEADER = 137
    private const val REAL_TIME_HEADER = 143
    private const val GPS_HEADER = 46

    /**
     * A training record (data type 0x04, version 0x20, the 112-byte "without sport plan" head)
     * for [session], with the sync header sizes the watch sends.
     */
    fun activityRecord(session: TrainingSession): ByteArray {
        val s = session.summary
        val series = session.series
        val b = Buf(ACTIVITY_HEADER)
        b.recordHeader(dataType = 0x04)
        b.u8(25, 0x20)
        b.dateTime(26, session.startLocal)
        b.u16(33, s.heartRateIntervalRaw)
        b.u8(35, if (session.connectedToApp) 1 else 0)
        b.u8(36, session.startType)
        b.u8(37, session.sport.idoCode)
        b.u32(38, s.steps)
        b.u32(42, s.durationSeconds)
        b.u32(46, s.calories)
        b.u32(50, s.distanceMeters)
        b.u8(54, s.heartRate.avg); b.u8(55, s.heartRate.max); b.u8(56, s.heartRate.min)
        b.u8(57, s.stepFrequency.avg); b.u8(58, s.stepFrequency.max)
        b.u8(59, s.strideLengthCm.avg); b.u8(60, s.strideLengthCm.max)
        b.u16(61, s.speedRaw.avg); b.u16(63, s.speedRaw.max)
        b.u16(65, s.kmPaceSeconds.avg); b.u16(67, s.kmPaceSeconds.fastest)
        b.u16(69, s.paceSpeedRaw.avg); b.u16(71, s.paceSpeedRaw.fastest)
        s.zoneTimes.asList.forEachIndexed { i, t -> b.u32(73 + 4 * i, t) }
        b.u8(93, s.trainingEffectRaw)
        b.u16(94, s.vo2Max)
        b.u16(103, series.minuteActivity.size)
        b.u16(105, series.kmSplitSeconds.size)
        b.u16(107, series.mileSplitSeconds.size)
        b.u16(109, series.pace.values.size)
        b.u16(111, series.cadence.values.size)
        b.u16(113, series.heartRate.values.size)
        b.u16(115, series.paddleStrokes.size)
        b.u16(117, series.paddleFrequency.size)
        b.u16(119, series.treadmillFrequency.size)
        b.u32(121, wallClock(session))
        b.u16(125, series.speed.values.size)

        series.heartRate.values.forEach { b.append(it, 1) }
        series.minuteActivity.forEach { b.append(it.steps, 2); b.append(it.calories, 2); b.append(it.distanceMeters, 2) }
        series.kmSplitSeconds.forEach { b.append(it, 2) }
        series.cadence.values.forEach { b.append(it, 2) }
        series.mileSplitSeconds.forEach { b.append(it, 2) }
        series.pace.values.forEach { b.append(it, 2) }
        series.paddleStrokes.forEach { b.append(it, 2) }
        series.paddleFrequency.forEach { b.append(it, 2) }
        series.treadmillFrequency.forEach { b.append(it, 2) }
        series.speed.values.forEach { b.append(it, 2) }
        series.intervals.forEach { phase ->
            b.append(phase.stageType, 1)
            b.append(phase.repeatCount, 2)
            b.append(phase.values.size, 1)
            phase.values.forEach { b.append(it.type, 1); b.append(it.value, 4) }
        }
        return b.sized()
    }

    /**
     * A training record in the 118-byte "real time" layout (data type 0x0D unless given) for
     * [session]. That layout has no real-speed series and no interval phases; [actions] action
     * items of 6 bytes are appended after the series, as their layout is not decoded.
     */
    fun realTimeActivityRecord(session: TrainingSession, dataType: Int = 0x0D, actions: Int = 0): ByteArray {
        val s = session.summary
        val series = session.series
        val b = Buf(REAL_TIME_HEADER)
        b.recordHeader(dataType = dataType)
        b.u8(25, 0x20)
        b.dateTime(26, session.startLocal)
        b.u16(34, s.heartRateIntervalRaw)
        b.u8(36, if (session.connectedToApp) 1 else 0)
        b.u8(37, session.startType)
        b.u8(38, session.sport.idoCode)
        b.u32(42, s.steps)
        b.u32(46, s.durationSeconds)
        b.u32(50, s.calories)
        b.u32(54, s.distanceMeters)
        b.u8(58, s.heartRate.avg); b.u8(59, s.heartRate.max); b.u8(60, s.heartRate.min)
        b.u8(61, s.stepFrequency.avg); b.u8(62, s.stepFrequency.max)
        b.u8(63, s.strideLengthCm.avg); b.u8(64, s.strideLengthCm.max)
        b.u16(65, s.speedRaw.avg); b.u16(67, s.speedRaw.max)
        b.u16(69, s.kmPaceSeconds.avg); b.u16(71, s.kmPaceSeconds.fastest)
        b.u16(73, s.paceSpeedRaw.avg); b.u16(75, s.paceSpeedRaw.fastest)
        s.zoneTimes.asList.forEachIndexed { i, t -> b.u32(77 + 4 * i, t) }
        b.u8(97, s.trainingEffectRaw)
        b.u8(98, s.vo2Max)
        b.u16(107, series.minuteActivity.size)
        b.u16(109, series.kmSplitSeconds.size)
        b.u16(111, series.mileSplitSeconds.size)
        b.u16(113, series.pace.values.size)
        b.u16(115, series.cadence.values.size)
        b.u16(117, series.heartRate.values.size)
        b.u16(119, actions)
        b.u16(121, series.paddleStrokes.size)
        b.u16(123, series.paddleFrequency.size)
        b.u16(125, series.treadmillFrequency.size)
        b.u32(127, wallClock(session))

        series.heartRate.values.forEach { b.append(it, 1) }
        series.minuteActivity.forEach { b.append(it.steps, 2); b.append(it.calories, 2); b.append(it.distanceMeters, 2) }
        series.kmSplitSeconds.forEach { b.append(it, 2) }
        series.cadence.values.forEach { b.append(it, 2) }
        series.mileSplitSeconds.forEach { b.append(it, 2) }
        series.pace.values.forEach { b.append(it, 2) }
        series.paddleStrokes.forEach { b.append(it, 2) }
        series.paddleFrequency.forEach { b.append(it, 2) }
        series.treadmillFrequency.forEach { b.append(it, 2) }
        repeat(actions) { b.append(0x0102030405L + it, 6) }
        return b.sized()
    }

    /** The end stamp as the watch writes it: seconds since 1970 on its wall clock (local time read as UTC). */
    private fun wallClock(session: TrainingSession): Long = session.endEpochSecond?.let { it + session.utcOffsetSeconds } ?: 0

    /** One GPS item, in signed ten-thousandths of an arc minute ("units", 600_000 per degree). */
    sealed class GpsItem {
        data class Absolute(val latUnits: Long, val lonUnits: Long, val type: Int = 1) : GpsItem()

        /**
         * Offset from the most recent absolute point. Its direction bits are written as the watch
         * writes them: set for away from zero on the side of zero the axis was last on.
         */
        data class Offset(val dLatUnits: Long, val dLonUnits: Long, val type: Int = 2) : GpsItem()
    }

    /** A GPS record (data type 0x05) with explicit items. */
    fun gpsRecord(start: LocalDateTime, intervalSeconds: Int, items: List<GpsItem>, declaredItemBytes: Long? = null): ByteArray {
        val b = Buf(GPS_HEADER)
        b.recordHeader(dataType = 0x05)
        b.u8(25, 1)
        b.dateTime(26, start)
        b.u8(33, intervalSeconds)
        b.u16(34, items.size)
        var size = 0L
        var anchor = 0L to 0L
        var last = 0L to 0L
        fun away(d: Long, lastOnAxis: Long) = if (lastOnAxis < 0) d <= 0 else d >= 0
        for (item in items) {
            when (item) {
                is GpsItem.Absolute -> {
                    b.append(item.type, 1)
                    b.append(coordinateWord(item.lonUnits), 2); b.append(Math.abs(item.lonUnits) % 10_000L, 2)
                    b.append(coordinateWord(item.latUnits), 2); b.append(Math.abs(item.latUnits) % 10_000L, 2)
                    size += 9
                    anchor = item.latUnits to item.lonUnits
                    last = anchor
                }
                is GpsItem.Offset -> {
                    var flags = item.type
                    if (away(item.dLonUnits, last.second)) flags = flags or 0x40
                    if (away(item.dLatUnits, last.first)) flags = flags or 0x80
                    if (item.dLatUnits != 0L || item.dLonUnits != 0L) last = anchor.first + item.dLatUnits to anchor.second + item.dLonUnits
                    b.append(flags, 1)
                    b.append(Math.abs(item.dLonUnits), 2)
                    b.append(Math.abs(item.dLatUnits), 2)
                    size += 5
                }
            }
        }
        b.u32(36, declaredItemBytes ?: size)
        b.u16(16, items.size)
        return b.sized()
    }

    /** A GPS record for [track], whose points must lie on the ten-thousandth-minute grid. */
    fun gpsRecord(track: GpsTrack): ByteArray {
        val units = track.points.map { Math.round(it.latitude * 600_000) to Math.round(it.longitude * 600_000) }
        var anchor = units.firstOrNull()
        val items = units.mapIndexed { i, (lat, lon) ->
            val (aLat, aLon) = anchor!!
            if (i == 0 || Math.abs(lat - aLat) > 0xFFFF || Math.abs(lon - aLon) > 0xFFFF) {
                anchor = lat to lon
                GpsItem.Absolute(lat, lon)
            } else {
                GpsItem.Offset(lat - aLat, lon - aLon)
            }
        }
        val start = LocalDateTime.ofEpochSecond(track.startEpochSecond, 0, ZoneOffset.ofTotalSeconds(track.utcOffsetSeconds))
        return gpsRecord(start, track.intervalSeconds, items)
    }

    /**
     * A daily record (steps, heart rate, SpO2, stress, sleep): the 25-byte sync header with
     * head and detail sizes, then [head] and [detail].
     */
    fun dailyRecord(type: Int, head: ByteArray, detail: ByteArray, today: Int = 1, hasNext: Boolean = false): ByteArray {
        val b = Buf(25)
        b.recordHeader(dataType = type)
        b.u8(13, today)
        b.u16(18, head.size)
        b.u32(20, detail.size.toLong())
        b.u8(24, if (hasNext) 1 else 0)
        return b.bytes() + head + detail
    }

    /** Little-endian bytes from a list of (value, size) pairs. */
    fun le(vararg fields: Pair<Long, Int>): ByteArray =
        fields.flatMap { (v, size) -> (0 until size).map { ((v shr (8 * it)) and 0xFF).toByte() } }.toByteArray()

    /** Head of a steps record: version byte, date, two unknown bytes, minutes per item. */
    fun stepsHead(year: Int, month: Int, day: Int, interval: Int): ByteArray =
        le(0L to 1, year.toLong() to 2, month.toLong() to 1, day.toLong() to 1, 0L to 2, interval.toLong() to 1)

    /**
     * One 10-byte steps item: [activeCalories] at bytes 4..5, and at 8..9 the same kcal with a
     * [restingCalories] share added, as the real watch counts 16 kcal for an idle quarter hour.
     */
    fun stepsItem(steps: Int, activeMinutes: Int, distance: Int, activeCalories: Int, restingCalories: Int = 16): ByteArray =
        le(
            0L to 1, steps.toLong() to 2, activeMinutes.toLong() to 1, activeCalories.toLong() to 2,
            distance.toLong() to 2, (activeCalories + restingCalories).toLong() to 2,
        )

    /**
     * The today flag the round asks a type code with (section 6.3), written out here on its own
     * so the fixtures do not trust the code they test: 0 for workouts, tracks and the old sleep
     * code `0x09`, 1 for the daily types.
     */
    fun roundFlag(code: Int): Int = when (code) {
        0x04, 0x05, 0x06, 0x09 -> 0
        else -> 1
    }

    /** A steps record of [date]: the steps head with 15 minutes per item, then [items]. */
    fun stepsRecord(date: LocalDate, items: List<ByteArray>, today: Int = 0): ByteArray =
        dailyRecord(0x08, stepsHead(date.year, date.monthValue, date.dayOfMonth, 15), items.fold(ByteArray(0)) { all, item -> all + item }, today)

    /**
     * The 31-byte head of a heart-rate record (section 7.2): date, series start in seconds after
     * midnight, data type 1, the watch's [resting] heart rate, five zones of
     * `[lower bound][minutes LE16]`, the bytes of readings and the count of 4-byte marks after them.
     */
    fun heartRateHead(
        year: Int,
        month: Int,
        day: Int,
        startSecond: Long,
        readingBytes: Int,
        resting: Int = 0,
        zones: List<Pair<Int, Int>> = emptyList(),
        marks: Int = 0,
    ): ByteArray {
        val zoneBytes = (0 until 5).map { zones.getOrElse(it) { 0 to 0 } }.fold(ByteArray(0)) { all, (bound, minutes) -> all + le(bound.toLong() to 1, minutes.toLong() to 2) }
        return le(year.toLong() to 2, month.toLong() to 1, day.toLong() to 1, startSecond to 4, 1L to 1, resting.toLong() to 1) +
            zoneBytes + le(readingBytes.toLong() to 4, marks.toLong() to 2)
    }

    /** A heart-rate record of [date]: the series starts at midnight, one reading of [bpm] every minute; the watch's resting value is [resting]. */
    fun heartRateRecord(date: LocalDate, bpm: List<Int>, today: Int = 0, resting: Int = 0): ByteArray {
        val detail = bpm.flatMap { listOf(60.toByte(), it.toByte()) }.toByteArray()
        return dailyRecord(0x03, heartRateHead(date.year, date.monthValue, date.dayOfMonth, 0, detail.size, resting), detail, today)
    }

    /** The 13-byte head of an SpO2 or stress record (section 7.3): date, series start in minutes after midnight, data type 1, bytes of readings. */
    fun minuteSeriesHead(year: Int, month: Int, day: Int, startMinute: Long, readingBytes: Int): ByteArray =
        le(year.toLong() to 2, month.toLong() to 1, day.toLong() to 1, startMinute to 4, 1L to 1, readingBytes.toLong() to 4)

    /** An SpO2 (`0x01`) or stress (`0x02`) record whose head declares all of [detail] as readings. */
    fun minuteSeriesRecord(type: Int, year: Int, month: Int, day: Int, startMinute: Long, detail: ByteArray, today: Int = 1): ByteArray =
        dailyRecord(type, minuteSeriesHead(year, month, day, startMinute, detail.size), detail, today)

    /**
     * A pool-swim record (`0x06`) in Hub's layout: start, [version] (1 without
     * rests, 34-byte head; 2 with rests, 48-byte head), swimming type 1, the totals, and [laps] as
     * 15-byte items `(distance m, duration s, strokes, SWOLF)`; the lengths are the laps' count.
     */
    fun swimRecord(
        start: LocalDateTime,
        laps: List<List<Int>>,
        version: Int = 2,
        poolLength: Int = 25,
        kcal: Int = 120,
        restSeconds: Int = 0,
        today: Int = 0,
    ): ByteArray {
        val distance = laps.sumOf { it[0] }
        val duration = laps.sumOf { it[1] }
        val strokes = laps.sumOf { it[2] }
        val swolf = if (laps.isEmpty()) 0 else laps.sumOf { it[3] } / laps.size
        var head = le(start.year.toLong() to 2, start.monthValue.toLong() to 1, start.dayOfMonth.toLong() to 1, start.hour.toLong() to 1, start.minute.toLong() to 1, start.second.toLong() to 1) +
            le(version.toLong() to 1, 1L to 1, kcal.toLong() to 2, distance.toLong() to 2, distance.toLong() to 2, laps.size.toLong() to 2, duration.toLong() to 2) +
            le(swolf.toLong() to 2, strokes.toLong() to 2, 1L to 1, poolLength.toLong() to 2, 0L to 2, 0L to 2, (laps.size * 15L) to 4)
        if (version == 2) head += le((duration + restSeconds).toLong() to 2, restSeconds.toLong() to 2, 0L to 2) + ByteArray(8)
        val detail = laps.fold(ByteArray(0)) { all, (meters, seconds, strokesInLap, swolfOfLap) ->
            all + le(swolfOfLap.toLong() to 1, 1L to 1, strokesInLap.toLong() to 2, seconds.toLong() to 2, meters.toLong() to 2, 30L to 1, 0L to 2, 0L to 2, 0L to 2)
        }
        return dailyRecord(0x06, head, detail, today).also { it[16] = laps.size.toByte() }
    }

    /**
     * A sleep record (`0x07`) in the layout of the watch's stored nights (section 7.4): head
     * bytes 00 01, falling asleep and waking (year in two bytes, month, day, hour, minute), the
     * minutes in all, the awake, light, REM and deep minutes (two bytes each), the wake count and
     * 15 bytes not read, 40 bytes in all; the detail is [stages] as `[stage][minutes]` pairs
     * (1 awake, 2 light, 3 deep, 4 REM). The head's minutes are the stages' sums.
     */
    fun sleepRecord(asleep: LocalDateTime, stages: List<Pair<Int, Int>>, today: Int = 0): ByteArray {
        val total = stages.sumOf { it.second }
        val awake = asleep.plusMinutes(total.toLong())
        fun time(t: LocalDateTime) = le(t.year.toLong() to 2, t.monthValue.toLong() to 1, t.dayOfMonth.toLong() to 1, t.hour.toLong() to 1, t.minute.toLong() to 1)
        fun minutes(stage: Int) = stages.filter { it.first == stage }.sumOf { it.second }.toLong()
        val head = le(0L to 1, 1L to 1) + time(asleep) + time(awake) +
            le(total.toLong() to 2, minutes(1) to 2, minutes(2) to 2, minutes(4) to 2, minutes(3) to 2, 0L to 1) + ByteArray(15)
        val detail = stages.flatMap { (stage, length) -> listOf(stage.toByte(), length.toByte()) }.toByteArray()
        return dailyRecord(0x07, head, detail, today).also { record -> record[16] = stages.size.toByte() }
    }

    /** The watch's confirmation that a type was closed. */
    fun closeAnswer(type: Int, today: Int, sequence: Int = 0): V3Frame =
        V3Frame(V3Frame.FRAME_ID_SYNC, sequence, byteArrayOf(1, type.toByte(), today.toByte(), 0, 0))

    /**
     * Splits a record into sync frames: the first carries the 25-byte header and the first
     * content chunk with data start offset 0; each continuation repeats the header with the
     * offset of its content.
     */
    fun framesFor(record: ByteArray, contentPerFrame: Int = 180, firstSequence: Int = 0): List<V3Frame> {
        val header = record.copyOfRange(0, 25)
        val content = record.copyOfRange(25, record.size)
        val chunks = if (content.isEmpty()) listOf(ByteArray(0)) else content.asList().chunked(contentPerFrame).map { it.toByteArray() }
        var offset = 0
        return chunks.mapIndexed { i, chunk ->
            val h = header.copyOf()
            h[14] = (offset and 0xFF).toByte()
            h[15] = (offset shr 8).toByte()
            offset += chunk.size
            // Record coordinates start after the command byte; payload starts at record byte 11.
            V3Frame(V3Frame.FRAME_ID_SYNC, firstSequence + i, h.copyOfRange(11, 25) + chunk)
        }
    }

    /** DDDMM word with the hemisphere bit set for north and east. */
    private fun coordinateWord(units: Long): Long {
        val minutes = Math.abs(units) / 10_000L
        val word = (minutes / 60) * 100 + minutes % 60
        return if (units >= 0) word or 0x8000 else word
    }

    private class Buf(headerSize: Int) {
        private val header = ByteArray(headerSize)
        private val tail = mutableListOf<Byte>()

        fun recordHeader(dataType: Int) {
            byteArrayOf(0xDA.toByte(), 0xAD.toByte(), 0xDA.toByte(), 0xAD.toByte()).copyInto(header, 0)
            u8(4, 0x01)
            u16(7, 0x0004)
            u8(12, dataType)
        }

        fun u8(at: Int, v: Int) = put(at, v.toLong(), 1)
        fun u16(at: Int, v: Int) = put(at, v.toLong(), 2)
        fun u32(at: Int, v: Long) = put(at, v, 4)

        fun dateTime(at: Int, t: LocalDateTime) {
            u16(at, t.year); u8(at + 2, t.monthValue); u8(at + 3, t.dayOfMonth)
            u8(at + 4, t.hour); u8(at + 5, t.minute); u8(at + 6, t.second)
        }

        fun append(v: Int, size: Int) = append(v.toLong(), size)
        fun append(v: Long, size: Int) {
            for (i in 0 until size) tail += ((v shr (8 * i)) and 0xFF).toByte()
        }

        fun bytes(): ByteArray = header + tail.toByteArray()

        /** The record with the sync header's head and detail sizes filled in, as the watch sends it. */
        fun sized(): ByteArray {
            u16(18, header.size - 25)
            u32(20, tail.size.toLong())
            return bytes()
        }

        private fun put(at: Int, v: Long, size: Int) {
            for (i in 0 until size) header[at + i] = ((v shr (8 * i)) and 0xFF).toByte()
        }
    }
}

fun hex(text: String): ByteArray {
    val clean = text.lines().map { it.substringBefore('#') }.joinToString("").filter { !it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
