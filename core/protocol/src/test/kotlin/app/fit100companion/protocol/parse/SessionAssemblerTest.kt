package app.fit100companion.protocol.parse

import app.fit100companion.model.SampleSessions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionAssemblerTest {
    private val run = SampleSessions.outdoorRun()
    private val track = run.gpsTrack!!
    private val bare = run.copy(gpsTrack = null)
    private val other = SampleSessions.treadmillRun()

    @Test
    fun `a track joins the session whose time span contains its start`() {
        val result = SessionAssembler.attach(listOf(other, bare), listOf(track))
        assertEquals(track, result.sessions[1].gpsTrack)
        assertNull(result.sessions[0].gpsTrack)
        assertEquals(emptyList(), result.unmatchedTracks)
    }

    @Test
    fun `tracks far from any session stay unmatched`() {
        val far = track.copy(startEpochSecond = run.startEpochSecond + 10 * 86_400)
        val result = SessionAssembler.attach(listOf(bare), listOf(far))
        assertNull(result.sessions.single().gpsTrack)
        assertEquals(listOf(far), result.unmatchedTracks)
    }

    @Test
    fun `a second track for the same session is not silently merged`() {
        val second = track.copy(startEpochSecond = track.startEpochSecond + 60)
        val result = SessionAssembler.attach(listOf(bare), listOf(track, second))
        assertEquals(track, result.sessions.single().gpsTrack)
        assertEquals(listOf(second), result.unmatchedTracks)
    }

    @Test
    fun `empty tracks are dropped`() {
        val result = SessionAssembler.attach(listOf(bare), listOf(track.copy(points = emptyList())))
        assertNull(result.sessions.single().gpsTrack)
        assertEquals(emptyList(), result.unmatchedTracks)
    }
}
