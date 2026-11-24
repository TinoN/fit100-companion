package app.fit100companion.protocol.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Rule 8 and the limits of rule 9, as the ledger every session of a sync consults before a fetch. */
class SyncLedgerTest {
    private val plan = listOf(SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.SLEEP)

    private fun ledger() = SyncLedger().apply {
        admitAnnouncement(plan)
        announced(plan)
    }

    private fun SyncLedger.fetch(type: SyncDataType, flag: SyncFlag = type.roundFlag): SyncLedger.FetchKind =
        admitFetch(type, flag).also { fetchWritten(type, flag, it) }

    /** A fetch the watch answered and whose close it confirmed, its close answer saying [more]. */
    private fun SyncLedger.answeredAndClosed(type: SyncDataType, flag: SyncFlag = type.roundFlag, more: Boolean = false) {
        answered(type, flag)
        closed(type, flag, more)
    }

    private fun SyncLedger.refuses(type: SyncDataType, flag: SyncFlag = type.roundFlag): String =
        assertFailsWith<RequestRefusedException> { admitFetch(type, flag) }.message!!

    @Test
    fun `each type is asked once in the round, and an answer, empty or not, settles it`() {
        val l = ledger()
        assertEquals(SyncLedger.FetchKind.FIRST, l.fetch(SyncDataType.STEPS))
        l.answeredAndClosed(SyncDataType.STEPS)
        assertEquals(SyncLedger.State.SETTLED, l.state(SyncDataType.STEPS))
        assertTrue("already asked once" in l.refuses(SyncDataType.STEPS))
        assertEquals(1, l.fetches(SyncDataType.STEPS))
    }

    @Test
    fun `nothing is fetched before the sync is announced, and nothing outside its plan`() {
        assertTrue("before the sync was announced" in SyncLedger().refuses(SyncDataType.STEPS))
        assertTrue("not a type of this sync" in ledger().refuses(SyncDataType.GPS))
        assertTrue("not a type of this sync" in ledger().apply { roundEnded() }.refuses(SyncDataType.HEART_RATE, SyncFlag.STORED))
    }

    @Test
    fun `a type whose previous fetch is still open is not fetched again`() {
        val l = ledger()
        l.fetch(SyncDataType.STEPS)
        assertTrue("still open" in l.refuses(SyncDataType.STEPS))
    }

