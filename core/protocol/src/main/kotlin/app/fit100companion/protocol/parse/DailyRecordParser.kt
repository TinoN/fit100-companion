package app.fit100companion.protocol.parse

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.HeartRateMark
import app.fit100companion.model.HeartRateZoneMinutes
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.SleepStage
import app.fit100companion.model.SleepStageKind
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TimedReading
import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.RecordFormatException
import java.time.DateTimeException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/** What one daily record holds; each health record fills only its own block. */
sealed interface DailyRecord {
    data class Activity(val day: DailyActivity) : DailyRecord
    /** [notes]: what the record held that does not agree with itself, for the sync log; the day is read regardless. */
    data class Health(val day: DailyHealth, val notes: List<String> = emptyList()) : DailyRecord

    /** The watch answered, but had nothing of this kind for the day. */
    data object Empty : DailyRecord
}

/**
 * Parses the watch's daily records: steps, heart rate, SpO2, stress and sleep.
 *
 * Every daily answer has the sync header (record coordinates, little-endian), then a summary
 * block ("head") and a detail block:
 * ```
 * 11 operation   12 data type   13 today flag   14..15 start offset   16..17 item count
 * 18..19 head size   20..23 detail size   24 has-next flag   25.. head, then detail
 * ```
 * Layouts inside head and detail (h = head offset; record offset = h + 25), as Decathlon's Hub
 * reads them:
 * ```
 * steps (0x08):   h1..2 year, h3 month, h4 day, h7 minutes per item
 *                 items of 10 bytes: 1..2 steps, 3 active minutes, 4..5 active kcal, 6..7 distance m,
 *                 8..9 kcal with the resting share (read only to tell a counted day from an empty one)
 * heart (0x03):   h0..1 year, h2 month, h3 day, h4..7 series start s after midnight, h8 data type,
 *                 h9 the watch's resting heart rate (0: none), h10..24 five zones of
 *                 [lower bound bpm][minutes LE16], h25..28 bytes of readings, h29..30 count of marks
 *                 detail: the readings [seconds since previous][bpm], then the marks [hour][minute][kind][bpm]
 * SpO2 (0x01), stress (0x02):
 *                 h0..1 year, h2 month, h3 day, h4..7 series start min after midnight, h8 data type,
 *                 h9..12 bytes of readings; detail [minutes since previous][value]
 * sleep (0x07):   h2..3 year, h4 month, h5 day, h6 hour, h7 minute of falling asleep,
 *                 h8..13 the same for waking, h14..15 minutes from falling asleep to waking,
 *                 h16..17 awake, h18..19 light, h20..21 REM, h22..23 deep minutes, h24 wake count,
 *                 h29 sleep score, h33 average heart rate asleep
 *                 items [stage][minutes] in the night's order: 1 awake, 2 light, 3 deep, 4 REM
 * ```
 * A step of 0xFF between two items means the slot had no reading (for heart rate it advances
 * the clock by 255 s). The steps, heart-rate and sleep layouts are confirmed by real records of a
 * Fit100 M (`docs/fit100-protocol.md` sections 7.1, 7.2 and 7.4), the SpO2 and stress layouts by
 * a few real readings.
 */
class DailyRecordParser {

    fun parse(record: ByteArray): DailyRecord {
        val r = LeReader(record)
        val header = SyncAnswerHeader.readComplete(record)
        if (header.detailSize == 0L) return DailyRecord.Empty
        val head = Block(r, CONTENT_START, header.headSize)
        val detail = Block(r, header.detailStart, header.detailSize.toInt())
        return when (val type = header.dataType) {
            TYPE_STEPS -> steps(head, detail)
            TYPE_HEART_RATE -> heartRate(head, detail)
            TYPE_SPO2 -> spo2(head, detail)
            TYPE_STRESS -> stress(head, detail)
            TYPE_SLEEP -> sleep(head, detail)
            else -> throw RecordFormatException("not a daily record type: 0x%02x".format(type))
        }
    }

