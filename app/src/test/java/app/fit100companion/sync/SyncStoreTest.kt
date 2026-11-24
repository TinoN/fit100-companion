package app.fit100companion.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.TrainingRepository
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.protocol.parse.SwimRecordParser
import app.fit100companion.protocol.sync.RecordFailure
import app.fit100companion.protocol.sync.SessionWithRaw
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.SyncOutput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncStoreTest {
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository
    private lateinit var store: SyncStore

    private val run = SampleSessions.outdoorRun()
    private val activityRaw = RawWatchRecord(RawRecordKind.ACTIVITY, 1, ByteArray(200) { it.toByte() })
    private val gpsRaw = RawWatchRecord(RawRecordKind.GPS, 1, ByteArray(80) { (it * 3).toByte() })

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repository = TrainingRepository(db)
        store = SyncStore(repository)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `sessions are saved with their raw records, and a later track update replaces them`() = runTest {
        store.save(SyncOutput.Sessions(SyncDataType.TRAINING, listOf(SessionWithRaw(run.copy(gpsTrack = null), listOf(activityRaw))), emptyList(), emptyList()))
        store.save(SyncOutput.Sessions(SyncDataType.GPS, listOf(SessionWithRaw(run, listOf(activityRaw, gpsRaw))), emptyList(), emptyList()))
        assertEquals(run, repository.session(run.id))
        assertEquals(listOf(RawRecordKind.ACTIVITY, RawRecordKind.GPS), repository.rawRecordsFor(run.id).map { it.kind }, "raw bytes stored once each")
    }

    @Test
    fun `daily records land on their day and health parts merge`() = runTest {
        val steps = DailyActivity("2015-11-15", 106, 5, 78, 180, 15)
        val dailyRaw = RawWatchRecord(RawRecordKind.DAILY, 1, byteArrayOf(1, 2, 3))
        store.save(SyncOutput.Daily(SyncDataType.STEPS, listOf(DailyRecord.Activity(steps)), listOf(dailyRaw), emptyList()))
        val sleep = SleepSummary(1390, 320, 90, 200, 60, 20)
        store.save(SyncOutput.Daily(SyncDataType.SLEEP, listOf(DailyRecord.Health(DailyHealth("2015-11-15", sleep = sleep))), emptyList(), emptyList()))
        store.save(SyncOutput.Daily(SyncDataType.SPO2, listOf(DailyRecord.Health(DailyHealth("2015-11-15", spo2 = DailySpo2(96, 94, 98)))), emptyList(), emptyList()))
        store.save(SyncOutput.Daily(SyncDataType.HEART_RATE, listOf(DailyRecord.Empty), emptyList(), emptyList()))

        assertEquals(listOf(steps), repository.observeDaily("2015-11-15", "2015-11-15").first())
        assertEquals(DailyHealth("2015-11-15", sleep = sleep, spo2 = DailySpo2(96, 94, 98)), repository.observeHealth("2015-11-15", "2015-11-15").first().single())
        assertEquals(listOf(RawRecordKind.DAILY), repository.unparsedRawRecords().map { it.kind }, "daily bytes kept for later re-reading")
    }

    // The phone is the complete archive: a copy replaces the stored one only when it holds at least as much.

    private val parser = DailyRecordParser()
    private fun decoded(record: ByteArray) = parser.parse(record)
    private fun daily(type: SyncDataType, record: ByteArray, stored: Boolean = false) =
        SyncOutput.Daily(type, listOf(decoded(record)), listOf(RawWatchRecord(RawRecordKind.DAILY, 1, record)), emptyList(), stored)

    @Test
    fun `the watch's final copy of a day replaces the snapshot taken during it, and an older copy never replaces a better one`() = runTest {
        // 2015-11-15 as the round received it at 17:20 (70 items, 3308 steps), then the whole day
        // the watch served as a stored day on 2015-11-18 (96 items, 7710 steps).
        assertEquals(SyncSaved(days = setOf("2015-11-15")), store.save(daily(SyncDataType.STEPS, SyntheticRecords.steps1720)))
        assertEquals(SyncSaved(days = setOf("2015-11-15")), store.save(daily(SyncDataType.STEPS, SyntheticBacklog.storedSteps1115, stored = true)))
        assertEquals(7710L, repository.observeDaily("2015-11-15", "2015-11-15").first().single().steps)

        // The snapshot of 19:03 and the 17:20 one again: neither holds as much as the whole day.
        assertTrue(store.save(daily(SyncDataType.STEPS, SyntheticRecords.steps1903)).nothing)
        assertTrue(store.save(daily(SyncDataType.STEPS, SyntheticRecords.steps1720)).nothing)
        assertTrue(store.save(daily(SyncDataType.STEPS, SyntheticBacklog.storedSteps1115, stored = true)).nothing, "the same copy again changes nothing")
        val day = repository.observeDaily("2015-11-15", "2015-11-15").first().single()
        assertEquals(listOf(7710L, 96), listOf(day.steps, day.items.size.toLong()))
        assertEquals(3, repository.storedRawRecords(RawRecordKind.DAILY).size, "every copy's bytes are kept, once each")
    }

    @Test
    fun `a night is saved under the morning it ended, and a shorter copy of it never replaces it`() = runTest {
        assertEquals(SyncSaved(nights = setOf("2015-11-17")), store.save(daily(SyncDataType.SLEEP, SyntheticBacklog.storedNight1116, stored = true)))
        val shorter = RecordFixtures.sleepRecord(java.time.LocalDateTime.of(2015, 11, 17, 1, 0), listOf(2 to 200, 3 to 60))
        assertTrue(store.save(daily(SyncDataType.SLEEP, shorter)).nothing)
        val night = repository.observeHealth("2015-11-17", "2015-11-17").first().single().sleep!!
        assertEquals(listOf(22 * 60 + 58, 8 * 60 + 4, 546, 28), listOf(night.fallAsleepMinuteOfDay, night.wakeUpMinuteOfDay, night.asleepMinutes, night.stages.size))
    }

    @Test
    fun `heart rate and SpO2 are replaced by a fuller copy of their day only, each on its own`() = runTest {
        val morning = RecordFixtures.heartRateRecord(java.time.LocalDate.of(2015, 11, 16), listOf(60, 64))
        val wholeDay = RecordFixtures.heartRateRecord(java.time.LocalDate.of(2015, 11, 16), listOf(60, 64, 55, 120))
        store.save(daily(SyncDataType.SPO2, RecordFixtures.minuteSeriesRecord(0x01, 2015, 11, 16, 0, byteArrayOf(30, 97, 30, 95))))
        assertEquals(SyncSaved(days = setOf("2015-11-16")), store.save(daily(SyncDataType.HEART_RATE, morning)))
        assertEquals(SyncSaved(days = setOf("2015-11-16")), store.save(daily(SyncDataType.HEART_RATE, wholeDay, stored = true)))
        assertTrue(store.save(daily(SyncDataType.HEART_RATE, morning)).nothing, "the morning's copy never replaces the whole day")
        val health = repository.observeHealth("2015-11-16", "2015-11-16").first().single()
        assertEquals(listOf(55, 120, 4), health.heartRate!!.let { listOf(it.minBpm, it.maxBpm, it.readings) })
        assertEquals(95, health.spo2!!.latestPercent, "the other block stays as it was")
    }

    @Test
    fun `a workout counts as new once, and a track joining it is no new workout`() = runTest {
        val first = store.save(SyncOutput.Sessions(SyncDataType.TRAINING, listOf(SessionWithRaw(run.copy(gpsTrack = null), listOf(activityRaw))), emptyList(), emptyList()))
        assertEquals(1, first.workouts)
        assertEquals(0, store.save(SyncOutput.Sessions(SyncDataType.GPS, listOf(SessionWithRaw(run, listOf(activityRaw, gpsRaw))), emptyList(), emptyList())).workouts)
        assertEquals(0, store.save(SyncOutput.Sessions(SyncDataType.TRAINING, listOf(SessionWithRaw(run.copy(gpsTrack = null), listOf(activityRaw))), emptyList(), emptyList())).workouts)
        assertEquals(run, repository.session(run.id), "the track stays")
    }

    @Test
    fun `the past day and night the history test kept raw only become a real day and a real night`() = runTest {
        // What the evidence sync of 2015-11-18 16:44 kept: a flag-0 steps record and a 0x07 night, kind OTHER.
        repository.saveUnparsed(listOf(RawWatchRecord(RawRecordKind.OTHER, 7, SyntheticBacklog.storedSteps1115), RawWatchRecord(RawRecordKind.OTHER, 8, SyntheticBacklog.storedNight1116)))

        assertEquals(SyncSaved(days = setOf("2015-11-15"), nights = setOf("2015-11-17")), store.adoptKeptOther())
        assertEquals(7710L, repository.observeDaily("2015-11-15", "2015-11-15").first().single().steps)
        assertEquals(546, repository.observeHealth("2015-11-17", "2015-11-17").first().single().sleep!!.asleepMinutes)
        assertEquals(listOf(RawRecordKind.DAILY, RawRecordKind.DAILY), repository.allRawRecords().map { it.record.kind })
        assertTrue(store.adoptKeptOther().nothing, "nothing is kept as OTHER any more")
    }

    @Test
    fun `a workout and its track the history test kept raw only reach the activity list`() = runTest {
        repository.saveUnparsed(listOf(RawWatchRecord(RawRecordKind.OTHER, 7, SyntheticBacklog.training1557), RawWatchRecord(RawRecordKind.OTHER, 8, byteArrayOf(1, 2))))
        store.adoptKeptOther()
        assertEquals(KeptRecovery(sessions = 1, tracks = 0), store.recoverKept(java.time.ZoneId.of("Europe/Berlin")))
        assertEquals(1702L, repository.session("session-1447684241")!!.summary.durationSeconds)
        assertEquals(RawRecordKind.OTHER, repository.unparsedRawRecords().single().kind, "a record of no known type stays as it was")
    }

    @Test
    fun `decoding the kept days again gives each date its most complete copy, and lays nights and readings on`() = runTest {
        repository.saveUnparsed(
            listOf(
                RawWatchRecord(RawRecordKind.DAILY, 1, SyntheticRecords.steps1720),
                RawWatchRecord(RawRecordKind.DAILY, 2, SyntheticBacklog.storedSteps1115),
                RawWatchRecord(RawRecordKind.DAILY, 3, SyntheticRecords.steps1903),
                RawWatchRecord(RawRecordKind.DAILY, 4, SyntheticBacklog.storedNight1116),
            ),
        )
        // What an earlier decoding saved for the day: more kcal than this one counts.
        repository.replaceDaily(DailyActivity("2015-11-15", 7710, 1_900, 5702, 3180, 15))

        assertEquals(2, store.redecodeKept())
        assertEquals(listOf(7710L, 311L), repository.observeDaily("2015-11-15", "2015-11-15").first().single().let { listOf(it.steps, it.calories) })
        assertEquals(546, repository.observeHealth("2015-11-17", "2015-11-17").first().single().sleep!!.asleepMinutes)
    }

    @Test
    fun `answers in which the watch sent no session are kept raw as evidence`() = runTest {
        val empty = RawWatchRecord(RawRecordKind.ACTIVITY, 1, byteArrayOf(7, 7, 7))
        store.save(SyncOutput.Sessions(SyncDataType.TRAINING, emptyList(), emptyList(), emptyList(), emptyAnswers = listOf(empty)))
        assertEquals(listOf(empty), repository.unparsedRawRecords())
    }

    @Test
    fun `every raw record is listed with the session it became`() = runTest {
        store.save(SyncOutput.Sessions(SyncDataType.TRAINING, listOf(SessionWithRaw(run.copy(gpsTrack = null), listOf(activityRaw))), emptyList(), emptyList()))
        val unknown = RawWatchRecord(RawRecordKind.GPS, 2, byteArrayOf(9, 9, 9))
        store.save(SyncOutput.Sessions(SyncDataType.GPS, emptyList(), emptyList(), listOf(RecordFailure(unknown, "unreadable"))))
        assertEquals(
            listOf(StoredRawRecord(activityRaw, run.id), StoredRawRecord(unknown, null)),
            repository.allRawRecords(),
        )
    }

    @Test
    fun `records that could not be decoded are kept raw`() = runTest {
        val unknown = RawWatchRecord(RawRecordKind.ACTIVITY, 1, byteArrayOf(9, 9, 9))
        store.save(SyncOutput.Sessions(SyncDataType.TRAINING, emptyList(), emptyList(), listOf(RecordFailure(unknown, "layout 0x0d"))))
        assertEquals(listOf(unknown), repository.unparsedRawRecords())
    }

    // Reading kept records again (SyncStore.recoverKept).

    private val sample = ProtocolSamples.run()
    private val keptWorkout = RawWatchRecord(RawRecordKind.ACTIVITY, 5, RecordFixtures.realTimeActivityRecord(sample, dataType = 0x0E))
    private val keptTrack = RawWatchRecord(RawRecordKind.GPS, 6, RecordFixtures.gpsRecord(sample.gpsTrack!!))

    private suspend fun keep(vararg raw: RawWatchRecord) =
        store.save(SyncOutput.Sessions(SyncDataType.TRAINING, emptyList(), emptyList(), raw.map { RecordFailure(it, "not readable by that app version") }))

    @Test
    fun `a kept workout this version can read becomes a session, with the kept track that belongs to it`() = runTest {
        val empty = RawWatchRecord(RawRecordKind.ACTIVITY, 4, SyntheticSync.training.record())
        keep(empty, keptWorkout, keptTrack)

        assertEquals(KeptRecovery(sessions = 1, tracks = 1), store.recoverKept(ProtocolSamples.ZONE))
        val session = repository.session(sample.id)!!
        assertEquals(sample.gpsTrack, session.gpsTrack)
        assertEquals(listOf(keptWorkout, keptTrack), repository.rawRecordsFor(sample.id))
        assertEquals(listOf(empty), repository.unparsedRawRecords(), "the empty answer stays kept as evidence")
        assertEquals(KeptRecovery.NONE, store.recoverKept(ProtocolSamples.ZONE), "nothing is read twice")
    }

    @Test
    fun `a pool swim counts as a new workout, and a kept one joins the workout of its start, which keeps its title`() = runTest {
        val swimBytes = RecordFixtures.swimRecord(sample.startLocal, listOf(listOf(25, 30, 18, 48), listOf(25, 32, 19, 51)))
        val swim = SwimRecordParser().parse(swimBytes, ProtocolSamples.ZONE)
        val swimRaw = RawWatchRecord(RawRecordKind.SWIM, 7, swimBytes)
        assertEquals(1, store.save(SyncOutput.Sessions(SyncDataType.SWIM, listOf(SessionWithRaw(swim, listOf(swimRaw))), emptyList(), emptyList())).workouts)
        assertEquals(2, repository.session(swim.id)!!.swim!!.laps.size)

        repository.delete(swim.id)
        repository.saveSession(sample.copy(title = "Pool morning"))
        keep(swimRaw)
        assertEquals(KeptRecovery(sessions = 0, tracks = 0), store.recoverKept(ProtocolSamples.ZONE))
        val session = repository.session(sample.id)!!
        assertEquals("Pool morning", session.title)
        assertEquals(sample.summary, session.summary, "the workout's own values stay")
        assertEquals(swim.swim, session.swim, "the kept swim's laps join it")
    }

    @Test
    fun `a kept track joins the workout saved by an earlier sync, which keeps its title`() = runTest {
        repository.saveSession(sample.copy(gpsTrack = null, title = "Lunch run"))
        keep(keptTrack)

        assertEquals(KeptRecovery(sessions = 0, tracks = 1), store.recoverKept(ProtocolSamples.ZONE))
        val session = repository.session(sample.id)!!
        assertEquals(sample.gpsTrack, session.gpsTrack)
        assertEquals("Lunch run", session.title)
        assertEquals(listOf(keptTrack), repository.rawRecordsFor(sample.id))
    }

    @Test
    fun `a session already on the phone keeps what it has when its workout record is read again`() = runTest {
        val stored = sample.copy(title = "Lunch run")
        repository.saveSession(stored)
        keep(keptWorkout)

        assertEquals(KeptRecovery.NONE, store.recoverKept(ProtocolSamples.ZONE))
        assertEquals(stored, repository.session(sample.id))
        assertEquals(listOf(keptWorkout), repository.rawRecordsFor(sample.id), "the record is linked to its session")
    }
}
