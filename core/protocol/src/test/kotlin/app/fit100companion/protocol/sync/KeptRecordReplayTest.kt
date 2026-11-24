package app.fit100companion.protocol.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SportKind
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.parse.ActivityRecordParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeptRecordReplayTest {
    private val run = ProtocolSamples.run()
    private val replay = KeptRecordReplay(ProtocolSamples.ZONE, ActivityRecordParser(ProtocolSamples.CATALOG))

    private fun kept(kind: RawRecordKind, bytes: ByteArray, at: Long = 1L) = RawWatchRecord(kind, at, bytes)

    /** The same record as the watch would send it again, under another frame sequence number (record bytes 9..10). */
    private fun resent(bytes: ByteArray) = bytes.copyOf().also { it[9] = (it[9] + 1).toByte() }

    @Test
    fun `a kept workout decodes into a session with the kept track that belongs to it`() {
        val workout = kept(RawRecordKind.ACTIVITY, RecordFixtures.realTimeActivityRecord(run, dataType = 0x0E))
        val track = kept(RawRecordKind.GPS, RecordFixtures.gpsRecord(run.gpsTrack!!))
        val result = replay.replay(listOf(track, workout))

        val session = result.sessions.single()
        assertEquals(run.startEpochSecond, session.session.startEpochSecond)
        assertEquals(run.gpsTrack, session.session.gpsTrack)
        assertEquals(listOf(workout, track), session.raw, "both records become the session's")
        assertTrue(result.tracks.isEmpty())
    }

    @Test
    fun `a kept pool swim decodes into a session, or lays its laps onto the workout of its start`() {
        val start = run.startLocal
        val swim = kept(RawRecordKind.SWIM, RecordFixtures.swimRecord(start, listOf(listOf(25, 30, 18, 48), listOf(25, 32, 19, 51))))
        val alone = replay.replay(listOf(swim)).sessions.single()
        assertEquals(run.id, alone.session.id)
        assertEquals(SportKind.POOL_SWIMMING, alone.session.sport.kind)
        assertEquals(2, alone.session.swim!!.laps.size)

        val workout = kept(RawRecordKind.ACTIVITY, RecordFixtures.activityRecord(run))
        val joined = replay.replay(listOf(swim, workout)).sessions.single()
        assertEquals(alone.session.swim, joined.session.swim)
        assertEquals(run.summary, joined.session.summary, "the workout leads")
        assertEquals(listOf(workout, swim), joined.raw, "both records become the session's")

        val restored = replay.restore(run.id, listOf(swim))!!
        assertEquals(run.id, restored.session.id, "a swim alone restores under its own id")
    }

    @Test
    fun `empty answers and records that still cannot be read are passed over`() {
        val empty = kept(RawRecordKind.ACTIVITY, SyntheticSync.training.record())
        val emptyTrack = kept(RawRecordKind.GPS, SyntheticSync.gps.record())
        val cut = RecordFixtures.activityRecord(SampleSessions.treadmillRun()).let { kept(RawRecordKind.ACTIVITY, it.copyOf(it.size - 3)) }
        val daily = kept(RawRecordKind.DAILY, SyntheticSync.steps.record())
        val result = replay.replay(listOf(empty, emptyTrack, cut, daily))

        assertTrue(result.sessions.isEmpty())
        assertTrue(result.tracks.isEmpty())
    }

    @Test
    fun `a workout kept twice becomes one session holding both records`() {
        val bytes = RecordFixtures.activityRecord(SampleSessions.treadmillRun())
        val first = kept(RawRecordKind.ACTIVITY, bytes, at = 1)
        val again = kept(RawRecordKind.ACTIVITY, resent(bytes), at = 2)
        val session = replay.replay(listOf(first, again)).sessions.single()

        assertEquals(listOf(first, again), session.raw)
    }

    @Test
    fun `a track whose workout is not among the kept records is handed back for a session saved earlier`() {
        val track = kept(RawRecordKind.GPS, RecordFixtures.gpsRecord(run.gpsTrack!!))
        val result = replay.replay(listOf(track))

        assertTrue(result.sessions.isEmpty())
        assertEquals(listOf(run.gpsTrack to track), result.tracks)
    }

    @Test
    fun `restoring finds only the session the records were saved as`() {
        val workout = kept(RawRecordKind.ACTIVITY, RecordFixtures.activityRecord(run))
        val track = kept(RawRecordKind.GPS, RecordFixtures.gpsRecord(run.gpsTrack!!))
        val restored = replay.restore(run.id, listOf(workout, track))
        assertEquals(run.id, restored?.session?.id)
        assertEquals(run.gpsTrack, restored?.session?.gpsTrack)

        assertNull(replay.restore("session-${run.startEpochSecond + 17}", listOf(workout)), "no real offset puts the start there")
        assertNull(replay.restore("a-title", listOf(workout)))
        assertNull(replay.restore(run.id, listOf(track)), "a track alone is no session")
    }
}