    private fun steps(head: Block, detail: Block): DailyRecord {
        val date = date(head, 1)
        val interval = head.u8(7, "item interval")
        if (interval == 0) return DailyRecord.Empty
        if (detail.size % STEP_ITEM_SIZE != 0) throw RecordFormatException("step items: ${detail.size} bytes is not a multiple of $STEP_ITEM_SIZE")
        val items = ArrayList<MinuteActivity>()
        var activeMinutes = 0L
        var counted = false
        for (at in 0 until detail.size step STEP_ITEM_SIZE) {
            items += MinuteActivity(
                steps = detail.u16(at + 1, "item steps"),
                // The active kcal the watch shows, not bytes 8..9: those add a resting share that
                // grows with the clock, worn or not (650 kcal by 10:07 on a watch that never moved).
                calories = detail.u16(at + 4, "item active calories"),
                distanceMeters = detail.u16(at + 6, "item distance"),
            )
            activeMinutes += detail.u8(at + 3, "item active minutes")
            counted = counted || detail.u16(at + 8, "item calories with resting share") != 0
        }
        // A day the watch counted, if only its resting share, is a day of zero activity: saved, so it
        // replaces what an earlier decode stored for that date.
        if (!counted && items.all { it.steps == 0 && it.calories == 0 && it.distanceMeters == 0 }) return DailyRecord.Empty
        return DailyRecord.Activity(
            DailyActivity(
                date = date.toString(),
                steps = items.sumOf { it.steps.toLong() },
                calories = items.sumOf { it.calories.toLong() },
                distanceMeters = items.sumOf { it.distanceMeters.toLong() },
                activeSeconds = activeMinutes * 60,
                itemIntervalMinutes = interval,
                items = items,
            ),
        )
    }

    /**
     * The day's heart rate. The resting value is the watch's own (h9), the one its heart-rate
     * screen shows, never one of ours; 0 there means the watch gave none. The readings are the
     * block the head declares (h25..28), so the marks after them (h29..30) are never read as readings.
     */
    private fun heartRate(head: Block, detail: Block): DailyRecord {
        val date = date(head, 0)
        val start = head.u32(4, "series start")
        val readingBytes = head.u32(25, "reading bytes")
        val markCount = head.u16(29, "mark count")
        if (readingBytes + markCount.toLong() * HEART_RATE_MARK_SIZE > detail.size) {
            throw RecordFormatException("heart rate: $readingBytes reading bytes and $markCount mark(s) do not fit the detail of ${detail.size}")
        }
        val samples = series(detail, readingBytes.toInt()).map { (step, bpm) -> TimedReading((start + step).toInt(), bpm) }.filter { it.value in HEART_RATE_RANGE }
        if (samples.isEmpty()) return DailyRecord.Empty
        val marks = (0 until markCount).map { i ->
            val at = readingBytes.toInt() + i * HEART_RATE_MARK_SIZE
            HeartRateMark(detail.u8(at, "mark hour") * 60 + detail.u8(at + 1, "mark minute"), detail.u8(at + 2, "mark kind"), detail.u8(at + 3, "mark bpm"))
        }
        val zones = (0 until HEART_RATE_ZONES).map { i -> HeartRateZoneMinutes(head.u8(10 + i * 3, "zone bound"), head.u16(11 + i * 3, "zone minutes")) }
        val readings = samples.map { it.value }
        val heartRate = DailyHeartRate(
            restingBpm = head.u8(9, "resting heart rate").takeIf { it in HEART_RATE_RANGE },
            minBpm = readings.min(),
            maxBpm = readings.max(),
            readings = readings.size,
            zoneMinutes = zones.takeIf { z -> z.any { it.lowerBoundBpm != 0 } }.orEmpty(),
            samples = samples,
            marks = marks,
        )
        return DailyRecord.Health(DailyHealth(date.toString(), heartRate = heartRate))
    }

