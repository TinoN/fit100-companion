package app.fit100companion.protocol.parse

import app.fit100companion.model.GpsPoint
import app.fit100companion.model.GpsTrack
import app.fit100companion.model.RecordFormat
import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.RecordFormatException
import java.time.ZoneId

/**
 * Parses the watch's GPS record (sync data type 0x05) into a [GpsTrack].
 *
 * After the sync header ([SyncAnswerHeader]) comes a 21-byte head and the point items as the
 * detail block (record coordinates, little-endian):
 * ```
 * 25 version   26..32 start: year(2) month day hour minute second   33 point interval s
 * 34..35 point count   36..39 size of all point items in bytes   40..45 reserved   46.. items
 * ```
 * The Fit100 M announces exactly this 21-byte head, also in its empty GPS answer.
 * Items, told apart by their first byte exactly as Decathlon's Hub tells them apart (`01`
 * absolute; `02`, `42`, `82` or `C2` offset; anything else is no item):
 * ```
 * absolute (9 bytes): type | lon word (2) | lon fraction (2) | lat word (2) | lat fraction (2)
 *   word: bits 0-14 = degrees x 100 + whole arc minutes, bit 15 set = east / north
 *   fraction: ten-thousandths of an arc minute
 * offset (5 bytes): type, bit 6 = lon direction, bit 7 = lat direction
 *                   | lon offset (2) | lat offset (2), ten-thousandths of an arc minute
 * ```
 * Offsets are relative to the most recent absolute point, not to the previous point. A direction
 * bit set means east or north while the axis's last position is east or north of zero, and west or
 * south while it is west or south, as Hub reads it; an offset of 0/0 is no position.
 * An absolute point at 0/0 means the watch had no fix yet: points before the first fix are
 * dropped (the start time moves with them); points without a position later in the track keep
 * the last known position, so point i still belongs to start + i x interval.
 *
 * The coordinate encoding is confirmed by tracks of a Fit100 M: one absolute point, then
 * offsets drawing a closed loop as long as the distance the watch measured. It lives only in [absolute], [UNITS_PER_MINUTE] and the offset handling below.
 */
class GpsRecordParser {

    fun parse(record: ByteArray, zone: ZoneId): GpsTrack {
        val r = LeReader(record)
        RecordChecks.header(r, SyncRecordAssembler.DATA_TYPE_GPS)
        val header = SyncAnswerHeader.readComplete(record)
        if (header.headSize < HEAD_SIZE) throw RecordFormatException("gps head of ${header.headSize} bytes, expected $HEAD_SIZE")
        val itemsEnd = header.end.toInt()
        val version = r.u8(25, "gps version")
        val start = RecordChecks.localDateTime(r, 26).atZone(zone)
        val interval = r.u8(33, "gps interval")
        if (interval == 0) throw RecordFormatException("gps interval is zero")
        val count = r.u16(34, "gps point count")
        val itemBytes = r.u32(36, "gps item size")

        var position = header.detailStart
        var anchorLat = 0L
        var anchorLon = 0L
        var anchored = false
        // The last position on each axis, whose sign gives an offset's direction bit its meaning.
        var lastLat = 0L
        var lastLon = 0L
        var lastFix: GpsPoint? = null
        var leadingWithoutFix = 0
        val points = ArrayList<GpsPoint>(count)
        repeat(count) { index ->
            if (position >= itemsEnd) throw RecordFormatException("gps item $index starts at $position, the detail ends at $itemsEnd")
            val type = r.u8(position, "gps item $index type")
            val lat: Long
            val lon: Long
            var noPosition = false
            when {
                type == TYPE_ABSOLUTE -> {
                    anchorLon = absolute(r.u16(position + 1, "gps item $index lon"), r.u16(position + 3))
                    anchorLat = absolute(r.u16(position + 5, "gps item $index lat"), r.u16(position + 7))
                    anchored = true
                    lat = anchorLat
                    lon = anchorLon
                    position += ABSOLUTE_SIZE
                }
                (type and TYPE_MASK) == TYPE_OFFSET -> {
                    if (!anchored) throw RecordFormatException("gps offset item $index before any absolute point")
                    val lonOffset = r.u16(position + 1, "gps item $index lon offset").toLong()
                    val latOffset = r.u16(position + 3, "gps item $index lat offset").toLong()
                    noPosition = lonOffset == 0L && latOffset == 0L
                    lon = anchorLon + directed(lonOffset, type and LON_BIT != 0, lastLon)
                    lat = anchorLat + directed(latOffset, type and LAT_BIT != 0, lastLat)
                    position += OFFSET_SIZE
                }
                else -> throw RecordFormatException("gps item $index has unknown type 0x%02x".format(type))
            }
            if (!noPosition) {
                lastLat = lat
                lastLon = lon
            }
            val hasFix = !(anchorLat == 0L && anchorLon == 0L) && !noPosition
            when {
                hasFix -> point(lat, lon, type and TYPE_MASK, index).also { points += it; lastFix = it }
                lastFix != null -> points += lastFix!!.copy(itemType = type and TYPE_MASK)
                else -> leadingWithoutFix++
            }
        }
        val consumed = (position - header.detailStart).toLong()
        if (position > itemsEnd) throw RecordFormatException("gps items run to $position, the detail ends at $itemsEnd")
        if (itemBytes != 0L && itemBytes != consumed) {
            throw RecordFormatException("gps items use $consumed bytes, head says $itemBytes")
        }
        return GpsTrack(
            startEpochSecond = start.toEpochSecond() + leadingWithoutFix.toLong() * interval,
            utcOffsetSeconds = start.offset.totalSeconds,
            intervalSeconds = interval,
            points = points,
            recordFormat = RecordFormat(SyncRecordAssembler.DATA_TYPE_GPS, version),
        )
    }

    /**
     * An offset with its direction: a set [bit] points away from zero on the side of zero the axis
     * was last on, so east or north for a positive [last] position, west or south for a negative one.
     */
    private fun directed(offset: Long, bit: Boolean, last: Long): Long {
        val positive = if (last < 0) !bit else bit
        return if (positive) offset else -offset
    }

    /** Signed position in ten-thousandths of an arc minute from a DDDMM word and its fraction. */
    private fun absolute(word: Int, fraction: Int): Long {
        val dddmm = word and 0x7FFF
        val magnitude = ((dddmm / 100) * 60L + dddmm % 100) * UNITS_PER_MINUTE + fraction
        return if (word and 0x8000 != 0) magnitude else -magnitude
    }

    private fun point(lat: Long, lon: Long, type: Int, index: Int): GpsPoint {
        val latitude = lat.toDouble() / UNITS_PER_DEGREE
        val longitude = lon.toDouble() / UNITS_PER_DEGREE
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            throw RecordFormatException("gps point $index out of range: $latitude, $longitude")
        }
        return GpsPoint(latitude, longitude, type)
    }

    companion object {
        const val HEAD_SIZE = 21
        const val ABSOLUTE_SIZE = 9
        const val OFFSET_SIZE = 5
        const val UNITS_PER_MINUTE = 10_000L
        const val UNITS_PER_DEGREE = 60 * UNITS_PER_MINUTE
        const val TYPE_ABSOLUTE = 1
        const val TYPE_OFFSET = 2
        private const val TYPE_MASK = 0x3F
        private const val LON_BIT = 0x40
        private const val LAT_BIT = 0x80
    }
}
