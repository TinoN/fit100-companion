package app.fit100companion.protocol.parse

import app.fit100companion.model.PoolSwim
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SportKind
import app.fit100companion.model.SportType
import app.fit100companion.model.SwimLap
import app.fit100companion.protocol.RecordFixtures.swimRecord
import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.hex
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SwimRecordParserTest {
    private val parser = SwimRecordParser()
    private val berlin = ZoneId.of("Europe/Berlin")
    private val start = LocalDateTime.of(2015, 11, 20, 7, 30, 5)

    @Test
    fun `a pool swim with rests decodes into a pool-swimming session with its laps`() {
        // Four 25 m lengths: (distance m, duration s, strokes, SWOLF).
        val laps = listOf(listOf(25, 30, 18, 48), listOf(25, 32, 19, 51), listOf(25, 31, 18, 49), listOf(25, 35, 20, 55))
        val session = parser.parse(swimRecord(start, laps, restSeconds = 40), berlin)

        assertEquals(TrainingSessionIds.at(start, berlin), session.id)
        assertEquals(start, session.startLocal)
        assertEquals(SportType(54, SportKind.POOL_SWIMMING), session.sport)
        assertEquals(RecordFormat(PoolSwim.DATA_TYPE, 2), session.recordFormat)
        assertEquals(listOf(128L, 100L, 120L), listOf(session.summary.durationSeconds, session.summary.distanceMeters, session.summary.calories))
        assertEquals(session.startEpochSecond + 128 + 40, session.endEpochSecond, "start plus the whole swim, rests included")
        val swim = session.swim!!
        assertEquals(listOf(4, 25, 75, 50, 168, 40), listOf(swim.lengths, swim.poolLengthMeters, swim.totalStrokes, swim.averageSwolf, swim.totalSeconds, swim.restSeconds))
        assertEquals(SwimLap(swolf = 48, strokeStyle = 1, strokes = 18, durationSeconds = 30, distanceMeters = 25, strokeFrequencyRaw = 30, paceRaw = 0, stopSeconds = 0, differenceRaw = 0), swim.laps.first())
        assertEquals(listOf(30, 32, 31, 35), swim.laps.map { it.durationSeconds })
        assertTrue(session.isSwimRecordOnly)
    }

    @Test
    fun `a pool swim without rests has the shorter head and no whole duration`() {
        val session = parser.parse(swimRecord(start, listOf(listOf(50, 70, 40, 110)), version = 1, poolLength = 50), berlin)
        assertEquals(RecordFormat(PoolSwim.DATA_TYPE, 1), session.recordFormat)
        assertEquals(null, session.endEpochSecond)
        assertEquals(listOf(null, null), listOf(session.swim!!.totalSeconds, session.swim!!.restSeconds))
        assertEquals(50, session.swim!!.poolLengthMeters)
    }

    @Test
    fun `a swim stopped before its first length is a swim, not an empty answer`() {
        val record = swimRecord(start, emptyList())
        val header = SyncAnswerHeader.readComplete(record)
        assertEquals(false, header.holdsNoSession(record))
        assertEquals(0, parser.parse(record, berlin).swim!!.laps.size)
    }

    @Test
    fun `the watch's real empty swim answer holds no swim`() {
        // The answer to `00 06 00 00 00` on 2015-11-18 22:10:39: a 48-byte head of version 2, all zero.
        val record = hex(
            "da ad da ad 01 49 00 04 00 0f 00 00 06 00 00 00 00 00 30 00 00 00 00 00 00 00 00 00 00 00 00 00 02 00 00 00 00 00 00 00 " +
                "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
        )
        assertTrue(SyncAnswerHeader.readComplete(record).holdsNoSession(record))
        assertTrue(RecordIdentity.isEmpty(record))
    }

    @Test
    fun `a swim is known by its start`() {
        val identity = RecordIdentity.of(swimRecord(start, listOf(listOf(25, 30, 18, 48))))!!
        assertEquals("2015-11-20 07:30:05", identity.key)
    }

    @Test
    fun `malformed swims are rejected, so their bytes stay kept`() {
        val good = swimRecord(start, listOf(listOf(25, 30, 18, 48)))
        assertFailsWith<RecordFormatException>("unknown version") { parser.parse(good.copyOf().also { it[32] = 3 }, berlin) }
        assertFailsWith<RecordFormatException>("lap bytes not whole laps") { parser.parse(good.copyOf().also { it[55] = 14 }, berlin) }
        assertFailsWith<RecordFormatException>("lap bytes beyond the detail") { parser.parse(good.copyOf().also { it[55] = 30 }, berlin) }
        assertFailsWith<RecordFormatException>("bad start") { parser.parse(good.copyOf().also { it[27] = 13 }, berlin) }
        assertFailsWith<RecordFormatException>("not a swim") { parser.parse(good.copyOf().also { it[12] = 4 }, berlin) }
    }

    private object TrainingSessionIds {
        fun at(local: LocalDateTime, zone: ZoneId) = "session-" + local.atZone(zone).toEpochSecond()
    }
}
