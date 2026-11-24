package app.fit100companion.protocol.parse

import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.RecordFixtures.GpsItem.Absolute
import app.fit100companion.protocol.RecordFixtures.GpsItem.Offset
import app.fit100companion.protocol.frame.RecordFormatException
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GpsRecordParserTest {
    private val parser = GpsRecordParser()
    private val start = LocalDateTime.of(2015, 11, 14, 7, 30, 2)

    @Test
    fun `a full track round trips exactly`() {
        val track = ProtocolSamples.run().gpsTrack!!
        assertEquals(track, parser.parse(RecordFixtures.gpsRecord(track), ProtocolSamples.ZONE))
    }

    private fun deg(units: Long) = units / 600_000.0

    @Test
    fun `offsets are relative to the latest absolute point, not to the previous point`() {
        // 50 deg 37.7520 min N = 30_377_520 units; 3 deg 3.4380 min E = 1_834_380 units.
        val record = RecordFixtures.gpsRecord(
            start, 2,
            listOf(Absolute(30_377_520, 1_834_380), Offset(150, -200), Offset(-50, 70)),
        )
        val track = parser.parse(record, ProtocolSamples.ZONE)
        assertEquals(2, track.intervalSeconds)
        assertEquals(start.toEpochSecond(ProtocolSamples.ZONE), track.startEpochSecond)
        assertEquals(listOf(1, 2, 2), track.points.map { it.itemType }, "item type without the direction bits")
        assertEquals(deg(30_377_520), track.points[0].latitude, 1e-12)
        assertEquals(deg(1_834_380), track.points[0].longitude, 1e-12)
        assertEquals(deg(30_377_670), track.points[1].latitude, 1e-12)
        assertEquals(deg(1_834_180), track.points[1].longitude, 1e-12)
        assertEquals(deg(30_377_470), track.points[2].latitude, 1e-12)
        assertEquals(deg(1_834_450), track.points[2].longitude, 1e-12)
        assertEquals(start.toEpochSecond(ProtocolSamples.ZONE) + 4, track.epochSecondOf(2))
    }

    @Test
    fun `coordinates are degrees and minutes with a north and east bit`() {
        // Hand-built bytes: lon word 0x8000 | 305 (3 deg 05 min, east), fraction 1234;
        // lat word 5037 (50 deg 37 min, bit clear = south), fraction 7520.
        val record = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(-30_377_520, 1_851_234)))
        val itemsStart = 25 + GpsRecordParser.HEAD_SIZE
        val bytes = record.copyOfRange(itemsStart, itemsStart + 9)
        assertEquals(listOf(0x01, 0x31, 0x81, 0xD2, 0x04, 0xAD, 0x13, 0x60, 0x1D), bytes.map { it.toInt() and 0xFF })
        val point = parser.parse(record, ProtocolSamples.ZONE).points.single()
        assertEquals(-(50 + 37.752 / 60), point.latitude, 1e-12)
        assertEquals(3 + 5.1234 / 60, point.longitude, 1e-12)
    }

    @Test
    fun `a second absolute point re-anchors the track`() {
        val record = RecordFixtures.gpsRecord(
            start, 1,
            listOf(Absolute(1_000_000, 1_000_000), Offset(10, 10), Absolute(2_000_000, 500_000), Offset(-10, 0)),
        )
        val points = parser.parse(record, ProtocolSamples.ZONE).points
        assertEquals(deg(2_000_000), points[2].latitude, 1e-12)
        assertEquals(deg(1_999_990), points[3].latitude, 1e-12)
        assertEquals(deg(500_000), points[3].longitude, 1e-12)
    }

    @Test
    fun `points before the first fix are dropped and points without a fix later keep the last position`() {
        val record = RecordFixtures.gpsRecord(
            start, 3,
            listOf(Absolute(0, 0), Offset(0, 0), Absolute(1_000_000, 1_000_000), Absolute(0, 0), Offset(5, 5), Absolute(1_000_100, 1_000_000)),
        )
        val track = parser.parse(record, ProtocolSamples.ZONE)
        assertEquals(start.toEpochSecond(ProtocolSamples.ZONE) + 6, track.startEpochSecond, "two fix-less points dropped")
        assertEquals(listOf(1_000_000L, 1_000_000L, 1_000_000L, 1_000_100L), track.points.map { Math.round(it.latitude * 600_000) })
    }

    @Test
    fun `west of greenwich and south of the equator, a set direction bit points away from zero, as Hub reads it`() {
        // 34 deg 36.0000 min S, 58 deg 22.0000 min W, then offsets as the watch writes them.
        val record = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(-20_760_000, -35_020_000), Offset(-150, -200), Offset(40, 30)))
        val itemsStart = 25 + GpsRecordParser.HEAD_SIZE
        assertEquals(0xC2, record[itemsStart + 9].toInt() and 0xFF, "both offsets away from zero: both bits set")
        val points = parser.parse(record, ProtocolSamples.ZONE).points
        assertEquals(listOf(-20_760_150L, -20_759_960L), points.drop(1).map { Math.round(it.latitude * 600_000) })
        assertEquals(listOf(-35_020_200L, -35_019_970L), points.drop(1).map { Math.round(it.longitude * 600_000) })
    }

    @Test
    fun `an offset of zero on both axes is no position, so the track keeps its last position instead of jumping to the anchor`() {
        val record = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1_000_000, 1_000_000), Offset(300, 300), Offset(0, 0), Offset(310, 300)))
        val track = parser.parse(record, ProtocolSamples.ZONE)
        assertEquals(listOf(1_000_000L, 1_000_300L, 1_000_300L, 1_000_310L), track.points.map { Math.round(it.latitude * 600_000) })
        assertEquals(4, track.points.size, "point i still belongs to start + i x interval")
    }

    @Test
    fun `item kinds are exactly the ones Hub accepts`() {
        val offsets = listOf(0x02, 0x42, 0x82, 0xC2)
        offsets.forEach { kind ->
            val record = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1_000_000, 1_000_000), Offset(1, 1)))
            val at = 25 + GpsRecordParser.HEAD_SIZE + 9
            record[at] = kind.toByte()
            assertEquals(2, parser.parse(record, ProtocolSamples.ZONE).points.size, "0x%02x".format(kind))
        }
        listOf(0x41, 0x81, 0x03, 0x12).forEach { kind ->
            val record = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1_000_000, 1_000_000)))
            record[25 + GpsRecordParser.HEAD_SIZE] = kind.toByte()
            assertFailsWith<RecordFormatException>("0x%02x".format(kind)) { parser.parse(record, ProtocolSamples.ZONE) }
        }
    }

    @Test
    fun `inconsistent records are rejected`() {
        assertFailsWith<RecordFormatException>("offset before absolute") {
            parser.parse(RecordFixtures.gpsRecord(start, 1, listOf(Offset(1, 1))), ProtocolSamples.ZONE)
        }
        assertFailsWith<RecordFormatException>("unknown item type") {
            parser.parse(RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1, 1, type = 3))), ProtocolSamples.ZONE)
        }
        assertFailsWith<RecordFormatException>("item size mismatch") {
            parser.parse(RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1, 1)), declaredItemBytes = 14), ProtocolSamples.ZONE)
        }
        assertFailsWith<RecordFormatException>("zero interval") {
            parser.parse(RecordFixtures.gpsRecord(start, 0, listOf(Absolute(1, 1))), ProtocolSamples.ZONE)
        }
        val good = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1, 1), Offset(1, 1)))
        assertFailsWith<RecordFormatException>("truncated") { parser.parse(good.copyOf(good.size - 2), ProtocolSamples.ZONE) }
        assertFailsWith<RecordFormatException>("latitude out of range") {
            parser.parse(RecordFixtures.gpsRecord(start, 1, listOf(Absolute(91 * 600_000L, 0))), ProtocolSamples.ZONE)
        }
    }

    @Test
    fun `points are read only inside the detail the header announces`() {
        val good = RecordFixtures.gpsRecord(start, 1, listOf(Absolute(1, 1), Offset(1, 1)))
        // The head claims a third point, but the detail ends after the second.
        val claimsMore = good.copyOf().also { it[34] = 3 }
        val error = assertFailsWith<RecordFormatException> { parser.parse(claimsMore, ProtocolSamples.ZONE) }
        assertEquals("gps item 2 starts at 60, the detail ends at 60", error.message)
        // A head shorter than the 21 bytes of the layout.
        val shortHead = good.copyOf().also { it[18] = 20 }
        assertFailsWith<RecordFormatException> { parser.parse(shortHead, ProtocolSamples.ZONE) }
    }

    @Test
    fun `empty track is valid`() {
        assertEquals(0, parser.parse(RecordFixtures.gpsRecord(start, 1, emptyList()), ProtocolSamples.ZONE).points.size)
    }
}
