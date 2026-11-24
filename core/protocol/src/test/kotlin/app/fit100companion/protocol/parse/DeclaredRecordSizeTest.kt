package app.fit100companion.protocol.parse

import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.frame.V3Frame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DeclaredRecordSizeTest {
    private val run = RecordFixtures.activityRecord(ProtocolSamples.run())
    private val emptySteps = RecordFixtures.dailyRecord(0x08, ByteArray(0), ByteArray(0))

    private fun detailSize(record: ByteArray): Long = SyncAnswerHeader.read(record).detailSize

    private fun withDetailSize(record: ByteArray, size: Long): ByteArray =
        record.copyOf().also { bytes -> for (i in 0 until 4) bytes[20 + i] = (size shr (8 * i)).toByte() }

    private fun statuses(frames: List<V3Frame>): List<DeclaredRecordSize.Status> {
        val size = DeclaredRecordSize()
        return frames.map(size::accept)
    }

    @Test
    fun `a record in one frame is complete with that frame, at the size its header declares`() {
        val status = statuses(RecordFixtures.framesFor(run, contentPerFrame = run.size)).single()
        assertEquals(DeclaredRecordSize.Status.Complete(run.size.toLong(), run.size.toLong()), status)
    }

    @Test
    fun `an empty answer, header only, is complete at 25 bytes`() {
        assertEquals(DeclaredRecordSize.Status.Complete(25, 25), statuses(RecordFixtures.framesFor(emptySteps)).single())
    }

    @Test
    fun `a record over several frames is complete only with its last frame`() {
        val frames = RecordFixtures.framesFor(run, contentPerFrame = 64)
        assertTrue(frames.size > 10)
        val statuses = statuses(frames)
        statuses.dropLast(1).forEach { assertIs<DeclaredRecordSize.Status.Short>(it) }
        assertEquals(DeclaredRecordSize.Status.Complete(run.size.toLong(), run.size.toLong()), statuses.last())
    }

    @Test
    fun `a record shorter than its header declares stays short`() {
        val declaresMore = withDetailSize(run, detailSize(run) + 1)
        val status = statuses(RecordFixtures.framesFor(declaresMore, contentPerFrame = run.size)).single()
        assertEquals(DeclaredRecordSize.Status.Short(run.size + 1L, run.size.toLong()), status)
    }

    @Test
    fun `a record longer than its header declares is undecided`() {
        val declaresLess = withDetailSize(run, detailSize(run) - 1)
        val status = statuses(RecordFixtures.framesFor(declaresLess, contentPerFrame = run.size)).single()
        assertIs<DeclaredRecordSize.Status.Undecided>(status)
        assertTrue("more bytes than its header declares" in status.reason)
    }

    @Test
    fun `a frame too short to hold the header is undecided, and stays so`() {
        val stub = V3Frame(V3Frame.FRAME_ID_SYNC, 0, byteArrayOf(0x00, 0x08, 0x01))
        val statuses = statuses(listOf(stub) + RecordFixtures.framesFor(emptySteps))
        statuses.forEach { assertIs<DeclaredRecordSize.Status.Undecided>(it) }
        assertTrue("cannot hold the record header" in (statuses.first() as DeclaredRecordSize.Status.Undecided).reason)
    }

    @Test
    fun `a continuation without its start, at a wrong offset, or a second record is undecided`() {
        val frames = RecordFixtures.framesFor(run, contentPerFrame = 64)
        assertIs<DeclaredRecordSize.Status.Undecided>(statuses(frames.drop(1)).first(), "no start")
        assertIs<DeclaredRecordSize.Status.Undecided>(statuses(listOf(frames[0], frames[2])).last(), "a gap")
        val two = RecordFixtures.framesFor(emptySteps) + RecordFixtures.framesFor(emptySteps)
        val second = statuses(two).last()
        assertIs<DeclaredRecordSize.Status.Undecided>(second)
        assertTrue("second record" in second.reason)
    }
}