    private fun spo2(head: Block, detail: Block): DailyRecord {
        val date = date(head, 0)
        val samples = minuteSeries(head, detail).filter { it.value in SPO2_RANGE }
        if (samples.isEmpty()) return DailyRecord.Empty
        val readings = samples.map { it.value }
        return DailyRecord.Health(DailyHealth(date.toString(), spo2 = DailySpo2(readings.last(), readings.min(), readings.max(), readings.size, samples)))
    }

    private fun stress(head: Block, detail: Block): DailyRecord {
        val date = date(head, 0)
        val samples = minuteSeries(head, detail).filter { it.value in STRESS_RANGE }
        if (samples.isEmpty()) return DailyRecord.Empty
        val readings = samples.map { it.value }
        val average = Math.round(readings.average()).toInt()
        return DailyRecord.Health(DailyHealth(date.toString(), stress = DailyStress(average, readings.min(), readings.max(), readings.size, samples)))
    }

    /** The SpO2 or stress series: minute steps from h4..7, bounded by the block the head declares (h9..12). */
    private fun minuteSeries(head: Block, detail: Block): List<TimedReading> {
        val start = head.u32(4, "series start")
        val size = head.u32(9, "reading bytes")
        if (size > detail.size) throw RecordFormatException("series: the head declares $size reading bytes, the detail has ${detail.size}")
        return series(detail, size.toInt()).map { (step, value) -> TimedReading(((start + step) * 60).toInt(), value) }
    }

    /**
     * One night, stored under the day the user woke up ([DailyHealth.sleep] is the night that
     * ended that morning). The head gives the times, the minutes per stage and the watch's own
     * score; the detail gives the stages in order. As in the watch's own app, a stage code it does
     * not know reads as [SleepStageKind.OTHER], and stages that do not add up to the head do not
     * hide the night: the head's minutes are shown, and the mismatch goes into the sync log.
     */
    private fun sleep(head: Block, detail: Block): DailyRecord {
        val asleep = dateTime(head, 2, "falling asleep")
        val awake = dateTime(head, 8, "waking")
        if (!awake.isAfter(asleep)) throw RecordFormatException("sleep: waking $awake is not after falling asleep $asleep")
        val total = head.u16(14, "sleep minutes")
        val headMinutes = mapOf(
            SleepStageKind.AWAKE to head.u16(16, "awake minutes"),
            SleepStageKind.LIGHT to head.u16(18, "light minutes"),
            SleepStageKind.REM to head.u16(20, "REM minutes"),
            SleepStageKind.DEEP to head.u16(22, "deep minutes"),
        )
        if (detail.size % 2 != 0) throw RecordFormatException("sleep items: odd detail size ${detail.size}")
        val stages = (0 until detail.size step 2).map { at ->
            SleepStage(STAGES[detail.u8(at, "sleep stage")] ?: SleepStageKind.OTHER, detail.u8(at + 1, "sleep minutes"))
        }
        if (stages.isEmpty() || total == 0) return DailyRecord.Empty
        val notes = mutableListOf<String>()
        val unknown = (0 until detail.size step 2).map { detail.u8(it) }.filter { it !in STAGES }.distinct()
        if (unknown.isNotEmpty()) notes += "sleep: stage code(s) ${unknown.joinToString()} read as other"
        val detailMinutes = headMinutes.keys.associateWith { kind -> stages.filter { it.kind == kind }.sumOf { it.minutes } }
        val detailTotal = stages.sumOf { it.minutes }
        if (detailTotal != total || detailMinutes != headMinutes) {
            notes += "sleep: the stages add up to $detailMinutes ($detailTotal min), the head says $headMinutes ($total min); the head's minutes are shown"
        }
        val date = awake.toLocalDate()
        val summary = SleepSummary(
            fallAsleepMinuteOfDay = Duration.between(date.minusDays(1).atStartOfDay(), asleep).toMinutes().toInt(),
            wakeUpMinuteOfDay = Duration.between(date.atStartOfDay(), awake).toMinutes().toInt(),
            deepMinutes = headMinutes.getValue(SleepStageKind.DEEP),
            lightMinutes = headMinutes.getValue(SleepStageKind.LIGHT),
            remMinutes = headMinutes.getValue(SleepStageKind.REM),
            awakeMinutes = headMinutes.getValue(SleepStageKind.AWAKE),
            stages = stages,
            score = head.u8(29, "sleep score").takeIf { it in 1..100 },
            wakeCount = head.u8(24, "wake count"),
            averageHeartRate = head.u8(33, "average heart rate asleep").takeIf { it in HEART_RATE_RANGE },
        )
        return DailyRecord.Health(DailyHealth(date.toString(), sleep = summary), notes)
    }

