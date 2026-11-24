package app.fit100companion.protocol.parse

import app.fit100companion.protocol.frame.LeReader
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * What a sync record is a copy of, read from its head alone, before any decoding (section 6.5 of
 * `docs/fit100-protocol.md`): a day for steps, heart rate, SpO2 and stress, a night for sleep, a
 * workout or its track for training and GPS. Two records of one type with the same [key] are two
 * copies of one day, night or workout; the phone keeps the better one.
 */
data class RecordIdentity(
    /** The record's data type code (record byte 12). */
    val dataType: Int,
    /** "2015-11-15" for a day, "2015-11-16 22:58" for a night (falling asleep), "2015-11-16 15:30:41" for a workout, track or swim. */
    val key: String,
    /** The calendar day the record belongs to: its date, the day a night ended, the day a workout began. */
    val day: LocalDate,
) {
    override fun toString(): String = key

    companion object {
        private const val STEPS = 0x08
        private const val HEART_RATE = 0x03
        private const val SPO2 = 0x01
        private const val STRESS = 0x02
        private const val SLEEP = 0x07
        private const val TRAINING = 0x04
        private const val GPS = 0x05
        private const val SWIM = 0x06

        /**
         * True when the record holds nothing, which is how the watch says it has no record of the
         * type to hand over: for a daily type, no detail or a date that was never set (year 0); for
         * a workout, track or pool swim, no detail and no start ([SyncAnswerHeader.holdsNoSession]),
         * since a workout may come with a summary and no series.
         */
        fun isEmpty(record: ByteArray): Boolean {
            val header = try {
                SyncAnswerHeader.read(record)
            } catch (e: Exception) {
                return false
            }
            if (header.dataType == TRAINING || header.dataType == GPS || header.dataType == SWIM) return header.holdsNoSession(record)
            if (header.detailSize == 0L) return true
            val at = dateAt(header.dataType) ?: return false
            val offset = SyncAnswerHeader.HEAD_START + at
            return header.headSize >= at + 2 && record.size >= offset + 2 && LeReader(record).u16(offset) == 0
        }

        /**
         * The identity of [record], or null when its type has none, its head is too short to hold
         * it, or the date in it is no date (an empty answer, or bytes this app cannot read).
         */
        fun of(record: ByteArray): RecordIdentity? {
            val header = try {
                SyncAnswerHeader.read(record)
            } catch (e: Exception) {
                return null
            }
            val type = header.dataType
            val at = dateAt(type) ?: return null
            val size = when (type) {
                SLEEP -> 12
                TRAINING, GPS, SWIM -> 7
                else -> 4
            }
            val offset = SyncAnswerHeader.HEAD_START + at
            if (header.headSize < at + size || record.size < offset + size) return null
            val r = LeReader(record)
            return try {
                when (type) {
                    SLEEP -> {
                        val asleep = LocalDateTime.of(r.u16(offset), r.u8(offset + 2), r.u8(offset + 3), r.u8(offset + 4), r.u8(offset + 5))
                        val awake = LocalDateTime.of(r.u16(offset + 6), r.u8(offset + 8), r.u8(offset + 9), r.u8(offset + 10), r.u8(offset + 11))
                        RecordIdentity(type, "%s %02d:%02d".format(asleep.toLocalDate(), asleep.hour, asleep.minute), awake.toLocalDate())
                    }
                    TRAINING, GPS, SWIM -> {
                        val start = LocalDateTime.of(r.u16(offset), r.u8(offset + 2), r.u8(offset + 3), r.u8(offset + 4), r.u8(offset + 5), r.u8(offset + 6))
                        RecordIdentity(type, "%s %02d:%02d:%02d".format(start.toLocalDate(), start.hour, start.minute, start.second), start.toLocalDate())
                    }
                    else -> {
                        val date = LocalDate.of(r.u16(offset), r.u8(offset + 2), r.u8(offset + 3))
                        RecordIdentity(type, date.toString(), date)
                    }
                }
            } catch (e: DateTimeException) {
                null
            }
        }

        /** Head offset of the date (year first) per data type; null for a type without one. */
        private fun dateAt(type: Int): Int? = when (type) {
            STEPS, TRAINING, GPS -> 1
            HEART_RATE, SPO2, STRESS, SWIM -> 0
            SLEEP -> 2
            else -> null
        }
    }
}
