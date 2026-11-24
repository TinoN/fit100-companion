package app.fit100companion.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.data.TrainingRepository
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.frame.NotificationDecoder
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import app.fit100companion.protocol.link.GattNotification
import app.fit100companion.protocol.link.GattTransport
import app.fit100companion.protocol.parse.SyncRecordAssembler
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.RawRecordReport
import app.fit100companion.protocol.sync.SyncLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Never lose a pulled record: the synthetic backlog of 2015-11-18 15:57 synced by the real sync
 * manager into the real store with its raw journal, with the radio watched. Whenever the phone
 * writes a close, which tells the watch it may let a record go, every record that close hands over
 * must already be in the database and in the journal, forced to storage. And when saving fails,
 * the record is not closed at all, so the watch keeps it for the next sync.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DurableSyncTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-18T14:57:30Z"), ZoneId.of("Europe/Berlin"))
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository
    private lateinit var journalDir: File

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repository = TrainingRepository(db)
        journalDir = File(context.filesDir, "journal").apply { deleteRecursively() }
    }

    @After
    fun tearDown() {
        db.close()
        journalDir.deleteRecursively()
    }

    /**
     * The watch's radio, seen from the phone: the records of each fetch's answer, collected from
     * the notifications, and at every close a check that they are on the phone.
     */
    private inner class Radio(private val watch: FakeGattWatch) : GattTransport by watch {
        private val decoder = NotificationDecoder()
        private val answer = mutableListOf<V3Frame>()

        /** One entry per close written: the records it handed over and whether each was on the phone. */
        val closes = mutableListOf<Pair<String, List<Boolean>>>()

        override val notifications: Flow<GattNotification> = watch.notifications.onEach { n ->
            decoder.feed(n.value).forEach { message ->
                val frame = (message as? WatchMessage.Frame)?.frame ?: return@forEach
                if (frame.frameId == V3Frame.FRAME_ID_SYNC && frame.payload.firstOrNull()?.toInt() == 0) answer += frame
            }
        }

        override suspend fun write(characteristic: String, value: ByteArray) {
            val frame = (NotificationDecoder().feed(value).singleOrNull() as? WatchMessage.Frame)?.frame
            if (frame != null && frame.frameId == V3Frame.FRAME_ID_SYNC) {
                when (frame.payload[0].toInt()) {
                    // A fetch: its answer starts afresh.
                    0 -> answer.clear()
                    // A close: everything its fetch brought must be durable by now.
                    1 -> {
                        val records = SyncRecordAssembler().apply { answer.forEach(::accept) }.finish()
                        val stored = runBlocking { repository.allRawRecords() }.map { it.record.bytes.toList() }.toSet()
                        val journal = journalDir.listFiles().orEmpty().joinToString("\n") { it.readText() }
                        closes += SyncLog.hex(frame.payload) to records.map { r -> r.bytes.toList() in stored && SyncLog.hex(r.bytes, Int.MAX_VALUE) in journal }
                    }
                }
            }
            watch.write(characteristic, value)
        }
    }

    private fun TestScope.sync(save: suspend (SyncStore, app.fit100companion.protocol.sync.SyncOutput) -> SyncSaved, queues: Map<Int, ArrayDeque<ByteArray>>): Pair<WatchSyncManager, MutableList<Radio>> {
        val store = SyncStore(repository, RawJournal(journalDir) { clock.zone })
        val radios = mutableListOf<Radio>()
        val manager = WatchSyncManager(
            settings = InMemorySettings(sampleMode = false),
            transportFor = {
                val watch = FakeGattWatch(backgroundScope).also {
                    it.watch.records += SyntheticBacklog.todayAt1557
                    it.watch.stored += queues
                    it.watch.announcementAnswer = SyntheticBacklog.announceAnswer1557
                }
                Radio(watch).also { radios += it }
            },
            save = { output -> runBlocking { save(store, output) } },
            scope = this,
            clock = clock,
            timeSource = testScheduler.timeSource,
        )
        manager.pair(PairedWatch("C0:FF:EE:00:00:01", "FIT100 M"))
        manager.syncNow()
        advanceUntilIdle()
        return manager to radios
    }

    @Test
    fun `every record a close hands over is in the database and in the journal before the close is written`() = runTest {
        val queues = SyntheticBacklog.storedAt1557()
        val (manager, radios) = sync({ store, output -> store.save(output) }, queues)

        val outcome = assertNotNull(manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.COMPLETE, outcome.kind, outcome.detail)
        val closes = radios.single().closes
        assertTrue(closes.size > 10, "the round and the history phase closed every type: $closes")
        assertTrue(closes.sumOf { it.second.size } >= 9, "the two workouts, their tracks, the stored days and nights")
        closes.forEach { (close, durable) -> assertTrue(durable.all { it }, "close $close went out before its records were saved: $durable") }

        // The journal reads back as a raw-records export with every record the database holds.
        val read = journalDir.listFiles().orEmpty().sortedBy { it.name }.map { RawRecordReport.read(it.readText()) }
        assertEquals(0, read.sumOf { it.damagedLines })
        assertEquals(
            repository.allRawRecords().map { it.record.sha256 }.toSet(),
            read.flatMap { it.records }.map { it.record.sha256 }.toSet(),
        )
    }

    @Test
    fun `a record whose save fails is not closed, so the watch keeps it for the next sync`() = runTest {
        val queues = SyntheticBacklog.storedAt1557()
        val workouts = queues.getValue(0x04).size
        val (manager, radios) = sync({ store, output ->
            if (output.type == app.fit100companion.protocol.sync.SyncDataType.TRAINING) throw java.io.IOException("no space left on the device")
            store.save(output)
        }, queues)

        val outcome = assertNotNull(manager.state.value.lastOutcome)
        assertEquals(SyncOutcome.Kind.PARTIAL, outcome.kind)
        assertTrue("not closed, so the watch keeps it" in outcome.detail.orEmpty(), outcome.detail)
        assertTrue(radios.single().closes.none { it.first.startsWith("01 04") }, "no workout was closed")
        assertEquals(workouts, queues.getValue(0x04).size, "the watch still holds every workout")
    }
}
