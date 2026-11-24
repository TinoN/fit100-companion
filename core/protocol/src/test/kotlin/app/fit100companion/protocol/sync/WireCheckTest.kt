package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The check the replay tests rely on must itself catch every kind of freeze-prone traffic, or a
 * clean result would prove nothing. Each transcript here is written by hand.
 */
class WireCheckTest {
    private class Transcript {
        val chunks = mutableListOf<WireChunk>()
        private var seq = 0

        fun phone(at: Long, bytes: ByteArray) = apply { chunks += WireChunk(at, true, bytes) }
        fun watch(at: Long, bytes: ByteArray) = apply { chunks += WireChunk(at, false, bytes) }
        fun phoneShort(at: Long, command: Int, key: Int, payload: ByteArray = ByteArray(0)) = phone(at, ShortPacket(command, key, payload).encode())
        fun watchShort(at: Long, command: Int, key: Int, payload: ByteArray = ByteArray(0)) = watch(at, ShortPacket(command, key, payload).encode())
        fun announce(at: Long, vararg codes: Int) = phone(at, V3Frame(V3Frame.FRAME_ID_SYNC_TYPES, seq++, ByteArray(100).also { p -> codes.forEachIndexed { i, c -> p[i * 5] = c.toByte() } }).encode())
        fun sync(at: Long, op: Int, code: Int, flag: Int) = phone(at, V3Frame(V3Frame.FRAME_ID_SYNC, seq++, byteArrayOf(op.toByte(), code.toByte(), flag.toByte(), 0, 0)).encode())
        fun answer(at: Long, id: Int = V3Frame.FRAME_ID_SYNC, size: Int = 14) = watch(at, V3Frame(id, 0, ByteArray(size)).encode())
        fun closeAnswer(at: Long, code: Int, hasNext: Int) =
            watch(at, V3Frame(V3Frame.FRAME_ID_SYNC, 0, ByteArray(14).also { it[0] = 1; it[1] = code.toByte(); it[13] = hasNext.toByte() }).encode())

        /** One fetch and close of [code] with [flag], [at] the fetch, its close answer saying [hasNext]; returns when the next fetch may go. */
        fun pair(at: Long, code: Int, flag: Int, hasNext: Int = 0): Long {
            sync(at, 0, code, flag).answer(at + 100)
            sync(at + 100 + 3_750, 1, code, flag).closeAnswer(at + 3_900, code, hasNext)
            return at + 3_900 + 1_500
        }
        fun problems() = WireCheck.violations(chunks)
    }

    /** A gentle round: announce, fetch and close one type with the quiet times. */
    private fun gentle() = Transcript()
        .announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
        .sync(1_600, 0, 0x08, 1).answer(1_700)
        .sync(1_700 + 3_000 + 750, 1, 0x08, 1).closeAnswer(5_550, 0x08, 0)

    /**
     * A round of steps and workouts, the workouts fetched [workouts] times, each close answer
     * saying [hasNext] but the last; then the history phase: [storedDays] stored days of steps,
     * each close answer saying "has next" 1 but the last.
     */
    private fun backlog(workouts: Int = 1, storedDays: Int = 0, hasNext: Int = 1): Transcript {
        val t = Transcript().announce(0, 0x08, 0x04).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
        var at = t.pair(1_600, 0x08, 1, hasNext = 1)
        repeat(workouts) { at = t.pair(at, 0x04, 0, if (it < workouts - 1) hasNext else 0) }
        repeat(storedDays) { at = t.pair(at, 0x08, 0, if (it < storedDays - 1) hasNext else 0) }
        return t
    }

    @Test
    fun `workouts follow has next of the close answer, 8 follow-ups in the round and 14 more after it, and no further, nor without has next 1`() {
        assertEquals(emptyList(), backlog(workouts = 9).problems())
        assertEquals(emptyList(), backlog(workouts = 9 + 14).problems(), "the history phase goes on with the rest of the queue")
        val cap = backlog(workouts = 9 + 15).problems()
        assertTrue(cap.any { "more than 14 stored records" in it }, cap.toString())
        val noMore = backlog(workouts = 2, hasNext = 0).problems()
        assertTrue(noMore.any { "did not say has next 1" in it }, noMore.toString())
    }

