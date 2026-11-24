package app.fit100companion.protocol.parse

import app.fit100companion.protocol.frame.LeReader
import app.fit100companion.protocol.frame.V3Frame

/**
 * Follows the frames of one fetch answer and tells when the record they rebuild holds exactly
 * the bytes its own header declares ([SyncAnswerHeader.end]): Hub's `FRAME_LENGTH` rule for the
 * end of an answer, applied to the record rather than to one frame, so a record over several
 * frames is complete only with its last one.
 *
 * The frames are laid out as [SyncRecordAssembler] lays them out: the first starts the record
 * (start offset 0), each further one continues it at the offset where the content so far ends.
 * Anything else is [Status.Undecided] for good, and the answer then ends the old way, by the
 * watch's silence: a frame too short to hold the header, a continuation at the wrong offset or
 * before any start, a second record in the same answer, or more bytes than the header declares.
 */
class DeclaredRecordSize {
    /** What the frames so far say about the record. */
    sealed interface Status {
        /** Record bytes collected so far (header included), and the size the header declares, when it could be read. */
        val collected: Long
        val declaredEnd: Long?

        /** No frame yet. */
        data object Nothing : Status {
            override val collected: Long = 0
            override val declaredEnd: Long? = null
        }

        /** The record holds exactly the bytes its header declares. */
        data class Complete(override val declaredEnd: Long, override val collected: Long) : Status

        /** The record holds fewer bytes than its header declares: a further frame is due. */
        data class Short(override val declaredEnd: Long, override val collected: Long) : Status

        /** The frames do not tell where the record ends; [reason] says why. */
        data class Undecided(val reason: String, override val declaredEnd: Long?, override val collected: Long) : Status
    }

    var status: Status = Status.Nothing
        private set

    private var header: SyncAnswerHeader? = null
    private var collected = 0L

    /** Takes the next answer frame of the fetch and returns the [status] it leads to. */
    fun accept(frame: V3Frame): Status {
        if (status is Status.Undecided) return status
        status = next(frame.recordView())
        return status
    }

    private fun next(view: ByteArray): Status {
        val declared = header?.end
        if (view.size < SyncRecordAssembler.CONTENT_START) {
            return Status.Undecided("a frame of ${view.size} record bytes cannot hold the record header", declared, collected)
        }
        val offset = LeReader(view).u16(SyncRecordAssembler.DATA_START_OFFSET)
        val content = view.size - SyncRecordAssembler.CONTENT_START
        val known = header
        if (known == null) {
            if (offset != 0) return Status.Undecided("the first frame continues a record at offset $offset", null, collected)
            // A view of CONTENT_START bytes holds the whole header, so it always reads.
            header = SyncAnswerHeader.read(view)
            collected = view.size.toLong()
        } else {
            if (offset == 0) return Status.Undecided("a second record began in the same answer", known.end, collected)
            val expected = collected - SyncRecordAssembler.CONTENT_START
            if (offset.toLong() != expected) {
                return Status.Undecided("a frame continues at offset $offset, the content so far ends at $expected", known.end, collected)
            }
            collected += content
        }
        val end = header!!.end
        return when {
            collected == end -> Status.Complete(end, collected)
            collected < end -> Status.Short(end, collected)
            else -> Status.Undecided("the record holds more bytes than its header declares", end, collected)
        }
    }
}
