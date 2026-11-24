package app.fit100companion.meditation

import app.fit100companion.heartrate.FakeHeartRateLink
import app.fit100companion.heartrate.LiveHeartRateMonitor
import app.fit100companion.heartrate.LiveStatus
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MeditationSitsTest {
    private val store = InMemoryMeditationStore()
    private val quiet = FakeQuietMode()
    private val saved = mutableListOf<MeditationSession>()
    private var keptRunning = 0

    /** How far the sleep-proof clock ran ahead of the coroutine scheduler, as when the phone slept. */
    private var clockAhead = 0L

    private lateinit var gongs: FakeGongPlayer

    private fun TestScope.sits(heartRate: SitHeartRateSource? = null): MeditationSits {
        gongs = FakeGongPlayer(now = { testScheduler.currentTime + clockAhead })
        return MeditationSits(
            store = store,
            gongs = gongs,
            quiet = quiet,
            heartRate = heartRate,
            scope = backgroundScope,
            elapsedMillis = { testScheduler.currentTime + clockAhead },
            wallMillis = { WALL_START + testScheduler.currentTime + clockAhead },
            zone = { ZoneId.of("Europe/Berlin") },
            keepRunning = { keptRunning++ },
            onSaved = { saved += it },
        )
    }

    /** Runs the scheduler up to [millis] after the test's start, including what is due then. */
    private fun TestScope.at(millis: Long) {
        advanceTimeBy(millis - testScheduler.currentTime)
        runCurrent()
    }

    @Test
    fun `a plain sit sounds the start gong after the settle moment and the end gong after the main sit`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 1), SitOptions())
        runCurrent()
        assertEquals(1, keptRunning, "the app is asked to keep running")
        at(7_999)
        assertEquals(emptyList(), gongs.struck)
        at(8_000)
        assertEquals(listOf(Gong.START to 8_000L), gongs.struck)
        at(67_999)
        assertEquals(1, gongs.struck.size)
        at(68_000)
        assertEquals(listOf(Gong.START to 8_000L, Gong.END to 68_000L), gongs.struck)

        val result = assertIs<SitResult.Saved>(assertIs<SitState.Finished>(sits.state.value).result)
        val expected = MeditationSession(
            id = MeditationSession.idFor(WALL_START + 8_000),
            startEpochMillis = WALL_START + 8_000,
            utcOffsetSeconds = 3_600,
            endEpochMillis = WALL_START + 68_000,
            settleSeconds = 8,
            plannedMainSeconds = 60,
            plannedMettaSeconds = null,
            mainSeconds = 60,
            mettaSeconds = 0,
            completed = true,
        )
        assertEquals(expected, result.session)
        assertEquals(listOf(expected), store.sessions().first())
        assertEquals(listOf(expected), saved)
    }

    @Test
    fun `with Metta a mid gong sounds between the main sit and Metta, and both are kept`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 5, mainMinutes = 2, mettaMinutes = 1), SitOptions())
        at(5_000)
        assertEquals(SitPhase.MAIN, (sits.state.value as SitState.Running).position.phase)
        at(125_000)
        assertEquals(SitPhase.METTA, (sits.state.value as SitState.Running).position.phase)
        at(185_000)
        assertEquals(listOf(Gong.START to 5_000L, Gong.MID to 125_000L, Gong.END to 185_000L), gongs.struck)
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(120L, session.mainSeconds)
        assertEquals(60L, session.mettaSeconds)
        assertEquals(60L, session.plannedMettaSeconds)
        assertTrue(session.completed)
        assertEquals(180L, session.durationSeconds)
        assertEquals(WALL_START + 185_000, session.endEpochMillis)
    }

    @Test
    fun `the settle moment counts down before anything is kept`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(3_000)
        val settling = assertIs<SitState.Running>(sits.state.value).position
        assertEquals(SitPhase.SETTLING, settling.phase)
        assertEquals(5_000L, settling.phaseRemainingMillis)
        assertEquals(emptyList(), store.unfinished(), "the sit begins with the start gong")
        at(8_000)
        val begun = store.unfinished().single()
        assertEquals(WALL_START + 8_000, begun.startEpochMillis)
        assertEquals(600L, begun.plannedMainSeconds)
        assertTrue(sits.active.value)
    }

    @Test
    fun `the time left shows every second`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        val shown = mutableListOf<Long>()
        repeat(4) {
            at(it * 1_000L)
            shown += (sits.state.value as SitState.Running).position.phaseRemainingMillis
        }
        assertEquals(listOf(60_000L, 59_000L, 58_000L, 57_000L), shown)
    }

    @Test
    fun `ending in the settle moment keeps nothing and sounds no gong`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(4_000)
        assertTrue(quiet.quiet)
        sits.stop()
        runCurrent()
        assertEquals(SitState.Idle, sits.state.value)
        assertEquals(emptyList(), gongs.struck)
        assertEquals(emptyList(), store.sessions().first())
        assertEquals(emptyList(), store.unfinished())
        assertFalse(quiet.quiet, "interruptions are back at once")
        assertFalse(sits.active.value)
    }

    @Test
    fun `ending early keeps the time sat, without an end gong`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10, mettaMinutes = 10), SitOptions())
        at(8_000 + 150_000)
        sits.stop()
        runCurrent()
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(150L, session.mainSeconds)
        assertEquals(0L, session.mettaSeconds)
        assertEquals(600L, session.plannedMettaSeconds, "Metta was planned, though it never began")
        assertFalse(session.completed)
        assertEquals(listOf(Gong.START), gongs.struck.map { it.first })
        assertEquals(1, gongs.silenced, "a gong still ringing fades away")
        assertFalse(quiet.quiet)
        assertFalse(sits.active.value, "nothing rings out after an early end")
    }

    @Test
    fun `ending in Metta keeps both parts as far as they ran`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 2, mettaMinutes = 5), SitOptions())
        at(120_000 + 45_000)
        sits.stop()
        runCurrent()
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(120L to 45L, session.mainSeconds to session.mettaSeconds)
    }

    @Test
    fun `a sit ended within its first minute is kept as ended early, however short`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(8_000 + 30_000)
        sits.stop()
        runCurrent()
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(30L, session.mainSeconds)
        assertFalse(session.completed)
        assertEquals(listOf(session), store.sessions().first(), "it counts as a sit")
        assertEquals(listOf(session), saved)
        assertEquals(emptyList(), store.unfinished())
    }

    @Test
    fun `the user can discard a sit that ran under a minute, and nothing is kept`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(8_000 + 30_000)
        assertTrue((sits.state.value as SitState.Running).discardable)
        sits.stop(discard = true)
        runCurrent()
        assertEquals(SitState.Idle, sits.state.value)
        assertEquals(emptyList(), store.sessions().first())
        assertEquals(emptyList(), store.unfinished(), "the sit noted from its start gong is removed again")
        assertEquals(emptyList(), saved)
        assertFalse(sits.active.value)
        assertFalse(quiet.quiet)
    }

    @Test
    fun `a sit that ran a minute or more is kept even when the user asks to discard it`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(8_000 + 59_000)
        assertTrue((sits.state.value as SitState.Running).discardable)
        at(8_000 + 60_000)
        assertFalse((sits.state.value as SitState.Running).discardable, "the dialog stops offering Discard at a minute")
        sits.stop(discard = true)
        runCurrent()
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(60L, session.mainSeconds)
        assertFalse(session.completed)
        assertEquals(listOf(session), store.sessions().first())
    }

    @Test
    fun `discard is not offered in the settle moment, where nothing is kept anyway`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(4_000)
        assertFalse((sits.state.value as SitState.Running).discardable)
    }

    @Test
    fun `the phone stays quiet and the sit active until the end gong has rung out`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions(quiet = true))
        runCurrent()
        assertTrue((sits.state.value as SitState.Running).quiet)
        at(60_000)
        assertIs<SitState.Finished>(sits.state.value)
        assertTrue(quiet.quiet)
        assertTrue(sits.active.value)
        at(60_000 + gongs.ringOutMillis - 1)
        assertTrue(sits.active.value)
        at(60_000 + gongs.ringOutMillis)
        assertFalse(sits.active.value)
        assertFalse(quiet.quiet)
    }

    @Test
    fun `without quiet mode, or without the phone's permission, the sit runs as usual`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions(quiet = false))
        runCurrent()
        assertEquals(0, quiet.hushes)
        assertFalse((sits.state.value as SitState.Running).quiet)
        at(80_000)
        quiet.granted = false
        sits.dismiss()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions(quiet = true))
        at(160_000)
        assertEquals(2, store.sessions().first().size)
        assertEquals(0, quiet.hushes)
    }

    @Test
    fun `ending after the end gong, while it rings out, leaves the completed sit as it is`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        at(62_000)
        sits.stop()
        runCurrent()
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertTrue(session.completed)
        assertTrue(store.sessions().first().single().completed)
        assertEquals(0, gongs.silenced, "the end gong rings out")
        assertTrue(sits.active.value)
        at(60_000 + gongs.ringOutMillis)
        assertFalse(sits.active.value)
    }

    @Test
    fun `no second sit starts while the last gong still rings`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        at(61_000)
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        runCurrent()
        assertIs<SitState.Finished>(sits.state.value)
        assertEquals(1, keptRunning)
    }

    @Test
    fun `a gong the phone slept through sounds at once when it wakes, and only once`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 2, mettaMinutes = 1), SitOptions())
        at(10_000)
        // The phone slept for two minutes while the scheduler stood still.
        clockAhead = 120_000
        at(11_000)
        assertEquals(listOf(Gong.START, Gong.MID), gongs.struck.map { it.first })
        assertEquals(SitPhase.METTA, (sits.state.value as SitState.Running).position.phase)
        at(70_000)
        assertEquals(listOf(Gong.START, Gong.MID, Gong.END), gongs.struck.map { it.first })
    }

    @Test
    fun `a running sit is noted every 15 seconds, so an interrupted one keeps its time`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 30), SitOptions())
        at(8_000 + 3 * 60_000 + 20_000)
        val noted = store.unfinished().single()
        assertEquals(195L, noted.mainSeconds, "the last note was at 195 s")
        assertEquals(WALL_START + 8_000 + 195_000, noted.endEpochMillis)
        store.finishInterrupted()
        val kept = store.sessions().first().single()
        assertEquals(195L, kept.mainSeconds)
        assertFalse(kept.completed)
    }

    @Test
    fun `a short sit the app stopped during is kept too, from its last note`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 30), SitOptions())
        at(8_000 + 40_000)
        store.finishInterrupted()
        val kept = store.sessions().first().single()
        assertEquals(30L, kept.mainSeconds)
        assertFalse(kept.completed)
    }

    @Test
    fun `a sit ended in the settle moment leaves nothing for the next start to finish`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(6_000)
        sits.stop()
        runCurrent()
        store.finishInterrupted()
        assertEquals(emptyList(), store.sessions().first())
    }

    @Test
    fun `the gong is prepared once at Start and freed after the last gong has rung out`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1, mettaMinutes = 1), SitOptions())
        runCurrent()
        assertEquals(1, gongs.prepared)
        at(120_000)
        assertEquals(0, gongs.released, "the end gong still rings")
        at(120_000 + gongs.ringOutMillis)
        assertEquals(1, gongs.released)
        assertEquals(1, gongs.prepared, "not prepared again for each gong")
    }

    @Test
    fun `a running sit tells the screen when its phase ends on the timer's clock, for a ring that moves between ticks`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 10), SitOptions())
        at(3_400)
        val settling = sits.state.value as SitState.Running
        assertEquals(8_000L, settling.phaseEndsAtMillis, "the settle moment ends 8 s after Start")
        at(8_000 + 5_000)
        val main = sits.state.value as SitState.Running
        assertEquals(8_000L + 600_000, main.phaseEndsAtMillis, "the main sit ends at a fixed moment, whatever the tick")
        at(8_000 + 9_000)
        assertEquals(main.phaseEndsAtMillis, (sits.state.value as SitState.Running).phaseEndsAtMillis)
    }

    @Test
    fun `a sit the phone could not store is shown as not saved`() = runTest {
        val sits = sits()
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        runCurrent()
        store.failing = true
        at(60_000)
        val result = assertIs<SitResult.NotSaved>((sits.state.value as SitState.Finished).result)
        assertEquals(60L, result.session.mainSeconds)
        assertEquals(emptyList(), saved)
    }

    @Test
    fun `the watch's heart rate is recorded from the start gong to the end, into the sit`() = runTest {
        val link = FakeHeartRateLink()
        val source = SitHeartRateSource { recordings, scope, persistScope ->
            LiveHeartRateMonitor(link, recordings, flowOf(false), scope, persistScope, now = { WALL_START + testScheduler.currentTime })
        }
        val sits = sits(source)
        sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 1), SitOptions(recordHeartRate = true))
        runCurrent()
        assertTrue(link.connected, "connected in the settle moment, ready by the start gong")
        link.send(80)
        at(1_000)
        assertEquals(80, (sits.state.value as SitState.Running).heartRate?.bpm)
        assertEquals(LiveStatus.Live, (sits.state.value as SitState.Running).heartRate?.status)
        at(8_000)
        val bpms = listOf(72, 70, 66, 64, 62, 61, 60, 60, 59, 58, 58, 57)
        bpms.forEachIndexed { i, bpm ->
            at(9_000L + i * 4_000)
            link.send(bpm)
            runCurrent()
        }
        at(68_000)
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertEquals(MeditationHeartRate(averageBpm = 62, minBpm = 57, maxBpm = 72, sampleCount = bpms.size), session.heartRate)
        val samples = store.heartRate(session.id)
        assertEquals(bpms, samples.map { it.bpm }, "the reading before the start gong is not part of the sit")
        assertEquals(HeartRateSample(WALL_START + 9_000, 72), samples.first())
        assertFalse(link.connected, "the connection closes with the sit")
    }

    @Test
    fun `without the watch the heart-rate option leaves the sit as it is`() = runTest {
        val link = FakeHeartRateLink().apply { unreachable = true }
        val source = SitHeartRateSource { recordings, scope, persistScope ->
            LiveHeartRateMonitor(link, recordings, flowOf(false), scope, persistScope, now = { WALL_START + testScheduler.currentTime })
        }
        val sits = sits(source)
        sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions(recordHeartRate = true))
        at(60_000)
        val session = assertIs<SitResult.Saved>((sits.state.value as SitState.Finished).result).session
        assertNull(session.heartRate)
        assertEquals(listOf(Gong.START, Gong.END), gongs.struck.map { it.first })
    }

    private companion object {
        /** 2015-11-18 07:00:00 in Berlin. */
        const val WALL_START = 1_447_826_400_000L
    }
}
