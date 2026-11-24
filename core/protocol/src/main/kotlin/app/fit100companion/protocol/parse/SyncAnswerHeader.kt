package app.fit100companion.protocol.parse

import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.RecordFormatException

/**
 * The header every sync answer (frame 0x0004) carries in front of its data, read from a record
 * (record coordinates: r = sync payload offset p + 11, see [SyncRecordAssembler]):
 * ```
 * r 11  p 0      operation echoed (0x00 data answer, 0x01 close confirmation)
 * r 12  p 1      data type echoed
 * r 13  p 2      today flag echoed
 * r 14..15  p 3..4   start offset of this frame's content
 * r 16..17  p 5..6   item count (meaning per type)
 * r 18..19  p 7..8   head size in bytes (the per-type summary block)
 * r 20..23  p 9..12  detail size in bytes (the series after the head)
 * r 24  p 13     "has next data" flag
 * r 25..         head, then detail
 * ```
 * Checked on the five kinds of answer a Fit100 M sends in a round: in
 * steps (36 + 700), heart rate (31 + 798), training (112 + 0), GPS (21 + 0) and SpO2 (13 + 0)
 * head size plus detail size equals the payload after the 14 header bytes, and the item
 * count is the number of detail items (70 steps items of 10 bytes, 399 heart-rate items of 2).
 */
data class SyncAnswerHeader(
    val operation: Int,
    val dataType: Int,
    val todayFlag: Int,
    val startOffset: Int,
    val itemCount: Int,
    val headSize: Int,
    val detailSize: Long,
    val hasNext: Boolean,
) {
    /** Record offset of the first detail byte. */
    val detailStart: Int get() = HEAD_START + headSize

    /** Record offset just after the last detail byte the header announces. */
    val end: Long get() = detailStart + detailSize

    /**
     * True when this answer holds no training session, GPS track or pool swim: no detail, and a
     * start date that was never set (the start year, at head offset 1..2 of a workout or track and
     * 0..1 of a swim, is zero). This is what the Fit100 M sends for training, GPS and
     * swims when it holds none: a head of the right size for its layout, but all zero. A head
     * with a real date and no detail is not empty: it is a session with a summary and no series.
     */
    fun holdsNoSession(record: ByteArray): Boolean {
        val year = if (dataType == SWIM_DATA_TYPE) 0 else START_YEAR_HEAD_OFFSET
        return detailSize == 0L && (headSize < year + 2 || LeReader(record).u16(HEAD_START + year) == 0)
    }

    /** A short readable account of the header, for the sync log. */
    fun describe(): String =
        "type 0x%02x, today flag %d, %d item(s), head %d B, detail %d B%s".format(
            dataType, todayFlag, itemCount, headSize, detailSize, if (hasNext) ", the watch holds more" else "",
        )

    companion object {
        /** Record offset of the first head byte. */
        const val HEAD_START = SyncRecordAssembler.CONTENT_START

        /** Head offset of the start year in training and GPS heads; a swim's head starts with it. */
        private const val START_YEAR_HEAD_OFFSET = 1
        private const val SWIM_DATA_TYPE = 0x06

        fun read(record: ByteArray): SyncAnswerHeader {
            val r = LeReader(record)
            return SyncAnswerHeader(
                operation = r.u8(11, "operation"),
                dataType = r.u8(12, "data type"),
                todayFlag = r.u8(13, "today flag"),
                startOffset = r.u16(14, "start offset"),
                itemCount = r.u16(16, "item count"),
                headSize = r.u16(18, "head size"),
                detailSize = r.u32(20, "detail size"),
                hasNext = r.u8(24, "has-next flag") != 0,
            )
        }

        /** Reads the header and checks that the record holds every byte it announces. */
        fun readComplete(record: ByteArray): SyncAnswerHeader = read(record).also { header ->
            if (header.end > record.size) {
                throw RecordFormatException(
                    "record 0x%02x announces %d bytes (head %d, detail %d), has %d".format(
                        header.dataType, header.end, header.headSize, header.detailSize, record.size,
                    ),
                )
            }
        }
    }
}
