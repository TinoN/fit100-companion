package app.fit100companion.protocol.parse

import app.fit100companion.model.HeartRateMark
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.SleepStage
import app.fit100companion.model.SleepStageKind
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TimedReading
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.RecordFixtures.dailyRecord
import app.fit100companion.protocol.RecordFixtures.heartRateHead
import app.fit100companion.protocol.RecordFixtures.le
import app.fit100companion.protocol.RecordFixtures.minuteSeriesHead
import app.fit100companion.protocol.RecordFixtures.minuteSeriesRecord
import app.fit100companion.protocol.RecordFixtures.sleepRecord
import app.fit100companion.protocol.RecordFixtures.stepsHead
import app.fit100companion.protocol.RecordFixtures.stepsItem
import app.fit100companion.protocol.frame.RecordFormatException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import java.time.LocalDateTime

class DailyRecordParserTest {
    private val parser = DailyRecordParser()

    private fun pairs(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    @Test
    fun `steps are summed per interval and the items kept`() {
        val detail = stepsItem(0, 0, 0, 0) + stepsItem(40, 1, 30, 2) + stepsItem(66, 2, 48, 3)
        val record = dailyRecord(0x08, stepsHead(2015, 11, 14, 15), detail)
        val day = assertIs<DailyRecord.Activity>(parser.parse(record)).day
        assertEquals("2015-11-14", day.date)
        assertEquals(106, day.steps)
        assertEquals(78, day.distanceMeters)
        assertEquals(5, day.calories)
        assertEquals(180, day.activeSeconds)
        assertEquals(15, day.itemIntervalMinutes)
        assertEquals(listOf(MinuteActivity(0, 0, 0), MinuteActivity(40, 2, 30), MinuteActivity(66, 3, 48)), day.items)
    }

    @Test
    fun `a watch just put on and not moved counts the active kcal it shows, not its resting share`() {
        // The synthetic steps record of 2015-11-16 10:07: worn since midnight, not moved yet.
        val day = assertIs<DailyRecord.Activity>(parser.parse(SyntheticRecords.steps1007Today)).day
        assertEquals("2015-11-16", day.date)
        assertEquals(0, day.steps)
        assertEquals(0, day.distanceMeters)
        assertEquals(2, day.calories, "the active kcal of h26..29, not the 658 with the resting share of h12..15")
        assertEquals(41, day.items.size)
    }

    @Test
    fun `a day of activity keeps its steps and distance and counts its active kcal`() {
        // Two synthetic steps records of 2015-11-15, read against their head totals h8..19 and h26..29.
        val afternoon = assertIs<DailyRecord.Activity>(parser.parse(SyntheticRecords.steps1720)).day
        assertEquals(listOf(6187L, 4556L, 252L), listOf(afternoon.steps, afternoon.distanceMeters, afternoon.calories), "17:20, not 1372 kcal")
        val evening = assertIs<DailyRecord.Activity>(parser.parse(SyntheticRecords.steps1903)).day
        assertEquals(listOf(7447L, 5519L, 309L), listOf(evening.steps, evening.distanceMeters, evening.calories), "19:03, not 1541 kcal")
    }

    @Test
    fun `a day the watch counted nothing for is empty`() {
        assertEquals(DailyRecord.Empty, parser.parse(dailyRecord(0x08, stepsHead(2015, 11, 14, 15), stepsItem(0, 0, 0, 0, restingCalories = 0))))
        assertEquals(DailyRecord.Empty, parser.parse(dailyRecord(0x08, stepsHead(2015, 11, 14, 15), ByteArray(0))), "no detail at all")
    }

    @Test
    fun `a day with only the resting share is a day of zero activity, not an empty one`() {
        val day = assertIs<DailyRecord.Activity>(parser.parse(dailyRecord(0x08, stepsHead(2015, 11, 14, 15), stepsItem(0, 0, 0, 0) + stepsItem(0, 0, 0, 0)))).day
        assertEquals(listOf(0L, 0L, 0L, 0L), listOf(day.steps, day.calories, day.distanceMeters, day.activeSeconds))
    }

    @Test
    fun `heart rate gives min, max, the watch's own resting value and the timed readings`() {
        // 20 readings 60..79 every 4 minutes from 01:00, one empty slot, one implausible zero.
        val detail = pairs(*((0 until 20).flatMap { listOf(240, 60 + it) }.toIntArray() + intArrayOf(0xFF, 0, 30, 0)))
        val head = heartRateHead(2015, 11, 14, 3600, detail.size, resting = 57, zones = listOf(60 to 120, 139 to 16, 152 to 7, 165 to 3, 178 to 0))
        val health = assertIs<DailyRecord.Health>(parser.parse(dailyRecord(0x03, head, detail))).day
        assertEquals("2015-11-14", health.date)
        val hr = health.heartRate!!
        assertEquals(listOf(57, 60, 79, 20), listOf(hr.restingBpm, hr.minBpm, hr.maxBpm, hr.readings), "resting is the head's value, not one of the readings")
        assertEquals(TimedReading(3600 + 240, 60), hr.samples.first())
        assertEquals(TimedReading(3600 + 20 * 240, 79), hr.samples.last())
        assertEquals(listOf(120, 16, 7, 3, 0), hr.zoneMinutes.map { it.minutes })
        assertEquals(listOf(60, 139, 152, 165, 178), hr.zoneMinutes.map { it.lowerBoundBpm })
    }

    @Test
    fun `a day the watch gave no resting value for shows none, not an estimate`() {
        val detail = pairs(60, 70, 60, 80)
        val health = assertIs<DailyRecord.Health>(parser.parse(dailyRecord(0x03, heartRateHead(2015, 11, 17, 0, detail.size, resting = 0), detail))).day
        assertEquals(null, health.heartRate!!.restingBpm)
        assertEquals(listOf(70, 80), listOf(health.heartRate!!.minBpm, health.heartRate!!.maxBpm))
    }

    @Test
    fun `the resting heart rate is the watch's own value on its records`() {
        // r34 of the synthetic records: 58 on 2015-11-18, and on 2015-11-15 66 at 17:20 and 61 at 19:03,
        // as the watch revises it through the day; never one of the readings or an estimate from them.
        val day18 = assertIs<DailyRecord.Health>(parser.parse(SyntheticBacklog.heartRate1557)).day
        assertEquals("2015-11-18", day18.date)
        assertEquals(58, day18.heartRate!!.restingBpm)
        assertEquals(66, assertIs<DailyRecord.Health>(parser.parse(SyntheticRecords.heartRate1720)).day.heartRate!!.restingBpm)
        assertEquals(61, assertIs<DailyRecord.Health>(parser.parse(SyntheticRecords.heartRate1903)).day.heartRate!!.restingBpm)
        val hr = day18.heartRate!!
        assertEquals(listOf(60 to 70, 139 to 14, 152 to 9, 165 to 4, 178 to 0), hr.zoneMinutes.map { it.lowerBoundBpm to it.minutes })
        assertEquals(hr.readings, hr.samples.size)
        assertEquals(TimedReading(433, 66), hr.samples.first(), "the first reading at the series start, 00:07:13")
        assertTrue(hr.samples.zipWithNext().all { (a, b) -> a.secondOfDay < b.secondOfDay }, "in time order")
        assertTrue(hr.marks.isEmpty())
    }

    @Test
    fun `the heart-rate marks after the readings are never read as readings`() {
        val readings = pairs(60, 70, 60, 72)
        val marks = pairs(14, 30, 1, 150, 3, 5, 2, 40)
        val head = heartRateHead(2015, 11, 14, 0, readings.size, resting = 55, marks = 2)
        val hr = assertIs<DailyRecord.Health>(parser.parse(dailyRecord(0x03, head, readings + marks))).day.heartRate!!
        assertEquals(listOf(2, 70, 72), listOf(hr.readings, hr.minBpm, hr.maxBpm), "not 40 or 150")
        assertEquals(listOf(HeartRateMark(14 * 60 + 30, 1, 150), HeartRateMark(3 * 60 + 5, 2, 40)), hr.marks)
        assertFailsWith<RecordFormatException>("marks beyond the detail") {
            parser.parse(dailyRecord(0x03, heartRateHead(2015, 11, 14, 0, readings.size, marks = 3), readings + marks))
        }
    }

    @Test
    fun `spo2 keeps the latest reading, the range and the timed readings`() {
        val record = minuteSeriesRecord(0x01, 2015, 11, 14, 60, pairs(30, 97, 0xFF, 0, 30, 94, 30, 98, 30, 96))
        val spo2 = assertIs<DailyRecord.Health>(parser.parse(record)).day.spo2!!
        assertEquals(listOf(96, 94, 98, 4), listOf(spo2.latestPercent, spo2.minPercent, spo2.maxPercent, spo2.readings))
        assertEquals(TimedReading(90 * 60, 97), spo2.samples.first())
        assertEquals(TimedReading((90 + 255 + 90) * 60, 96), spo2.samples.last())
    }

    @Test
    fun `stress averages the day and keeps the timed readings, read only as far as the head declares`() {
        val detail = pairs(10, 20, 10, 40, 10, 0, 10, 61)
        val stress = assertIs<DailyRecord.Health>(parser.parse(minuteSeriesRecord(0x02, 2015, 11, 14, 0, detail))).day.stress!!
        assertEquals(listOf(40, 20, 61, 3), listOf(stress.average, stress.min, stress.max, stress.readings))
        assertEquals(listOf(TimedReading(600, 20), TimedReading(1200, 40), TimedReading(2400, 61)), stress.samples)
        val shorter = dailyRecord(0x02, minuteSeriesHead(2015, 11, 14, 0, 4), detail)
        assertEquals(listOf(20, 40), assertIs<DailyRecord.Health>(parser.parse(shorter)).day.stress!!.samples.map { it.value })
    }

    @Test
    fun `the night of 2015-11-16 reads as asleep 22-58, awake 08-04, with its 28 stages`() {
        // A stored night, as the watch answers `00 07 00 00 00`.
        val health = assertIs<DailyRecord.Health>(parser.parse(SyntheticBacklog.storedNight1116)).day
        assertEquals("2015-11-17", health.date, "stored under the morning it ended")
        val night = health.sleep!!
        assertEquals(22 * 60 + 58, night.fallAsleepMinuteOfDay)
        assertEquals(8 * 60 + 4, night.wakeUpMinuteOfDay)
        assertEquals(listOf(93, 392, 61, 0), listOf(night.deepMinutes, night.lightMinutes, night.remMinutes, night.awakeMinutes), "deep, light, REM, awake: the head's minutes")
        assertEquals(546, night.asleepMinutes, "22:58 to 08:04, the head's 546 minutes")
        assertEquals(28, night.stages.size, "the head's item count")
        val (light, deep, rem) = Triple(SleepStageKind.LIGHT, SleepStageKind.DEEP, SleepStageKind.REM)
        assertEquals(
            listOf(light to 28, deep to 22, light to 19, rem to 8, light to 28, deep to 23, light to 33, rem to 5, light to 30, deep to 12),
            night.stages.take(10).map { it.kind to it.minutes },
        )
        assertEquals(SleepStage(rem, 8), night.stages.last())
        assertEquals(546, night.stages.sumOf { it.minutes }, "the stages add up to the night")
        assertEquals(listOf(81, 0, 53), listOf(night.score, night.wakeCount, night.averageHeartRate), "the watch's sleep score, wake count and average heart rate asleep")
    }

    @Test
    fun `a night is read from its head and stages and dated by the morning it ends`() {
        // Fell asleep 2015-11-13 23:10, then 15 awake, 200 light, 90 deep, 60 REM, 5 awake.
        val record = sleepRecord(LocalDateTime.of(2015, 11, 13, 23, 10), listOf(1 to 15, 2 to 200, 3 to 90, 4 to 60, 1 to 5))
        val health = assertIs<DailyRecord.Health>(parser.parse(record)).day
        assertEquals("2015-11-14", health.date)
        val stages = listOf(
            SleepStage(SleepStageKind.AWAKE, 15), SleepStage(SleepStageKind.LIGHT, 200), SleepStage(SleepStageKind.DEEP, 90),
            SleepStage(SleepStageKind.REM, 60), SleepStage(SleepStageKind.AWAKE, 5),
        )
        assertEquals(
            SleepSummary(fallAsleepMinuteOfDay = 23 * 60 + 10, wakeUpMinuteOfDay = 5 * 60 + 20, deepMinutes = 90, lightMinutes = 200, remMinutes = 60, awakeMinutes = 20, stages = stages, wakeCount = 0),
            health.sleep,
        )
        // A night begun after midnight counts from the midnight before the day it ends, too.
        val late = assertIs<DailyRecord.Health>(parser.parse(sleepRecord(LocalDateTime.of(2015, 11, 14, 0, 30), listOf(2 to 150, 3 to 150)))).day
        assertEquals("2015-11-14", late.date)
        assertEquals(24 * 60 + 30, late.sleep!!.fallAsleepMinuteOfDay)
    }

    @Test
    fun `a night whose stages disagree with its head is read with the head's minutes, the mismatch noted`() {
        val record = sleepRecord(LocalDateTime.of(2015, 11, 13, 23, 10), listOf(2 to 200, 3 to 90))
        // The head says 300 minutes, 10 more than the stages.
        val longer = record.copyOf().also { it[25 + 14] = (300 and 0xFF).toByte(); it[25 + 15] = 1 }
        val read = assertIs<DailyRecord.Health>(parser.parse(longer))
        assertEquals(listOf(200, 90), listOf(read.day.sleep!!.lightMinutes, read.day.sleep!!.deepMinutes))
        assertTrue(read.notes.single().contains("the head says"))
        // Deep and light swapped in the head: the night is shown as the head says.
        val swapped = record.copyOf().also { it[25 + 18] = 90; it[25 + 19] = 0; it[25 + 22] = 200.toByte(); it[25 + 23] = 0 }
        val night = assertIs<DailyRecord.Health>(parser.parse(swapped)).day.sleep!!
        assertEquals(listOf(90, 200), listOf(night.lightMinutes, night.deepMinutes))
    }

    @Test
    fun `a night with a stage code outside 1 to 4 is read, the stage as other`() {
        val record = sleepRecord(LocalDateTime.of(2015, 11, 13, 23, 0), listOf(2 to 100, 5 to 10, 3 to 60))
        val read = assertIs<DailyRecord.Health>(parser.parse(record))
        val night = read.day.sleep!!
        assertEquals(listOf(SleepStageKind.LIGHT, SleepStageKind.OTHER, SleepStageKind.DEEP), night.stages.map { it.kind })
        assertEquals("2015-11-14", read.day.date)
        assertEquals(listOf("sleep: stage code(s) 5 read as other"), read.notes, "the known stages agree with the head")
    }

    @Test
    fun `the stored day of 2015-11-15 reads as the whole day the head counts`() {
        // A past day, as the watch answers `00 08 00 00 00`: 24 hours of quarter hours.
        val day = assertIs<DailyRecord.Activity>(parser.parse(SyntheticBacklog.storedSteps1115)).day
        assertEquals("2015-11-15", day.date)
        assertEquals(96, day.items.size)
        assertEquals(listOf(7710L, 5702L, 311L, 53L * 60), listOf(day.steps, day.distanceMeters, day.calories, day.activeSeconds), "the head's own totals h8..11 and h16..19")
        val partial = assertIs<DailyRecord.Activity>(parser.parse(SyntheticRecords.steps1903)).day
        assertTrue(day.steps > partial.steps && day.items.size > partial.items.size, "the final day holds more than the 19:03 snapshot of it")
    }

    @Test
    fun `malformed daily records are rejected`() {
        val head = le(2015L to 2, 11L to 1, 14L to 1, 0L to 2)
        assertFailsWith<RecordFormatException>("detail beyond the record") {
            parser.parse(dailyRecord(0x02, head, pairs(10, 20)).let { it.copyOf(it.size - 1) })
        }
        assertFailsWith<RecordFormatException>("odd series") { parser.parse(minuteSeriesRecord(0x02, 2015, 11, 14, 0, pairs(10, 20, 10))) }
        assertFailsWith<RecordFormatException>("series beyond the detail") { parser.parse(dailyRecord(0x02, minuteSeriesHead(2015, 11, 14, 0, 6), pairs(10, 20))) }
        assertFailsWith<RecordFormatException>("bad date") { parser.parse(minuteSeriesRecord(0x02, 2015, 13, 1, 0, pairs(10, 20))) }
        assertFailsWith<RecordFormatException>("head too short for the declared size") { parser.parse(dailyRecord(0x02, head, pairs(10, 20))) }
        assertFailsWith<RecordFormatException>("the old sleep code is no daily type") { parser.parse(dailyRecord(0x09, head, pairs(2, 10))) }
        assertFailsWith<RecordFormatException>("head too short") { parser.parse(dailyRecord(0x08, le(0L to 1), stepsItem(1, 0, 0, 0))) }
        assertFailsWith<RecordFormatException>("not a daily type") { parser.parse(dailyRecord(0x05, head, pairs(1, 2))) }
    }
}