    /**
     * The first [size] bytes of [detail] as `[step][value]` items; returns (offset in steps from
     * the series start, value) for real readings.
     */
    private fun series(detail: Block, size: Int): List<Pair<Long, Int>> {
        if (size % 2 != 0) throw RecordFormatException("series items: odd size $size")
        var clock = 0L
        val out = ArrayList<Pair<Long, Int>>(size / 2)
        for (at in 0 until size step 2) {
            val step = detail.u8(at, "series step")
            clock += step
            if (step != NO_READING) out += clock to detail.u8(at + 1, "series value")
        }
        return out
    }

    private fun dateTime(head: Block, at: Int, field: String): LocalDateTime = try {
        LocalDateTime.of(head.u16(at, "$field year"), head.u8(at + 2, "$field month"), head.u8(at + 3, "$field day"), head.u8(at + 4, "$field hour"), head.u8(at + 5, "$field minute"))
    } catch (e: DateTimeException) {
        throw RecordFormatException("invalid $field time: ${e.message}")
    }

    private fun date(head: Block, at: Int): LocalDate = try {
        LocalDate.of(head.u16(at, "year"), head.u8(at + 2, "month"), head.u8(at + 3, "day"))
    } catch (e: DateTimeException) {
        throw RecordFormatException("invalid date: ${e.message}")
    }

    /** A bounded window of the record, so a field can never be read from the wrong block. */
    private class Block(private val r: LeReader, private val start: Int, val size: Int) {
        fun u8(at: Int, field: String = "byte"): Int = r.u8(check(at, 1, field), field)
        fun u16(at: Int, field: String = "u16"): Int = r.u16(check(at, 2, field), field)
        fun u32(at: Int, field: String = "u32"): Long = r.u32(check(at, 4, field), field)

        private fun check(at: Int, length: Int, field: String): Int {
            if (at < 0 || at + length > size) throw RecordFormatException("$field at $at needs $length byte(s), block has $size")
            return start + at
        }
    }

    companion object {
        const val CONTENT_START = SyncRecordAssembler.CONTENT_START

        const val TYPE_SPO2 = 0x01
        const val TYPE_STRESS = 0x02
        const val TYPE_HEART_RATE = 0x03
        const val TYPE_STEPS = 0x08
        const val TYPE_SLEEP = 0x07

        /**
         * Raised whenever a change here changes what a kept daily record decodes to, so the app
         * decodes the kept daily records again once and the saved days and nights follow.
         * 2: calories are the active kcal (item bytes 4..5), not the kcal with the resting share.
         * 3: sleep is read as `0x07`, from its head and stages; heart rate and SpO2 count their readings.
         * 4: the watch's own resting heart rate, its zone minutes and the timed readings; series
         *    bounded by their declared size; a night whose stages disagree with its head is read;
         *    the sleep score, wake count and average heart rate asleep.
         */
        const val DAILY_DECODE_VERSION = 4

        private const val STEP_ITEM_SIZE = 10
        private const val NO_READING = 0xFF
        private const val HEART_RATE_MARK_SIZE = 4
        private const val HEART_RATE_ZONES = 5

        /** The detail's stage codes. */
        private val STAGES = mapOf(1 to SleepStageKind.AWAKE, 2 to SleepStageKind.LIGHT, 3 to SleepStageKind.DEEP, 4 to SleepStageKind.REM)
        private val HEART_RATE_RANGE = 25..250
        private val SPO2_RANGE = 50..100
        private val STRESS_RANGE = 1..100
    }
}
