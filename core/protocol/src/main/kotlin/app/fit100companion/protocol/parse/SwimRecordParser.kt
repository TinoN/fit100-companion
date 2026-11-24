package app.fit100companion.protocol.parse

import app.fit100companion.model.AvgFastest
import app.fit100companion.model.AvgMax
import app.fit100companion.model.HeartRateStats
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.model.PoolSwim
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SessionSummary
import app.fit100companion.model.SwimLap
import app.fit100companion.model.TrainingSession
import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.RecordFormatException
import java.time.ZoneId

/**
 * Parses the watch's pool-swim record (data type `0x06`) into a pool-swimming session, as
 * Decathlon's Hub turns it into a swimming activity. Record offsets:
 * ```
 * 25..31 start: year (2), month, day, hour, minute, second
 * 32 version (1: no rests, 34-byte head; 2: with rests, 48-byte head)   33 swimming type
 * 34..35 kcal   36..37 distance m   38..39 confirmed distance m   40..41 lengths
 * 42..43 duration s   44..45 average SWOLF   46..47 total strokes   48 stroke style
 * 49..50 pool length m   51..52 average pace   53..54 average stroke frequency   55..58 lap bytes
 * version 2 only: 59..60 whole duration s, 61..62 rest s, 63..64 pool length hundredths, 65..72 reserved
 * laps of 15 bytes from the detail start: 0 SWOLF, 1 stroke style, 2..3 strokes, 4..5 duration s,
 * 6..7 distance m, 8 stroke frequency, 9..10 pace, 11..12 stop s, 13..14 difference
 * ```
 * The watch's only swim answer so far was empty (version 2, all zero), so the layout comes from
 * Hub alone. An empty answer (no detail and no start, [SyncAnswerHeader.holdsNoSession]) is no
 * swim; callers check for it first. A swim without laps but with a start is a swim.
 */
class SwimRecordParser(
    private val sportCatalog: IdoSportCatalog = IdoSportCatalog.Default,
) {
    /** @param zone the zone the watch clock was set to, which turns the local start into an instant. */
    fun parse(record: ByteArray, zone: ZoneId): TrainingSession {
        val r = LeReader(record)
        RecordChecks.header(r, PoolSwim.DATA_TYPE)
        val header = SyncAnswerHeader.readComplete(record)
        val version = r.u8(VERSION, "swim version")
        val headSize = when (version) {
            1 -> HEAD_WITHOUT_RESTS
            2 -> HEAD_WITH_RESTS
            else -> throw RecordFormatException("pool swim version $version has no known layout")
        }
        if (header.headSize < headSize) throw RecordFormatException("pool swim version $version needs a head of $headSize bytes, has ${header.headSize}")
        val startLocal = RecordChecks.localDateTime(r, START)
        if (startLocal.year !in YEARS) throw RecordFormatException("implausible pool swim: start year ${startLocal.year}")
        val start = startLocal.atZone(zone)
        val duration = r.u16(42, "duration")
        val withRests = version == 2
        val total = if (withRests) r.u16(59, "whole duration") else null
        val lapBytes = r.u32(55, "lap bytes")
        if (lapBytes % LAP_SIZE != 0L || lapBytes > header.detailSize) {
            throw RecordFormatException("pool swim: $lapBytes lap bytes are not whole laps of $LAP_SIZE within the detail of ${header.detailSize}")
        }
        val laps = (0 until (lapBytes / LAP_SIZE).toInt()).map { i ->
            val at = header.detailStart + i * LAP_SIZE
            SwimLap(
                swolf = r.u8(at, "lap SWOLF"),
                strokeStyle = r.u8(at + 1, "lap stroke style"),
                strokes = r.u16(at + 2, "lap strokes"),
                durationSeconds = r.u16(at + 4, "lap duration"),
                distanceMeters = r.u16(at + 6, "lap distance"),
                strokeFrequencyRaw = r.u8(at + 8, "lap stroke frequency"),
                paceRaw = r.u16(at + 9, "lap pace"),
                stopSeconds = r.u16(at + 11, "lap stop time"),
                differenceRaw = r.u16(at + 13, "lap difference time"),
            )
        }
        val swim = PoolSwim(
            swimType = r.u8(33, "swimming type"),
            poolLengthMeters = r.u16(49, "pool length"),
            poolLengthHundredths = if (withRests) r.u16(63, "pool length hundredths") else 0,
            lengths = r.u16(40, "lengths"),
            confirmedDistanceMeters = r.u16(38, "confirmed distance"),
            totalStrokes = r.u16(46, "total strokes"),
            strokeStyle = r.u8(48, "stroke style"),
            averageSwolf = r.u16(44, "average SWOLF"),
            averagePaceRaw = r.u16(51, "average pace"),
            averageStrokeFrequencyRaw = r.u16(53, "average stroke frequency"),
            totalSeconds = total,
            restSeconds = if (withRests) r.u16(61, "rest") else null,
            laps = laps,
        )
        val startEpoch = start.toEpochSecond()
        return TrainingSession(
            id = TrainingSession.idFor(startEpoch),
            startEpochSecond = startEpoch,
            utcOffsetSeconds = start.offset.totalSeconds,
            endEpochSecond = total?.takeIf { it > 0 }?.let { startEpoch + it },
            sport = sportCatalog.resolve(POOL_SWIMMING_CODE),
            startType = 0,
            connectedToApp = false,
            summary = SessionSummary(
                durationSeconds = duration.toLong(),
                distanceMeters = r.u16(36, "distance").toLong(),
                steps = 0,
                calories = r.u16(34, "kcal").toLong(),
                heartRate = HeartRateStats(0, 0, 0),
                heartRateIntervalRaw = 0,
                stepFrequency = AvgMax(0, 0),
                strideLengthCm = AvgMax(0, 0),
                speedRaw = AvgMax(0, 0),
                kmPaceSeconds = AvgFastest(0, 0),
                paceSpeedRaw = AvgFastest(0, 0),
                zoneTimes = HeartRateZoneTimes.Zero,
                trainingEffectRaw = 0,
                vo2Max = 0,
            ),
            series = SessionSeries(),
            recordFormat = RecordFormat(PoolSwim.DATA_TYPE, version),
            swim = swim,
        )
    }

    private companion object {
        const val START = 25
        const val VERSION = 32
        const val HEAD_WITHOUT_RESTS = 34
        const val HEAD_WITH_RESTS = 48
        const val LAP_SIZE = 15

        /** IDO's code for pool swimming, the watch's "Pool swimming". */
        const val POOL_SWIMMING_CODE = 54
        val YEARS = 2015..2099
    }
}