    @Test
    fun `workouts are fetched again only while the close answer says the watch holds more, up to the limit`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.answered(SyncDataType.TRAINING, SyncFlag.STORED)
        assertTrue("already asked once" in l.refuses(SyncDataType.TRAINING), "the data answer says nothing about more; only the close answer does")
        l.closed(SyncDataType.TRAINING, SyncFlag.STORED, more = true)
        assertEquals(SyncLedger.FetchKind.FOLLOW_UP, l.fetch(SyncDataType.TRAINING))
        repeat(Pacing.MAX_FOLLOW_UPS - 1) {
            l.answeredAndClosed(SyncDataType.TRAINING, more = true)
            assertEquals(SyncLedger.FetchKind.FOLLOW_UP, l.fetch(SyncDataType.TRAINING))
        }
        l.answeredAndClosed(SyncDataType.TRAINING, more = true)
        assertEquals(SyncLedger.State.SETTLED, l.state(SyncDataType.TRAINING), "the last follow-up's 'more' admits nothing further")
        l.refuses(SyncDataType.TRAINING)
        assertEquals(1 + Pacing.MAX_FOLLOW_UPS, l.fetches(SyncDataType.TRAINING))
    }

    @Test
    fun `a close answer saying has next 0 ends the workouts`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.answeredAndClosed(SyncDataType.TRAINING, more = false)
        assertEquals(SyncLedger.State.SETTLED, l.state(SyncDataType.TRAINING))
        l.refuses(SyncDataType.TRAINING)
    }

    @Test
    fun `a daily type is not fetched again in the round, whatever its close answer says`() {
        val l = ledger()
        l.fetch(SyncDataType.STEPS)
        l.answeredAndClosed(SyncDataType.STEPS, more = true)
        assertEquals(SyncLedger.State.SETTLED, l.state(SyncDataType.STEPS))
        assertTrue("already asked once" in l.refuses(SyncDataType.STEPS))
    }

    @Test
    fun `silence to the first fetch of a daily type settles it for the round`() {
        val l = ledger()
        l.fetch(SyncDataType.SLEEP)
        l.unanswered(SyncDataType.SLEEP, SyncFlag.TODAY)
        assertEquals(SyncLedger.State.NONE_RECORDED, l.state(SyncDataType.SLEEP))
        l.refuses(SyncDataType.SLEEP)
    }

    @Test
    fun `silence about workouts is a stall`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.unanswered(SyncDataType.TRAINING, SyncFlag.STORED)
        assertEquals(SyncLedger.State.STALLED, l.state(SyncDataType.TRAINING))
    }

    @Test
    fun `silence after a daily type began to answer is a stall`() {
        val l = ledger()
        l.fetch(SyncDataType.STEPS)
        l.answered(SyncDataType.STEPS, SyncFlag.TODAY)
        l.broken(SyncDataType.STEPS, SyncFlag.TODAY)
        l.firstPassDone()
        l.fetch(SyncDataType.STEPS)
        l.unanswered(SyncDataType.STEPS, SyncFlag.TODAY)
        assertEquals(SyncLedger.State.STALLED, l.state(SyncDataType.STEPS))
    }

    @Test
    fun `a stalled type gets one more attempt, and only after every type had its turn`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.broken(SyncDataType.TRAINING, SyncFlag.STORED)
        assertTrue("before every type had its turn" in l.refuses(SyncDataType.TRAINING))
        l.fetch(SyncDataType.STEPS)
        l.answeredAndClosed(SyncDataType.STEPS)
        l.fetch(SyncDataType.SLEEP)
        l.unanswered(SyncDataType.SLEEP, SyncFlag.TODAY)
        assertTrue("before every type had its turn" in l.refuses(SyncDataType.TRAINING), "until the round says its first pass is over")
        l.firstPassDone()
        assertEquals(SyncLedger.FetchKind.RETRY, l.fetch(SyncDataType.TRAINING))
        l.broken(SyncDataType.TRAINING, SyncFlag.STORED)
        assertTrue("used up" in l.refuses(SyncDataType.TRAINING))
        assertEquals(2, l.fetches(SyncDataType.TRAINING))
    }

    @Test
    fun `a silent type is taken for a stall only when the sync reopens it, and then gets one more attempt`() {
        val l = ledger()
        plan.forEach { l.fetch(it) }
        l.answeredAndClosed(SyncDataType.STEPS)
        l.answeredAndClosed(SyncDataType.TRAINING)
        l.unanswered(SyncDataType.SLEEP, SyncFlag.TODAY)
        assertFalse(l.reopen(SyncDataType.STEPS), "only a silent type can be reopened")
        assertTrue(l.reopen(SyncDataType.SLEEP))
        l.firstPassDone()
        assertEquals(SyncLedger.FetchKind.RETRY, l.fetch(SyncDataType.SLEEP))
        l.unanswered(SyncDataType.SLEEP, SyncFlag.TODAY)
        assertEquals(SyncLedger.State.STALLED, l.state(SyncDataType.SLEEP), "silence on the retry is a stall, not none recorded")
        l.refuses(SyncDataType.SLEEP)
    }

    @Test
    fun `a later announcement may only name types of the sync that may still be fetched`() {
        val l = ledger()
        l.fetch(SyncDataType.STEPS)
        l.answeredAndClosed(SyncDataType.STEPS)
        l.fetch(SyncDataType.TRAINING)
        l.broken(SyncDataType.TRAINING, SyncFlag.STORED)
        l.admitAnnouncement(listOf(SyncDataType.TRAINING, SyncDataType.SLEEP))
        assertFailsWith<RequestRefusedException> { l.admitAnnouncement(listOf(SyncDataType.STEPS)) }
        assertFailsWith<RequestRefusedException> { l.admitAnnouncement(listOf(SyncDataType.GPS)) }
    }

    @Test
    fun `a type never asked in the first pass is asked first, and the stalled ones still get their retry`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.broken(SyncDataType.TRAINING, SyncFlag.STORED)
        // The connection failed before steps and sleep could be asked.
        l.firstPassDone()
        assertEquals(SyncLedger.FetchKind.RETRY, l.fetch(SyncDataType.TRAINING))
        assertEquals(SyncLedger.FetchKind.FIRST, l.fetch(SyncDataType.STEPS))
    }

    @Test
    fun `a type the user stopped is not asked again`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.stopped(SyncDataType.TRAINING, SyncFlag.STORED)
        l.refuses(SyncDataType.TRAINING)
    }

    @Test
    fun `stored days are fetched only once the round ended, and the round asks nothing after it`() {
        val l = ledger()
        assertTrue("before the round ended" in l.refuses(SyncDataType.STEPS, SyncFlag.STORED))
        l.roundEnded()
        assertEquals(SyncLedger.FetchKind.STORED, l.fetch(SyncDataType.STEPS, SyncFlag.STORED))
        assertTrue("after the round ended" in l.refuses(SyncDataType.SLEEP), "no round fetch once the history phase began")
        assertTrue("did not leave it with a close answer saying has next 1" in l.refuses(SyncDataType.TRAINING), "workouts the round drained are not asked again")
        assertFailsWith<RequestRefusedException> { l.admitAnnouncement(plan) }
        assertEquals(0, l.fetches(SyncDataType.STEPS), "a stored fetch is no round fetch")
        assertEquals(1, l.storedFetches(SyncDataType.STEPS))
    }

    @Test
    fun `a further stored day is fetched only while the close answer before it said has next 1`() {
        val l = ledger().apply { roundEnded() }
        l.fetch(SyncDataType.SLEEP, SyncFlag.STORED)
        assertTrue("did not say has next 1" in l.refuses(SyncDataType.SLEEP, SyncFlag.STORED), "not while its fetch is open")
        l.answered(SyncDataType.SLEEP, SyncFlag.STORED)
        assertTrue("did not say has next 1" in l.refuses(SyncDataType.SLEEP, SyncFlag.STORED), "not before its close is answered")
        l.closed(SyncDataType.SLEEP, SyncFlag.STORED, more = true)
        assertEquals(SyncLedger.FetchKind.STORED, l.fetch(SyncDataType.SLEEP, SyncFlag.STORED))
        l.answeredAndClosed(SyncDataType.SLEEP, SyncFlag.STORED, more = false)
        assertTrue("did not say has next 1" in l.refuses(SyncDataType.SLEEP, SyncFlag.STORED))
        assertEquals(2, l.storedFetches(SyncDataType.SLEEP))
    }

    @Test
    fun `at most the cap of stored days per type and sync`() {
        val l = ledger().apply { roundEnded() }
        repeat(Pacing.MAX_STORED_RECORDS) {
            assertEquals(SyncLedger.FetchKind.STORED, l.fetch(SyncDataType.STEPS, SyncFlag.STORED))
            l.answeredAndClosed(SyncDataType.STEPS, SyncFlag.STORED, more = true)
        }
        assertTrue("used up" in l.refuses(SyncDataType.STEPS, SyncFlag.STORED))
        assertEquals(SyncLedger.FetchKind.STORED, l.fetch(SyncDataType.SLEEP, SyncFlag.STORED), "the cap is per type")
    }

    @Test
    fun `a stored fetch left unanswered, broken or stopped ends the type's stored days for the sync`() {
        for (end in listOf<SyncLedger.(SyncDataType, SyncFlag) -> Unit>(SyncLedger::unanswered, SyncLedger::broken, SyncLedger::stopped)) {
            val l = ledger().apply { roundEnded() }
            l.fetch(SyncDataType.STEPS, SyncFlag.STORED)
            l.end(SyncDataType.STEPS, SyncFlag.STORED)
            assertTrue("ended for this sync" in l.refuses(SyncDataType.STEPS, SyncFlag.STORED))
            assertEquals(SyncLedger.State.NOT_ASKED, l.state(SyncDataType.STEPS), "the round's state is not touched by the history phase")
        }
    }

    @Test
    fun `workouts and tracks are never asked with the running-day flag`() {
        val l = ledger()
        assertTrue("never asked" in l.refuses(SyncDataType.TRAINING, SyncFlag.TODAY))
        assertFailsWith<IllegalArgumentException> { SyncRequest.Fetch(SyncDataType.GPS, SyncFlag.TODAY) }
        assertFailsWith<IllegalArgumentException> { SyncRequest.Close(SyncDataType.TRAINING, SyncFlag.TODAY) }
    }

    @Test
    fun `the history phase goes on with a workout queue only where the round left it with has next 1`() {
        val l = ledger()
        l.fetch(SyncDataType.TRAINING)
        l.answeredAndClosed(SyncDataType.TRAINING, more = true)
        repeat(Pacing.MAX_FOLLOW_UPS) {
            assertEquals(SyncLedger.FetchKind.FOLLOW_UP, l.fetch(SyncDataType.TRAINING))
            l.answeredAndClosed(SyncDataType.TRAINING, more = true)
        }
        assertTrue("already asked once" in l.refuses(SyncDataType.TRAINING), "never a ninth follow-up in the round")
        assertTrue(l.moreAfterRound(SyncDataType.TRAINING))
        l.roundEnded()

        // The rest of the queue, by the rules of the stored days: one at a time, each only after a close saying has next 1.
        repeat(Pacing.MAX_STORED_RECORDS) {
            assertEquals(SyncLedger.FetchKind.STORED, l.fetch(SyncDataType.TRAINING))
            assertTrue("did not say has next 1" in l.refuses(SyncDataType.TRAINING), "not while its fetch is open")
            l.answeredAndClosed(SyncDataType.TRAINING, more = true)
        }
        assertTrue("used up" in l.refuses(SyncDataType.TRAINING), "at most the cap per sync")
        assertEquals(Pacing.MAX_STORED_RECORDS, l.storedFetches(SyncDataType.TRAINING))
        assertEquals(1 + Pacing.MAX_FOLLOW_UPS, l.fetches(SyncDataType.TRAINING), "a history fetch is no round fetch")
    }

    @Test
    fun `a workout queue the round drained, or whose last fetch stalled, is not asked after the round`() {
        val drained = ledger()
        drained.fetch(SyncDataType.TRAINING)
        drained.answeredAndClosed(SyncDataType.TRAINING, more = false)
        drained.roundEnded()
        assertFalse(drained.moreAfterRound(SyncDataType.TRAINING))
        assertTrue("did not leave it" in drained.refuses(SyncDataType.TRAINING))

        val stalled = ledger()
        stalled.fetch(SyncDataType.TRAINING)
        stalled.answeredAndClosed(SyncDataType.TRAINING, more = true)
        stalled.fetch(SyncDataType.TRAINING)
        stalled.broken(SyncDataType.TRAINING, SyncFlag.STORED)
        stalled.roundEnded()
        assertFalse(stalled.moreAfterRound(SyncDataType.TRAINING), "the last thing heard was a stall, not has next 1")
        assertTrue("did not leave it" in stalled.refuses(SyncDataType.TRAINING))

        val ended = ledger()
        ended.fetch(SyncDataType.TRAINING)
        ended.answeredAndClosed(SyncDataType.TRAINING, more = true)
        ended.roundEnded()
        ended.fetch(SyncDataType.TRAINING)
        ended.unanswered(SyncDataType.TRAINING, SyncFlag.STORED)
        assertTrue("ended for this sync" in ended.refuses(SyncDataType.TRAINING), "a silent history fetch ends the queue for the sync")
        assertEquals(SyncLedger.State.MORE_WAITING, ended.state(SyncDataType.TRAINING), "the round's state is not touched by the history phase")
    }
}
