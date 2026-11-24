package app.fit100companion.protocol.parse

import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.V3Frame

/** A sync record rebuilt from one or more frames, laid out in record coordinates. */
class SyncRecord(
    val dataType: Int,
    val bytes: ByteArray,
    /** False when a continuation frame was missing; the bytes are then kept but not parsed. */
    val complete: Boolean,
)

/**
 * Rebuilds sync records (training, GPS, daily data) from V3 sync frames.
 *
 * In record coordinates (frame without command byte and CRC) byte 12 is the data type and
 * bytes 14..15 the data start offset. A frame with offset 0 starts a new record; further
 * frames continue it, their content (from byte 25) belonging at that offset of the record's
 * content. This continuation rule is our reading of the spec and is provisional until it is
 * confirmed with a long recording from a real watch.
 */
class SyncRecordAssembler {
    private var header: ByteArray? = null
    private var dataType = -1
    private var content = ByteArray(0)
    private var complete = true
    private val finished = mutableListOf<SyncRecord>()

    fun accept(frame: V3Frame) {
        if (frame.frameId != V3Frame.FRAME_ID_SYNC) return
        val view = frame.recordView()
        if (view.size < CONTENT_START) return
        val reader = LeReader(view)
        val type = reader.u8(DATA_TYPE_OFFSET)
        val offset = reader.u16(DATA_START_OFFSET)
        val chunk = view.copyOfRange(CONTENT_START, view.size)
        if (offset == 0) {
            flush()
            header = view.copyOfRange(0, CONTENT_START)
            dataType = type
            content = chunk
            complete = true
        } else if (header != null && type == dataType && offset == content.size) {
            content += chunk
        } else {
            // A gap or a stray continuation: keep what we have, but mark it incomplete.
            complete = false
        }
    }

    /** Records completed so far, including the one in progress. Clears the assembler. */
    fun finish(): List<SyncRecord> {
        flush()
        return finished.toList().also { finished.clear() }
    }

    private fun flush() {
        val h = header ?: return
        finished += SyncRecord(dataType, h + content, complete)
        header = null
        content = ByteArray(0)
    }

    companion object {
        const val DATA_TYPE_OFFSET = 12
        const val DATA_START_OFFSET = 14
        const val CONTENT_START = 25

        const val DATA_TYPE_ACTIVITY = 0x04
        const val DATA_TYPE_GPS = 0x05
    }
}
