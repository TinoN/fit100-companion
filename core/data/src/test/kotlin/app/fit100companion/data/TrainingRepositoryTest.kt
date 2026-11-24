package app.fit100companion.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.PoolSwim
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.RecordFormat
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionSeries
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.SportKind
import app.fit100companion.model.SportType
import app.fit100companion.model.SwimLap
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.toOverview
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrainingRepositoryTest {
    private lateinit var db: CompanionDatabase
    private lateinit var repo: TrainingRepository

    private val run = SampleSessions.outdoorRun()
    private val treadmill = SampleSessions.treadmillRun()
    private val rawActivity = RawWatchRecord(RawRecordKind.ACTIVITY, 1_000, ByteArray(400) { it.toByte() })
    private val rawGps = RawWatchRecord(RawRecordKind.GPS, 1_001, ByteArray(90) { (255 - it).toByte() })

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repo = TrainingRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a stored session reads back identical`() = runTest {
        repo.saveSession(run, listOf(rawActivity, rawGps))
        assertEquals(run, repo.session(run.id))
    }

    @Test
    fun `a pool swim with the start of a workout only adds its details to it, in either order`() = runTest {
        val swim = PoolSwim(1, 25, 0, 4, 100, 75, 1, 50, 0, 0, laps = listOf(SwimLap(48, 1, 18, 30, 25, 30, 0, 0, 0)))
        val swimOnly = treadmill.copy(sport = SportType(54, SportKind.POOL_SWIMMING), recordFormat = RecordFormat(PoolSwim.DATA_TYPE, 2), swim = swim, series = SessionSeries())
        val workout = treadmill.copy(sport = SportType(54, SportKind.POOL_SWIMMING))
        val rawSwim = RawWatchRecord(RawRecordKind.SWIM, 1_002, ByteArray(73) { it.toByte() })

        assertTrue(repo.saveSession(workout, listOf(rawActivity)))
        assertFalse(repo.saveSession(swimOnly, listOf(rawSwim)), "no new session")
        assertEquals(workout.copy(swim = swim), repo.session(workout.id), "the workout's own summary and series stay; the swim's details join")

        repo.delete(workout.id)
        repo.saveSession(swimOnly, listOf(rawSwim))
        repo.saveSession(workout, listOf(rawActivity))
        assertEquals(workout.copy(swim = swim), repo.session(workout.id), "the workout replaces the swim-only copy and keeps its details")
    }

    @Test
    fun `a session saved with an unknown sport gains the sport a later catalog maps its code to`() = runTest {
        // Two days after the sample run, so the three sessions have ids of their own.
        val later = 2 * 86_400L
        val yoga = SampleSessions.yoga().let {
            it.copy(id = TrainingSession.idFor(it.startEpochSecond + later), startEpochSecond = it.startEpochSecond + later, endEpochSecond = it.endEpochSecond?.plus(later))
        }
        val unknownYoga = yoga.copy(sport = SportType(18, SportKind.UNKNOWN), title = null)
        val unknownCode = treadmill.copy(sport = SportType(77, SportKind.UNKNOWN))
        repo.saveSession(unknownYoga, listOf(rawActivity))
        repo.saveSession(unknownCode)
        repo.saveSession(run)
        repo.rename(unknownYoga.id, "Sunday stretch")

        assertEquals(1, repo.resolveUnknownSports(IdoSportCatalog(mapOf(18 to SportKind.YOGA, 1 to SportKind.HIKING))))

        val resolved = repo.session(unknownYoga.id)!!
        assertEquals(SportType(18, SportKind.YOGA), resolved.sport)
        assertEquals("Sunday stretch", resolved.title, "everything else about the session stays")
        assertEquals(unknownYoga.copy(sport = resolved.sport, title = "Sunday stretch"), resolved)
        assertEquals(SportKind.YOGA, repo.observeSessions().first().single { it.id == unknownYoga.id }.sportKind)
        assertEquals(1, repo.rawRecordsFor(unknownYoga.id).size, "its raw record stays linked")
        assertEquals(SportKind.UNKNOWN, repo.session(unknownCode.id)!!.sport.kind, "a code the catalog does not know stays unknown")
        assertEquals(run.sport, repo.session(run.id)!!.sport, "a known sport is never re-resolved")
        assertEquals(0, repo.resolveUnknownSports(IdoSportCatalog(mapOf(18 to SportKind.YOGA))), "nothing left to resolve")
    }

    @Test
    fun `raw bytes are kept per session and stored only once`() = runTest {
        repo.saveSession(run, listOf(rawActivity, rawGps))
        repo.saveSession(run, listOf(rawActivity.let { RawWatchRecord(it.kind, 9_999, it.bytes) }))
        val raw = repo.rawRecordsFor(run.id)
        assertEquals(2, raw.size)
        assertContentEquals(rawActivity.bytes, raw[0].bytes)
        assertContentEquals(rawGps.bytes, raw[1].bytes)
        assertEquals(2, db.rawRecords().count())
    }

    @Test
    fun `unparsed records wait unlinked and can be linked by a later parse`() = runTest {
        repo.saveUnparsed(listOf(rawActivity))
        assertEquals(listOf(rawActivity), repo.unparsedRawRecords())
        repo.saveSession(run, listOf(rawActivity))
        assertEquals(emptyList(), repo.unparsedRawRecords())
        assertEquals(1, repo.rawRecordsFor(run.id).size)
    }

    @Test
    fun `session list is newest first with summary columns`() = runTest {
        repo.saveSession(run)
        repo.saveSession(treadmill)
        val list = repo.observeSessions().first()
        assertEquals(listOf(treadmill.id, run.id), list.map { it.id })
        val overview = list.last()
        assertEquals(SportKind.OUTDOOR_RUNNING, overview.sportKind)
        assertEquals(run.summary.distanceMeters, overview.distanceMeters)
        assertEquals(run.summary.durationSeconds, overview.durationSeconds)
        assertEquals(true, overview.hasGps)
        assertEquals(false, list.first().hasGps)
    }

    @Test
    fun `the session list carries the watch's VO2max estimate, and none where it gave none`() = runTest {
        val yoga = SampleSessions.yoga().copy(id = "yoga")
        repo.saveSession(run)
        repo.saveSession(yoga)
        val byId = repo.observeSessions().first().associateBy { it.id }
        assertEquals(47, byId.getValue(run.id).vo2Max)
        assertEquals(null, byId.getValue(yoga.id).vo2Max)
    }

    @Test
    fun `calendar range query is half open`() = runTest {
        repo.saveSession(run)
        repo.saveSession(treadmill)
        assertEquals(listOf(run.id), repo.sessionsBetween(run.startEpochSecond, treadmill.startEpochSecond).map { it.id })
        assertEquals(2, repo.sessionsBetween(0, Long.MAX_VALUE).size)
    }

    @Test
    fun `user title survives a re-sync of the same session`() = runTest {
        repo.saveSession(run)
        repo.rename(run.id, "Sunday long run")
        repo.saveSession(run)
        assertEquals("Sunday long run", repo.session(run.id)!!.title)
        assertEquals("Sunday long run", repo.observeSessions().first().single().title)
        repo.rename(run.id, null)
        assertNull(repo.session(run.id)!!.title)
    }

    @Test
    fun `a re-synced session without a track keeps the track it has`() = runTest {
        repo.saveSession(run)
        repo.saveSession(run.copy(gpsTrack = null))
        assertEquals(run.gpsTrack, repo.session(run.id)!!.gpsTrack)
        assertTrue(repo.observeSessions().first().single().hasGps)
    }

    @Test
    fun `deleting a session removes it with its raw records, and leaves the others`() = runTest {
        repo.saveSession(run, listOf(rawActivity, rawGps))
        repo.saveSession(treadmill)
        repo.saveUnparsed(listOf(RawWatchRecord(RawRecordKind.DAILY, 2_000, ByteArray(20) { 7 })))
        repo.delete(run.id)
        assertNull(repo.session(run.id))
        assertEquals(setOf(treadmill.id), repo.sessionIds())
        assertEquals(listOf(RawRecordKind.DAILY), repo.allRawRecords().map { it.record.kind })
    }

    @Test
    fun `stored raw records of some kinds come with the session each one became`() = runTest {
        repo.saveSession(run, listOf(rawActivity))
        repo.saveUnparsed(listOf(rawGps, RawWatchRecord(RawRecordKind.DAILY, 2_000, ByteArray(20) { 7 })))
        val stored = repo.storedRawRecords(RawRecordKind.ACTIVITY, RawRecordKind.GPS)
        assertEquals(listOf(RawRecordKind.ACTIVITY to run.id, RawRecordKind.GPS to null), stored.map { it.record.kind to it.sessionId })
    }

    @Test
    fun `daily activity is stored per date and queried by range`() = runTest {
        val days = (10..16).map { DailyActivity("2015-11-$it", 8000L + it, 400, 6000, 3600, 15, listOf(MinuteActivity(100, 4, 70))) }
        assertEquals(List(7) { Saved.NEW }, days.map { repo.saveDaily(it) })
        val range = repo.observeDaily("2015-11-11", "2015-11-13").first()
        assertEquals(listOf("2015-11-11", "2015-11-12", "2015-11-13"), range.map { it.date })
        assertEquals(days[0].items, repo.observeDaily("2015-11-10", "2015-11-10").first().single().items)
    }

    @Test
    fun `a copy of a day replaces the stored one only when it holds at least as much`() = runTest {
        val morning = DailyActivity("2015-11-12", 3000, 120, 2000, 1800, 15, List(40) { MinuteActivity(75, 3, 50) })
        val wholeDay = DailyActivity("2015-11-12", 9000, 400, 6500, 5400, 15, List(96) { MinuteActivity(94, 4, 68) })
        assertEquals(Saved.NEW, repo.saveDaily(morning))
        assertEquals(Saved.REPLACED, repo.saveDaily(wholeDay))
        assertEquals(Saved.KEPT, repo.saveDaily(morning), "an older, shorter copy never replaces the whole day")
        assertEquals(Saved.KEPT, repo.saveDaily(wholeDay), "the same copy again changes nothing")
        assertEquals(Saved.KEPT, repo.saveDaily(wholeDay.copy(steps = 9500, calories = 390)), "a copy with a smaller total is no superset")
        assertEquals(wholeDay, repo.observeDaily("2015-11-12", "2015-11-12").first().single())

        repo.replaceDaily(morning)
        assertEquals(morning, repo.observeDaily("2015-11-12", "2015-11-12").first().single(), "a new decoding of the kept bytes replaces whatever is stored")
    }

    @Test
    fun `a night or a reading is replaced only by a copy that covers it, each block on its own`() = runTest {
        val night = SleepSummary(1380, 420, 90, 240, 60, 20)
        assertEquals(HealthSave(readings = null, night = Saved.NEW), repo.mergeHealth(DailyHealth("2015-11-14", sleep = night)))
        assertEquals(HealthSave(readings = Saved.NEW, night = null), repo.mergeHealth(DailyHealth("2015-11-14", heartRate = DailyHeartRate(55, 50, 120, readings = 300))))
        assertEquals(HealthSave(readings = Saved.KEPT, night = Saved.KEPT), repo.mergeHealth(DailyHealth("2015-11-14", sleep = night.copy(lightMinutes = 100), heartRate = DailyHeartRate(57, 52, 110, readings = 100))))
        assertEquals(HealthSave(readings = Saved.REPLACED, night = null), repo.mergeHealth(DailyHealth("2015-11-14", heartRate = DailyHeartRate(54, 48, 131, readings = 600))))
        val day = repo.observeHealth("2015-11-14", "2015-11-14").first().single()
        assertEquals(night, day.sleep)
        assertEquals(DailyHeartRate(54, 48, 131, readings = 600), day.heartRate)
    }

    @Test
    fun `kept records of one kind are given the kind their bytes name, once`() = runTest {
        val day = RawWatchRecord(RawRecordKind.OTHER, 1, byteArrayOf(1, 2, 3, 4))
        val unknown = RawWatchRecord(RawRecordKind.OTHER, 2, byteArrayOf(9, 9))
        repo.saveUnparsed(listOf(day, unknown))
        val kindOf = { bytes: ByteArray -> if (bytes.size == 4) RawRecordKind.DAILY else null }
        assertEquals(listOf(RawWatchRecord(RawRecordKind.DAILY, 1, day.bytes)), repo.reclassify(RawRecordKind.OTHER, kindOf))
        assertEquals(listOf(RawRecordKind.DAILY, RawRecordKind.OTHER), repo.allRawRecords().map { it.record.kind })
        assertEquals(emptyList(), repo.reclassify(RawRecordKind.OTHER, kindOf), "nothing left to give a kind")
    }

    @Test
    fun `daily health is stored per date with missing blocks kept null`() = runTest {
        val sleep = SleepSummary(fallAsleepMinuteOfDay = 1400, wakeUpMinuteOfDay = 410, deepMinutes = 80, lightMinutes = 250, remMinutes = 90, awakeMinutes = 20)
        val full = DailyHealth("2015-11-14", sleep = sleep, stress = DailyStress(31, 8, 77), spo2 = DailySpo2(97, 93, 99))
        val partial = DailyHealth("2015-11-15", stress = DailyStress(20, 5, 60))
        repo.saveHealth(full)
        repo.saveHealth(partial)
        val range = repo.observeHealth("2015-11-14", "2015-11-15").first()
        assertEquals(listOf(full, partial), range)
        assertEquals(420, range[0].sleep?.asleepMinutes)
        assertNull(range[1].sleep)
    }

    @Test
    fun `overview built from the model equals the stored overview`() = runTest {
        repo.saveSession(run)
        assertEquals(run.toOverview(), repo.observeSessions().first().single())
    }

    @Test
    fun `health parts synced separately are merged per day`() = runTest {
        val sleep = SleepSummary(1380, 420, 90, 240, 60, 20)
        repo.mergeHealth(DailyHealth("2015-11-14", sleep = sleep))
        repo.mergeHealth(DailyHealth("2015-11-14", spo2 = DailySpo2(97, 94, 99)))
        repo.mergeHealth(DailyHealth("2015-11-14", stress = DailyStress(30, 10, 70), spo2 = DailySpo2(96, 93, 99)))

        val day = repo.observeHealth("2015-11-14", "2015-11-14").first().single()
        assertEquals(sleep, day.sleep)
        assertEquals(DailySpo2(96, 93, 99), day.spo2, "a newer reading replaces the older one")
        assertEquals(DailyStress(30, 10, 70), day.stress)
        assertNull(day.heartRate)
    }
}