    @Test
    fun `after the stored days, workouts are asked again only when their last close answer said has next 1`() {
        fun afterStoredDays(lastWorkoutClose: Int) = Transcript().announce(0, 0x08, 0x04).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t ->
            var at = t.pair(1_600, 0x08, 1, hasNext = 1)
            repeat(9) { at = t.pair(at, 0x04, 0, if (it < 8) 1 else lastWorkoutClose) }
            at = t.pair(at, 0x08, 0)
            t.pair(t.pair(at, 0x04, 0, hasNext = 1), 0x04, 0)
        }.problems()
        assertEquals(emptyList(), afterStoredDays(lastWorkoutClose = 1), "the rest of a queue the round left")
        val drained = afterStoredDays(lastWorkoutClose = 0)
        assertTrue(drained.any { "a round fetch after the history phase began" in it }, drained.toString())
    }

    @Test
    fun `a daily type is fetched once in the round, whatever its close answer says`() {
        val t = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
        t.pair(t.pair(1_600, 0x08, 1, hasNext = 1), 0x08, 1)
        assertTrue(t.problems().any { "asked again in the round" in it }, t.problems().toString())
    }

    @Test
    fun `stored days follow has next of the close answer up to 14, only after the round, one type at a time`() {
        assertEquals(emptyList(), backlog(storedDays = 14).problems())
        val cap = backlog(storedDays = 15).problems()
        assertTrue(cap.any { "more than 14 stored records" in it }, cap.toString())
        val noMore = backlog(storedDays = 2, hasNext = 0).problems()
        assertTrue(noMore.any { "did not say has next 1" in it }, noMore.toString())

        val roundAfter = Transcript().announce(0, 0x08, 0x04).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t ->
            t.pair(t.pair(1_600, 0x08, 0), 0x04, 0)
        }.problems()
        assertTrue(roundAfter.any { "a round fetch after the history phase began" in it }, roundAfter.toString())

        val back = Transcript().announce(0, 0x08, 0x03).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t ->
            t.pair(t.pair(t.pair(1_600, 0x08, 0), 0x03, 0), 0x08, 0)
        }.problems()
        assertTrue(back.any { "asked again after another type" in it }, back.toString())

        val unannounced = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t -> t.pair(1_600, 0x07, 0) }.problems()
        assertTrue(unannounced.any { "not announced on this connection" in it }, unannounced.toString())
    }

    @Test
    fun `the old sleep code, a stored flag for workouts, and a close with another flag than its fetch are caught`() {
        val oldSleep = Transcript().announce(0, 0x09).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t -> t.pair(1_600, 0x09, 0) }.problems()
        assertTrue(oldSleep.any { "undocumented type 09" in it }, oldSleep.toString())
        val workoutToday = Transcript().announce(0, 0x04).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).also { t -> t.pair(1_600, 0x04, 1) }.problems()
        assertTrue(workoutToday.any { "today flag 1, not 0" in it }, workoutToday.toString())
        val mixed = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
            .sync(1_600, 0, 0x08, 0).answer(1_700).sync(5_450, 1, 0x08, 1).closeAnswer(5_550, 0x08, 0).problems()
        assertTrue(mixed.any { "close 08 at" in it && "was open" in it }, mixed.toString())
    }

    @Test
    fun `a gentle round passes`() {
        assertEquals(emptyList(), gentle().problems())
    }

    @Test
    fun `a write over 244 bytes is caught`() {
        val t = gentle().phone(20_000, ByteArray(245) { 0x02 })
        assertTrue(t.problems().any { "245 bytes" in it }, t.problems().toString())
    }

    @Test
    fun `a spray of request variants is caught`() {
        val codes = Transcript().announce(0, 0x04, 0x0D).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).sync(1_600, 0, 0x0D, 0).problems()
        assertTrue(codes.any { "undocumented types" in it }, codes.toString())
        assertTrue(codes.any { "undocumented type 0d" in it }, codes.toString())
        val flag = Transcript().announce(0, 0x04).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).sync(1_600, 0, 0x04, 1).problems()
        assertTrue(flag.any { "today flag 1, not 0" in it }, flag.toString())
        val functionTable = Transcript().phone(0, V3Frame(0x001A, 0, ByteArray(2)).encode()).problems()
        assertTrue(functionTable.any { "undocumented request" in it }, functionTable.toString())
        val setting = Transcript().phoneShort(0, 0x03, 0x32, ByteArray(10)).problems()
        assertTrue(setting.any { "undocumented request" in it }, setting.toString())
    }

    @Test
    fun `a request before the previous answer is complete is caught`() {
        val early = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).sync(1_600, 0, 0x08, 1).answer(1_700).sync(1_750, 1, 0x08, 1).problems()
        assertTrue(early.any { "too early" in it }, early.toString())
        // A data answer whose record is short of its declared size (a 10-byte head, none sent) is complete only after 3 s of quiet.
        val short = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5).sync(1_600, 0, 0x08, 1)
            .watch(1_700, V3Frame(V3Frame.FRAME_ID_SYNC, 0, ByteArray(14).also { it[7] = 10 }).encode()).sync(2_700, 1, 0x08, 1).problems()
        assertTrue(short.any { "too early" in it }, short.toString())
        val burst = Transcript().phoneShort(0, 0x02, 0x01).phoneShort(10, 0x02, 0x02).problems()
        assertTrue(burst.any { "too early" in it }, burst.toString())
    }

    @Test
    fun `a type fetched twice on one connection, or a fetch while another type is open, is caught`() {
        val open = Transcript().announce(0, 0x08, 0x03).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
            .sync(1_600, 0, 0x08, 1).answer(1_700).sync(10_000, 0, 0x03, 1).problems()
        assertTrue(open.any { "still open" in it }, open.toString())
        val twice = gentle().sync(20_000, 0, 0x08, 1)
        assertEquals(2, WireCheck.fetchCounts(twice.chunks)[0x08])
        assertTrue(twice.problems().any { "asked again in the round" in it }, twice.problems().toString())
    }

    @Test
    fun `an event left unacknowledged, or acknowledged after the next request, is caught`() {
        val missed = gentle().watchShort(6_000, 0x07, 0x40, byteArrayOf(0x37) + ByteArray(11)).problems()
        assertTrue(missed.any { "never acknowledged" in it }, missed.toString())
        val late = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
            .watchShort(900, 0x07, 0x40, byteArrayOf(0x37) + ByteArray(11))
            .sync(1_600, 0, 0x08, 1).phoneShort(1_610, 0x07, 0x40, byteArrayOf(0x37) + ByteArray(11)).problems()
        assertTrue(late.any { "before the event" in it }, late.toString())
    }

    @Test
    fun `a write into the middle of the watch's frame is caught`() {
        val frame = V3Frame(V3Frame.FRAME_ID_SYNC, 0, ByteArray(300)).encode()
        val t = Transcript().announce(0, 0x08).answer(100, V3Frame.FRAME_ID_SYNC_TYPES, 5)
            .watch(1_000, frame.copyOfRange(0, 244))
            .sync(2_000, 0, 0x08, 1)
            .watch(2_100, byteArrayOf(0x33) + frame.copyOfRange(244, frame.size))
        assertTrue(t.problems().any { "middle of a frame" in it }, t.problems().toString())
    }

    @Test
    fun `connect commands twice, or after the round began, are caught`() {
        val t = Transcript().phoneShort(0, 0x02, 0x05).watchShort(100, 0x02, 0x05).phoneShort(1_000, 0x02, 0x05).watchShort(1_100, 0x02, 0x05)
            .announce(2_000, 0x08).answer(2_100, V3Frame.FRAME_ID_SYNC_TYPES, 5).phoneShort(3_000, 0x02, 0x01)
        val problems = t.problems()
        assertTrue(problems.any { "sent twice" in it }, problems.toString())
        assertTrue(problems.any { "after the announcement" in it }, problems.toString())
    }
}
