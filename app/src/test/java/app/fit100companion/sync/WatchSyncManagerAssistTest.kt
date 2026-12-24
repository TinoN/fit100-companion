package app.fit100companion.sync

import app.fit100companion.assist.AssistAttempt
import app.fit100companion.assist.AssistData
import app.fit100companion.assist.AssistDownloadException
import app.fit100companion.assist.AssistFetch
import app.fit100companion.assist.AssistPolicy
import app.fit100companion.assist.AssistRecord
import app.fit100companion.assist.AssistSource
import app.fit100companion.assist.AssistStatus
import app.fit100companion.assist.AssistStore
import app.fit100companion.assist.AssistSuccess
import app.fit100companion.assist.FetchedFile
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.assist.AssistTransfer
import app.fit100companion.protocol.assist.EpoContainer
import app.fit100companion.protocol.assist.IcoeAssist
import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.WatchMessage
import app.fit100companion.protocol.sync.FakeGattWatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * GPS assist updates through the sync manager, against a scripted watch that takes the file: by
 * hand or after a complete sync, on a connection of its own, and every attempt kept with its log.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchSyncManagerAssistTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-25T09:00:00Z"), ZoneId.of("Europe/Berlin"))
    private val now = clock.millis()
    private val watch = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")

    /** A watch that takes a file transfer: it answers each step and keeps what it received. */
    private class TransferWatch(var gpsState: Int = 0) {
        val received = mutableListOf<Byte>()
        val keys = mutableListOf<String>()
        var endSum: Long? = null
        var prn = 10
        private var pieces = 0

        fun answer(packet: ShortPacket): ShortPacket? {
            keys += "%02x%02x".format(packet.command, packet.key)
            return when {
                packet.command == 0x02 && packet.key == 0xA5 -> ShortPacket(0x02, 0xA5, byteArrayOf(gpsState.toByte(), 1, 0))
                packet.command == AssistTransfer.CONNECTION_COMMAND && packet.key == AssistTransfer.CONNECTION_KEY -> ShortPacket(0x03, 0x35, byteArrayOf(1, 6))
                packet.command != AssistTransfer.COMMAND -> null
                packet.key == AssistTransfer.KEY_START -> ShortPacket(0xD1, 0x01, byteArrayOf(0))
                packet.key == AssistTransfer.KEY_PRN -> ShortPacket(0xD1, 0x05, byteArrayOf(0, prn.toByte()))
                packet.key == AssistTransfer.KEY_PIECE -> {
                    received += packet.payload.drop(1)
                    val offset = received.size
                    if (++pieces % prn != 0) return null
                    ShortPacket(0xD1, 0x02, byteArrayOf(0, 0, 0, 0, 0) + ByteArray(4) { (offset ushr (8 * it)).toByte() })
                }
                packet.key == AssistTransfer.KEY_END -> {
                    endSum = (0..3).fold(0L) { acc, i -> acc or ((packet.payload[i].toLong() and 0xFF) shl (8 * i)) }
                    ShortPacket(0xD1, 0x03, byteArrayOf(0))
                }
                else -> null
            }
        }
    }

    /** Serves the four files, generated [ageMillis] before now, with their MD5 as ETag. */
    private inner class Server(var ageMillis: Long = 30 * 60_000L) : AssistSource {
        var failure: Exception? = null
        var downloads = 0
        override var origin: String? = "assist.example.org"
        override suspend fun fetch(name: String): FetchedFile {
            failure?.let { throw it }
            downloads++
            val seconds = (now - ageMillis) / 1000
            val bytes = byteArrayOf(1, 0) + ByteArray(4) { (seconds ushr (8 * (3 - it))).toByte() } + ByteArray(250 + name.length) { (it + name.hashCode()).toByte() }
            return FetchedFile(name, bytes, "\"${AssistFetch.digest("MD5", bytes)}\"")
        }
    }

    private inner class Rig(scope: TestScope, record: AssistRecord = AssistRecord()) {
        val settings = InMemorySettings(sampleMode = true)
        val transports = mutableListOf<FakeGattWatch>()
        val transfer = TransferWatch()
        val store = AssistStore.InMemory(record)
        val server = Server()
        val phases = mutableListOf<WatchPhase>()

        /** Another device holds the watch: every connect from now on waits in vain. */
        var heldElsewhere = false
        val manager = WatchSyncManager(
            settings = settings,
            transportFor = {
                FakeGattWatch(scope.backgroundScope).also { fake ->
                    fake.watch.records[0x08] = listOf(steps)
                    fake.watch.otherAnswer = { transfer.answer(it) }
                    fake.heldElsewhere = heldElsewhere
                    transports += fake
                }
            },
            save = { SyncSaved.NONE },
            scope = scope,
            clock = clock,
            timeSource = scope.testScheduler.timeSource,
            logHeader = listOf("App: test"),
            assistData = AssistData(store, server),
        )

        init {
            manager.pair(watch)
            scope.backgroundScope.launchCollect(manager) { phases += it.phase }
        }
    }

    private val steps = RecordFixtures.dailyRecord(0x08, RecordFixtures.stepsHead(2026, 11, 25, 15), RecordFixtures.stepsItem(40, 1, 30, 2))

    private fun FakeGattWatch.framedWrites(): Int {
        val decoder = NotificationDecoder()
        return written.flatMap { decoder.feed(it) }.count { it is WatchMessage.Frame }
    }

    /** A push confirmed [daysAgo] days ago of files generated then, with the GPS at rest in state 0. */
    private fun pushedBefore(daysAgo: Double) = AssistRecord(
        lastSuccess = AssistSuccess(now - (daysAgo * 86_400_000).toLong(), now - (daysAgo * 86_400_000).toLong(), idleGpsState = 0),
        lastAttempt = AssistAttempt(now - (daysAgo * 86_400_000).toLong(), manual = true, outcome = AssistAttempt.SUCCESS),
    )

    @Test
    fun `by hand - download, merge, a connection of its own, the file whole, then the record and the log`() = runTest {
        val rig = Rig(this)
        rig.manager.updateAssistData()
        advanceUntilIdle()

        val push = rig.transports.single()
        assertEquals(0, push.framedWrites(), "no sync request on the push's connection")
        assertEquals(1, push.closeCount, "disconnected after")
        val file = assertNotNull(rig.store.loadFile())
        assertEquals(IcoeAssist.FILES, EpoContainer.entries(file).map { it.name })
        assertContentEquals(file, rig.transfer.received.toByteArray(), "the watch got the merged file whole")
        assertEquals(AssistTransfer.byteSum(file), rig.transfer.endSum)
        assertEquals("02a5", rig.transfer.keys.first())
        assertEquals("02a5", rig.transfer.keys.last())

        val record = rig.manager.assist.value!!
        val success = assertNotNull(record.lastSuccess)
        assertEquals(0, success.idleGpsState, "the GPS state at rest is learned from the user's update")
        assertEquals(AssistAttempt.SUCCESS, record.lastAttempt?.outcome)
        assertEquals(AssistStatus.CURRENT, AssistPolicy.status(record, now))
        assertEquals(rig.store.load(), record, "kept in the store")
        val log = rig.manager.assistLog().orEmpty()
        assertTrue("Result: success" in log, log)
        assertTrue("> assist start" in log)
        assertTrue("Source: assist.example.org (Rx Networks StarCourse" in log, log)
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
        assertTrue(rig.phases.any { it is WatchPhase.UpdatingAssist && it.total > 0 && it.acknowledged == 0 }, "the pieces' total shows from the moment the connection is up")
        assertTrue(rig.phases.any { it is WatchPhase.UpdatingAssist && it.total > 0 && it.acknowledged == it.total }, "progress reaches every piece")

        rig.manager.updateAssistData()
        advanceUntilIdle()
        assertEquals(1, rig.transports.size, "never twice a day")
    }

    @Test
    fun `a complete sync sends fresh data when none was ever sent or the last is a day old, without an idle moment`() = runTest {
        for (record in listOf(AssistRecord(), pushedBefore(1.0), pushedBefore(4.0))) {
            val rig = Rig(this, record)
            rig.manager.syncNow()
            advanceUntilIdle()

            assertEquals(2, rig.transports.size, "the sync's connection, then the update's own for $record")
            assertEquals(0, rig.transports[1].framedWrites())
            assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind, "the sync keeps its outcome")
            val now = rig.manager.assist.value!!
            assertEquals(AssistAttempt.SUCCESS, now.lastAttempt?.outcome)
            assertEquals(false, now.lastAttempt?.manual)
            runCurrent()
            assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
            val busy = rig.phases.dropWhile { !it.busy }.dropLastWhile { !it.busy }
            assertTrue(busy.all { it.busy }, "never idle in between: ${rig.phases}")
            val update = busy.indexOfFirst { it is WatchPhase.UpdatingAssist }
            assertTrue(busy.drop(update).all { it is WatchPhase.UpdatingAssist }, "its own phase to the end: ${rig.phases}")
            assertTrue("Started: after a sync" in rig.manager.assistLog().orEmpty())

            rig.manager.syncNow()
            advanceUntilIdle()
            assertEquals(3, rig.transports.size, "not again the same day")
        }
    }

    @Test
    fun `a sync leaves fresh data alone, and without a download address sends none`() = runTest {
        for ((record, origin) in listOf(pushedBefore(0.9) to "assist.example.org", AssistRecord() to null)) {
            val rig = Rig(this, record)
            rig.server.origin = origin
            rig.manager.syncNow()
            advanceUntilIdle()
            assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
            assertEquals(1, rig.transports.size)
            assertEquals(0, rig.server.downloads)
            assertEquals(record, rig.manager.assist.value)
            assertNull(rig.manager.assistLog())
        }
    }

    @Test
    fun `a sync that does not complete starts no update`() = runTest {
        val rig = Rig(this)
        rig.heldElsewhere = true
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.NOT_CONNECTED, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(0, rig.server.downloads)
    }

    @Test
    fun `a failed download or a GPS in use leaves the sync complete, and the next sync tries again`() = runTest {
        val rig = Rig(this)
        rig.server.failure = java.net.UnknownHostException("no internet")
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(AssistAttempt.DOWNLOAD_FAILED, rig.manager.assist.value?.lastAttempt?.outcome)
        assertEquals(1, rig.transports.size, "the watch is not contacted again")
        advanceTimeBy(86_400_000L)
        assertEquals(1, rig.transports.size, "and nothing retries by itself")

        rig.server.failure = null
        rig.transfer.gpsState = 2
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
        assertEquals("GPS_IN_USE", rig.manager.assist.value?.lastAttempt?.outcome)
        assertTrue("d101" !in rig.transfer.keys)

        rig.transfer.gpsState = 0
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(AssistAttempt.SUCCESS, rig.manager.assist.value?.lastAttempt?.outcome)
    }

    @Test
    fun `stop during the update after a sync keeps the sync's outcome`() = runTest {
        val rig = Rig(this)
        rig.transfer.prn = 1
        backgroundScope.launchCollect(rig.manager) { state ->
            val phase = state.phase
            if (phase is WatchPhase.UpdatingAssist && phase.acknowledged == 2) rig.manager.stop()
        }
        rig.manager.syncNow()
        advanceUntilIdle()
        assertEquals(SyncOutcome.Kind.COMPLETE, rig.manager.state.value.lastOutcome?.kind)
        assertEquals(AssistAttempt.STOPPED, rig.manager.assist.value?.lastAttempt?.outcome)
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
    }

    @Test
    fun `the button still starts an update by hand, whatever the GPS state`() = runTest {
        val rig = Rig(this, pushedBefore(2.5))
        rig.transfer.gpsState = 2
        rig.manager.updateAssistData()
        advanceUntilIdle()

        assertEquals(1, rig.transports.size)
        val record = rig.manager.assist.value!!
        assertEquals(AssistAttempt.SUCCESS, record.lastAttempt?.outcome)
        assertEquals(true, record.lastAttempt?.manual)
        assertEquals(now, record.lastSuccess?.atMillis)
        assertTrue("Started: by the user" in rig.manager.assistLog().orEmpty())
    }

    @Test
    fun `without a download address the log says so plainly, and the watch is not contacted`() = runTest {
        val rig = Rig(this)
        rig.server.origin = null
        rig.server.failure = AssistDownloadException("no download address is set up for GPS assist data")
        rig.manager.updateAssistData()
        advanceUntilIdle()

        assertEquals(0, rig.transports.size)
        val log = rig.manager.assistLog().orEmpty()
        assertTrue("Source: none, no download address is set up for GPS assist data" in log, log)
        assertFalse("Source: \n" in log || "Source:  " in log, "never a blank source")
    }

    @Test
    fun `a failed download is kept as such, and the watch is not contacted`() = runTest {
        val rig = Rig(this)
        rig.server.failure = AssistDownloadException("f1e1J3.pgl: the server answered HTTP 403")
        rig.manager.updateAssistData()
        advanceUntilIdle()

        assertEquals(0, rig.transports.size)
        assertEquals(AssistAttempt.DOWNLOAD_FAILED, rig.manager.assist.value?.lastAttempt?.outcome)
        assertTrue("HTTP 403" in rig.manager.assistLog().orEmpty())
        assertNull(rig.manager.assist.value?.lastSuccess)
        assertTrue(AssistPolicy.manualReady(rig.manager.assist.value!!, now), "the user may try again")
    }

    @Test
    fun `a watch held by another device is reported as not reachable, and trying again once it is free sends the file`() = runTest {
        val rig = Rig(this)
        rig.heldElsewhere = true
        rig.manager.updateAssistData()
        advanceUntilIdle()

        val failed = rig.manager.assist.value!!
        assertEquals(AssistAttempt.UNREACHABLE, failed.lastAttempt?.outcome)
        assertEquals("CONNECTING: timed out", failed.lastAttempt?.detail)
        assertNull(failed.lastSuccess)
        assertEquals(1, rig.transports.single().closeCount, "the waiting connect is released")
        assertEquals(emptyList(), rig.transports.single().written, "nothing reached the watch")
        val log = rig.manager.assistLog().orEmpty()
        assertTrue("Result: unreachable, CONNECTING: timed out" in log)
        assertTrue("GPS assist: the watch is not reachable: it takes one connection at a time, so it may be connected to another device" in log)
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
        assertTrue(AssistPolicy.manualReady(failed, now), "the user may try again at once")

        rig.heldElsewhere = false
        rig.manager.updateAssistData()
        advanceUntilIdle()

        val record = rig.manager.assist.value!!
        assertEquals(AssistAttempt.SUCCESS, record.lastAttempt?.outcome)
        assertNotNull(record.lastSuccess)
        assertEquals(4, rig.server.downloads, "trying again pushes the four files already downloaded")
    }

    @Test
    fun `stop ends an update part-way through the file, and the end is never sent`() = runTest {
        val rig = Rig(this)
        rig.transfer.prn = 1
        backgroundScope.launchCollect(rig.manager) { state ->
            val phase = state.phase
            if (phase is WatchPhase.UpdatingAssist && phase.acknowledged == 2) rig.manager.stop()
        }
        rig.manager.updateAssistData()
        advanceUntilIdle()

        assertTrue(rig.transfer.received.isNotEmpty())
        assertTrue("d103" !in rig.transfer.keys, "no end after the stop")
        assertEquals(AssistAttempt.STOPPED, rig.manager.assist.value?.lastAttempt?.outcome)
        assertEquals(1, rig.transports.single().closeCount)
        assertEquals(WatchPhase.Idle, rig.manager.state.value.phase)
    }
}
