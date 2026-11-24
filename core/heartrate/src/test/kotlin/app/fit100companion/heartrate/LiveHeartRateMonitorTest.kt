package app.fit100companion.heartrate

import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LiveHeartRateMonitorTest {
    private val link = FakeHeartRateLink()
    private val store = InMemoryHeartRateRecordings()
    private val syncing = MutableStateFlow(false)

    private fun TestScope.monitor(): LiveHeartRateMonitor =
        LiveHeartRateMonitor(link, store, syncing, backgroundScope, backgroundScope, now = { testScheduler.currentTime }).also { runCurrent() }

    private fun TestScope.shownAndLive(monitor: LiveHeartRateMonitor, bpm: Int = 70) {
        monitor.setShown(true)
        runCurrent()
        link.send(bpm)
        runCurrent()
    }

    /** One reading a second, the pace of the Fit100 M. */
    private fun TestScope.sendEverySecond(vararg bpm: Int) = bpm.forEach {
        advanceTimeBy(1_000)
        link.send(it)
        runCurrent()
    }

    private val LiveHeartRateMonitor.status get() = state.value.status

    @Test
    fun `connects only while the screen is shown and shows each reading as it arrives`() = runTest {
        val monitor = monitor()
        assertEquals(LiveStatus.Idle, monitor.status)
        assertEquals(0, link.opens, "nothing connects before the screen is shown")

        monitor.setShown(true)
        runCurrent()
        assertTrue(link.connected)
        assertEquals(LiveStatus.Listening, monitor.status)

        link.send(72)
        runCurrent()
        assertEquals(LiveStatus.Live, monitor.status)
        assertEquals(72, monitor.state.value.bpm)

        advanceTimeBy(1_000)
        link.sendRaw(byteArrayOf(0x01, 0x2C, 0x01)) // 16-bit form: 300
        runCurrent()
        assertEquals(300, monitor.state.value.bpm)

        monitor.setShown(false)
        runCurrent()
        assertFalse(link.connected, "leaving the screen closes the connection")
        assertEquals(LiveStatus.Idle, monitor.status)
        assertNull(monitor.state.value.bpm)
        assertEquals(1, link.opens)
    }

    @Test
    fun `the trend holds the readings of the last two minutes`() = runTest {
        val monitor = monitor()
        monitor.setShown(true)
        runCurrent()
        sendEverySecond(*IntArray(150) { 60 + it % 40 })
        val trend = monitor.state.value.trend
        assertEquals(121, trend.size)
        assertEquals(30_000L, trend.first().atEpochMillis)
        assertEquals(150_000L, trend.last().atEpochMillis)
    }

    @Test
    fun `without readings for a while it says the broadcast seems off, and recovers when they come`() = runTest {
        val monitor = monitor()
        monitor.setShown(true)
        runCurrent()
        advanceTimeBy(7_900)
        assertEquals(LiveStatus.Listening, monitor.status)
        advanceTimeBy(200)
        assertEquals(LiveStatus.NoSignal, monitor.status, "no reading within 8 s of subscribing")
        assertTrue(link.connected, "it keeps listening")

        link.send(90)
        runCurrent()
        assertEquals(LiveStatus.Live, monitor.status)
        advanceTimeBy(8_100)
        assertEquals(LiveStatus.NoSignal, monitor.status, "readings stopped for 8 s")
        assertNull(monitor.state.value.bpm)
        assertEquals(16_100L, monitor.state.value.atEpochMillis, "the trend runs up to when the readings stopped being expected")
        assertEquals(8_100L, monitor.state.value.trend.last().atEpochMillis)
    }

    @Test
    fun `a measurement without a reading means no contact and is not recorded`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        monitor.startRecording()
        sendEverySecond(80)
        advanceTimeBy(1_000)
        link.sendRaw(byteArrayOf(0x00, 0x00)) // 0 bpm
        runCurrent()
        assertEquals(LiveStatus.NoContact, monitor.status)
        assertNull(monitor.state.value.bpm)
        link.sendRaw(byteArrayOf(0x04, 85)) // contact supported but not detected
        runCurrent()
        assertEquals(LiveStatus.NoContact, monitor.status)
        sendEverySecond(84)
        assertEquals(LiveStatus.Live, monitor.status)

        monitor.stopRecording()
        assertEquals(2, (monitor.state.value.lastResult as RecordingResult.Saved).summary.sampleCount)
    }

    @Test
    fun `never connects while a sync runs, and gives the watch back to a sync that starts`() = runTest {
        syncing.value = true
        val monitor = monitor()
        monitor.setShown(true)
        runCurrent()
        assertEquals(LiveStatus.WaitingForSync, monitor.status)
        advanceTimeBy(120_000)
        assertEquals(0, link.opens, "the live connection waits for the sync")

        syncing.value = false
        runCurrent()
        assertTrue(link.connected, "and connects once the sync has ended")

        link.send(70)
        runCurrent()
        syncing.value = true
        runCurrent()
        assertFalse(link.connected, "a sync that starts closes the live connection at once")
        assertEquals(LiveStatus.WaitingForSync, monitor.status)
        assertEquals(1, link.opens)
    }

    @Test
    fun `a watch out of reach is tried three times, then waits for the user to retry`() = runTest {
        link.unreachable = true
        val monitor = monitor()
        monitor.setShown(true)
        runCurrent()
        assertEquals(LiveStatus.Connecting, monitor.status)
        advanceTimeBy(15_100)
        assertEquals(LiveStatus.Reconnecting, monitor.status)
        assertEquals(1, link.opens)
        advanceTimeBy(2_000)
        assertEquals(2, link.opens)
        advanceTimeBy(15_000 + 2_000 + 15_000)
        assertEquals(3, link.opens)
        assertEquals(LiveStatus.Failed(HeartRateProblem.NOT_REACHED), monitor.status)

        advanceTimeBy(300_000)
        assertEquals(3, link.opens, "after giving up, nothing more until the user asks")

        link.unreachable = false
        monitor.retry()
        runCurrent()
        assertTrue(link.connected)
        assertEquals(LiveStatus.Listening, monitor.status)
    }

    @Test
    fun `a problem the user has to solve is not retried on its own`() = runTest {
        link.failNext += HeartRateProblem.NO_PERMISSION
        val monitor = monitor()
        monitor.setShown(true)
        runCurrent()
        assertEquals(LiveStatus.Failed(HeartRateProblem.NO_PERMISSION), monitor.status)
        advanceTimeBy(60_000)
        assertEquals(1, link.opens)

        monitor.retry()
        runCurrent()
        assertTrue(link.connected)
    }

    @Test
    fun `retry does nothing while the link works`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        monitor.retry()
        runCurrent()
        assertEquals(1, link.opens)
        assertEquals(LiveStatus.Live, monitor.status)
    }

    @Test
    fun `a lost link is opened again and the recording carries on`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        monitor.startRecording()
        sendEverySecond(100, 110)

        link.drop()
        runCurrent()
        assertEquals(LiveStatus.Reconnecting, monitor.status)
        assertNull(monitor.state.value.bpm)
        assertTrue(monitor.state.value.recording != null, "the recording keeps running")

        advanceTimeBy(2_100)
        assertTrue(link.connected)
        assertEquals(2, link.opens)
        sendEverySecond(120)

        monitor.stopRecording()
        runCurrent()
        val saved = store.recordings().first().single()
        assertEquals(listOf(100, 110, 120), store.samples(saved.id).map { it.bpm })
    }

    @Test
    fun `a link lost again and again is given up after three attempts in a row`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        link.drop()
        runCurrent()
        link.unreachable = true
        advanceTimeBy(2_000 + 15_000 + 2_000 + 15_000 + 100)
        assertEquals(LiveStatus.Failed(HeartRateProblem.NOT_REACHED), monitor.status)
        assertEquals(3, link.opens, "the attempt that worked counts as the first of three")
    }

    @Test
    fun `a recording keeps every reading with its time and saves its summary`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        val start = testScheduler.currentTime
        monitor.startRecording()
        assertEquals(LiveRecording(start, 0, null), monitor.state.value.recording)

        val bpm = IntArray(25) { 100 + it * 2 } // 100..148
        sendEverySecond(*bpm)
        val live = monitor.state.value.recording!!
        assertEquals(25_000L, live.elapsedMillis)
        assertEquals(25, live.soFar?.sampleCount)
        assertEquals(1, store.unfinished().size, "the recording is written as it goes")

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(30_000L, monitor.state.value.recording?.elapsedMillis, "the elapsed time runs on between readings")
        monitor.stopRecording()
        runCurrent()

        val expected = HeartRateSummary(start, start + 30_000, minBpm = 100, maxBpm = 148, averageBpm = 124, sampleCount = 25)
        assertEquals(RecordingResult.Saved(expected), monitor.state.value.lastResult)
        assertNull(monitor.state.value.recording)
        val saved = store.recordings().first().single()
        assertEquals(expected, saved.summary)
        assertEquals(bpm.mapIndexed { i, value -> HeartRateSample(start + 1_000L * (i + 1), value) }, store.samples(saved.id))
        assertTrue(store.unfinished().isEmpty())
    }

    @Test
    fun `leaving the screen while recording saves the recording`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        monitor.startRecording()
        sendEverySecond(90, 95, 99)
        monitor.close()
        runCurrent()

        assertFalse(link.connected)
        assertEquals(LiveStatus.Idle, monitor.status)
        val saved = store.recordings().first().single()
        assertEquals(3, saved.summary.sampleCount)
        assertEquals(3_000L, saved.summary.durationMillis)
        assertEquals(RecordingResult.Saved(saved.summary), monitor.state.value.lastResult)
    }

    @Test
    fun `a recording stopped before any reading keeps nothing`() = runTest {
        val monitor = monitor()
        shownAndLive(monitor)
        monitor.startRecording()
        advanceTimeBy(3_000)
        monitor.stopRecording()
        runCurrent()
        assertEquals(RecordingResult.Empty, monitor.state.value.lastResult)
        assertTrue(store.recordings().first().isEmpty())
        assertTrue(store.unfinished().isEmpty())
    }

    @Test
    fun `no recording starts while the screen is not shown`() = runTest {
        val monitor = monitor()
        monitor.startRecording()
        runCurrent()
        assertNull(monitor.state.value.recording)
        assertTrue(store.unfinished().isEmpty())
    }

    @Test
    fun `a recording the app could not finish is finished from the readings it kept`() = runTest {
        val id = store.begin(1_000)
        store.append(id, listOf(HeartRateSample(2_000, 80), HeartRateSample(3_000, 100)))
        val empty = store.begin(5_000)
        monitor()

        assertEquals(listOf(id), store.recordings().first().map { it.id })
        assertEquals(HeartRateSummary(1_000, 3_000, 80, 100, 90, 2), store.recording(id)?.summary)
        assertNull(store.recording(empty))
        assertTrue(store.unfinished().isEmpty())
    }
}
