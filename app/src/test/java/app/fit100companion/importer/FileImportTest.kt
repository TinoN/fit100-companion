package app.fit100companion.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.TestClock
import app.fit100companion.TestZone
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.HeartRateRepository
import app.fit100companion.data.LocalDataExchange
import app.fit100companion.data.MeditationRepository
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.data.TrainingRepository
import app.fit100companion.data.WatchTrainingSource
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.SessionExporter
import app.fit100companion.insights.ChartKind
import app.fit100companion.insights.SessionAnalysis
import app.fit100companion.model.HeartRateZoneTimes
import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import app.fit100companion.sync.SyncStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Imports through the app's own store, the one the Activities screen reads, offline, with synthetic files only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileImportTest {
    private lateinit var db: CompanionDatabase
    private lateinit var repository: TrainingRepository
    private lateinit var settings: InMemorySettings
    private lateinit var data: TrainingData
    private lateinit var import: FileImport
    private val folder = mutableListOf<FolderFile>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, CompanionDatabase::class.java).allowMainThreadQueries().build()
        repository = TrainingRepository(db)
        settings = InMemorySettings(sampleMode = true)
        data = TrainingData(settings, WatchTrainingSource(repository), SampleTrainingSource(TestClock))
        // The same way into a file the app uses: Android's content resolver.
        import = FileImport(
            repository,
            settings,
            zone = { TestZone },
            open = { context.contentResolver.openInputStream(it) },
            listFolder = { folder },
            restore = restore(),
            restoreRawRecords = { SyncStore(repository).importKept(it, TestZone) },
        )
    }

    private fun restore() = LocalDataExchange(repository, MeditationRepository(db), HeartRateRepository(db))

    @After
    fun tearDown() = db.close()

    private fun fileUri(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) })

    private fun gpx(name: String) = fileUri(name, GpxSamples.bytes(name))

    private fun tcx(name: String) = fileUri(name, TcxSamples.bytes(name))

    private suspend fun importOne(uri: Uri): ImportSummary = import.importFiles(listOf(uri))

    @Test
    fun `a gpx with heart rate and cadence is listed with its route and a derived summary`() = runTest {
        val summary = importOne(gpx(GpxSamples.WITH_HR_CADENCE))
        assertEquals(1, summary.added.size)
        assertTrue(summary.existing.isEmpty())
        assertFalse(settings.sampleMode.value, "the user sees the imported run at once, not sample data")

        val listed = data.sessions().first().single()
        assertEquals(summary.onlySessionId, listed.id)
        assertEquals(SportKind.OUTDOOR_RUNNING, listed.sportKind)
        assertTrue(listed.hasGps)
        assertEquals(239, listed.durationSeconds)
        assertEquals(597.5, listed.distanceMeters.toDouble(), 1.5)
        assertEquals(144, listed.avgHeartRate)
        assertEquals("Evening test run", listed.title)

        val session = data.session(listed.id)!!
        assertEquals(SessionOrigin.gpx("Synthetic Test Writer"), session.origin)
        assertEquals(240, session.gpsTrack!!.points.size)
        assertEquals(400, session.summary.kmPaceSeconds.avg, "6:40 /km")
        assertEquals(167, session.summary.heartRate.max)
        assertEquals(168, session.summary.stepFrequency.avg)

        val analysis = SessionAnalysis(session)
        assertEquals(240, analysis.track.size)
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.PACE, ChartKind.CADENCE, ChartKind.SPEED), analysis.charts.map { it.kind })
        assertTrue(analysis.zones.isEmpty(), "zones need the wearer's own limits, which the file lacks")
        assertTrue(analysis.splits.isEmpty())
    }

    @Test
    fun `a bare gpx is listed with its map and leaves heart rate, cadence and zones empty`() = runTest {
        importOne(gpx(GpxSamples.HUB_SHAPE_BARE))

        val listed = data.sessions().first().single()
        assertTrue(listed.hasGps)
        assertEquals(600, listed.durationSeconds)
        assertEquals(1800.0, listed.distanceMeters.toDouble(), 2.0)
        assertEquals(0, listed.avgHeartRate, "no heart rate in the file, so none on the phone")
        assertEquals(0, listed.calories)

        val session = data.session(listed.id)!!
        assertEquals(SessionOrigin.gpx("SportsTrackingData"), session.origin)
        assertTrue(session.series.heartRate.isEmpty)
        assertTrue(session.series.cadence.isEmpty)
        assertEquals(HeartRateZoneTimes.Zero, session.summary.zoneTimes)
        assertTrue(session.gpsTrack!!.points.all { it.altitudeMeters != null })

        val analysis = SessionAnalysis(session)
        assertEquals(300, analysis.track.size)
        assertEquals(listOf(ChartKind.PACE, ChartKind.SPEED), analysis.charts.map { it.kind })
        assertTrue(analysis.zones.isEmpty())
    }

    @Test
    fun `a tcx with heart rate, cadence and laps lists under activities with its laps as the splits table`() = runTest {
        val summary = importOne(tcx(TcxSamples.WITH_HR_CADENCE_LAPS))
        val listed = data.sessions().first().single()
        assertEquals(summary.onlySessionId, listed.id)
        assertEquals(TrainingSession.importedIdFor(Instant.parse("2026-04-12T07:30:00Z").epochSecond), listed.id)
        assertEquals(SportKind.OUTDOOR_RUNNING, listed.sportKind)
        assertTrue(listed.hasGps)
        assertEquals(1200, listed.durationSeconds)
        assertEquals(3000, listed.distanceMeters)
        assertEquals(210, listed.calories)
        assertEquals(160, listed.avgHeartRate)

        val session = data.session(listed.id)!!
        assertEquals(SessionOrigin.tcx("Synthetic Watch"), session.origin)
        assertEquals(602, session.gpsTrack!!.points.size)
        assertEquals(172, session.summary.stepFrequency.avg)

        val analysis = SessionAnalysis(session)
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.PACE, ChartKind.CADENCE, ChartKind.SPEED), analysis.charts.map { it.kind })
        assertTrue(analysis.splitsAreLaps)
        assertEquals(listOf(1, 2, 3), analysis.splits.map { it.number })
        assertEquals(listOf(400.0, 400.0, 400.0), analysis.splits.map { it.paceSecondsPerKm })
        assertEquals(listOf(140, 160, 180), analysis.splits.map { it.avgHeartRateBpm })
        assertEquals(860, analysis.splits[1].endOffsetSeconds, "the second lap spans the pause")
        assertTrue(analysis.zones.isEmpty())
    }

    @Test
    fun `a bare tcx is listed with its route and nothing it lacks`() = runTest {
        importOne(tcx(TcxSamples.BARE))
        val listed = data.sessions().first().single()
        assertEquals(SportKind.OUTDOOR_CYCLING, listed.sportKind)
        assertTrue(listed.hasGps)
        assertEquals(600, listed.durationSeconds)
        assertEquals(3600.0, listed.distanceMeters.toDouble(), 2.0)
        assertEquals(0, listed.avgHeartRate)
        val analysis = SessionAnalysis(data.session(listed.id)!!)
        assertEquals(121, analysis.track.size)
        assertFalse(analysis.splitsAreLaps)
        assertTrue(analysis.charts.none { it.kind == ChartKind.HEART_RATE })
    }

    @Test
    fun `a fit with heart rate, cadence and laps lists under activities with the device's summary`() = runTest {
        val summary = importOne(fileUri("run.fit", FitSamples.withHrCadenceLaps()))
        val listed = data.sessions().first().single()
        assertEquals(summary.onlySessionId, listed.id)
        assertEquals(TrainingSession.importedIdFor(FitSamples.WITH_HR_CADENCE_LAPS_START.epochSecond), listed.id)
        assertEquals(SportKind.OUTDOOR_RUNNING, listed.sportKind)
        assertTrue(listed.hasGps)
        assertEquals(1200, listed.durationSeconds)
        assertEquals(3000, listed.distanceMeters)
        assertEquals(215, listed.calories)
        assertEquals(149, listed.avgHeartRate)

        val session = data.session(listed.id)!!
        assertEquals(SessionOrigin.fit("Garmin"), session.origin)
        assertEquals(7200, session.utcOffsetSeconds)
        assertEquals(1202, session.gpsTrack!!.points.size)
        val analysis = SessionAnalysis(session)
        assertEquals(listOf(ChartKind.HEART_RATE, ChartKind.PACE, ChartKind.CADENCE, ChartKind.SPEED), analysis.charts.map { it.kind })
        assertEquals(3, analysis.splits.size)
        assertTrue(analysis.splitsAreLaps)
    }

    @Test
    fun `a bare fit is listed with its route and nothing it lacks`() = runTest {
        importOne(fileUri("ride.fit", FitSamples.bare()))
        val listed = data.sessions().first().single()
        assertEquals(SportKind.OUTDOOR_CYCLING, listed.sportKind)
        assertTrue(listed.hasGps)
        assertEquals(900, listed.durationSeconds)
        assertEquals(3600.0, listed.distanceMeters.toDouble(), 2.0)
        assertEquals(0, listed.avgHeartRate)
        assertEquals(0, listed.calories)
        val session = data.session(listed.id)!!
        assertEquals(SessionOrigin.fit(null), session.origin)
        assertTrue(session.series.heartRate.isEmpty)
        assertTrue(session.series.laps.isEmpty())
    }

    @Test
    fun `importing the same files again adds nothing and keeps the user's title`() = runTest {
        val files = listOf(gpx(GpxSamples.HUB_SHAPE_BARE), tcx(TcxSamples.WITH_HR_CADENCE_LAPS), fileUri("run.fit", FitSamples.withHrCadenceLaps()))
        val first = import.importFiles(files)
        assertEquals(3, first.added.size)
        repository.rename(first.added.first(), "Sunday loop")

        val second = import.importFiles(files)
        assertTrue(second.added.isEmpty(), "re-importing adds nothing")
        assertEquals(first.added, second.existing)

        val sessions = data.sessions().first()
        assertEquals(3, sessions.size)
        assertEquals("Sunday loop", sessions.single { it.id == first.added.first() }.title)
    }

    @Test
    fun `the same run exported as gpx, tcx and fit is one run`() = runTest {
        val run = importOne(fileUri("run.fit", FitSamples.withHrCadenceLaps())).added.single()
        val session = data.session(run)!!
        val exporter = SessionExporter()
        val exports = listOf(ExportFormat.GPX, ExportFormat.TCX).map { format ->
            fileUri("again.${format.extension}", exporter.export(session, format).bytes)
        }
        val again = import.importFiles(exports)
        assertTrue(again.added.isEmpty())
        assertEquals(listOf(run, run), again.existing)
        assertEquals(1, data.sessions().first().size)
    }

    @Test
    fun `a batch says what it imported, what was there and what it could not use`() = runTest {
        val progress = mutableListOf<Pair<Int, Int>>()
        val route = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"><rte><rtept lat="1" lon="2"/></rte></gpx>"""
        val files = listOf(
            gpx(GpxSamples.WITH_HR_CADENCE),
            tcx(TcxSamples.WITH_HR_CADENCE_LAPS),
            fileUri("run.fit", FitSamples.withHrCadenceLaps()),
            fileUri("run-copy.fit", FitSamples.withHrCadenceLaps()),
            fileUri("notes.txt", "shopping list".encodeToByteArray()),
            fileUri("route.gpx", route.encodeToByteArray()),
            fileUri("cut.fit", FitSamples.withHrCadenceLaps().let { it.copyOf(it.size / 2) }),
            Uri.fromFile(File(context.cacheDir, "missing.tcx")),
        )
        val summary = import.importFiles(files) { done, total -> progress += done to total }

        assertEquals(8, summary.files)
        assertEquals(3, summary.added.size)
        assertEquals(1, summary.existing.size, "the second copy of the same run")
        assertEquals(1, summary.notActivityFiles)
        assertEquals(1, summary.noRecording)
        assertEquals(2, summary.unreadable, "cut short, and gone")
        assertNull(summary.onlySessionId)
        assertEquals((0..8).map { it to 8 }, progress)
        assertEquals(3, repository.sessionIds().size)
    }

    @Test
    fun `forty files import in one batch`() = runTest {
        val start = Instant.parse("2025-01-01T07:00:00Z")
        val files = (0 until 40).map { day ->
            val t0 = start.plusSeconds(day * 86_400L)
            val points = (0..300 step 5).joinToString("") { s ->
                """<trkpt lat="${47.0 + s * 3e-5}" lon="9.0"><time>${t0.plusSeconds(s.toLong())}</time></trkpt>"""
            }
            fileUri("day-$day.gpx", """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"><trk><type>running</type><trkseg>$points</trkseg></trk></gpx>""".encodeToByteArray())
        }
        val summary = import.importFiles(files)
        assertEquals(40, summary.added.size)
        assertEquals(40, data.sessions().first().size)
    }

    @Test
    fun `a folder imports its gpx, tcx and fit files, also compressed, and leaves the others alone`() = runTest {
        folder += FolderFile(fileUri("b.TCX", TcxSamples.bytes(TcxSamples.BARE)), "b.TCX")
        folder += FolderFile(fileUri("a.gpx", GpxSamples.bytes(GpxSamples.HUB_SHAPE_BARE)), "a.gpx")
        folder += FolderFile(fileUri("c.fit.gz", gzip(FitSamples.bare())), "c.fit.gz")
        folder += FolderFile(fileUri("photo.jpg", byteArrayOf(1, 2, 3)), "photo.jpg")
        folder += FolderFile(fileUri("activities.csv", "a,b".encodeToByteArray()), "activities.csv")
        val progress = mutableListOf<Pair<Int, Int>>()

        val summary = import.importFolder(Uri.parse("content://tree/whatever")) { done, total -> progress += done to total }
        assertEquals(3, summary.files, "only files named as activity files are opened")
        assertEquals(3, summary.added.size)
        assertEquals(0, summary.notActivityFiles)
        assertEquals((0..3).map { it to 3 }, progress)
        val kinds = summary.added.map { data.session(it)!!.origin.kind }
        assertEquals(listOf(SessionOrigin.Kind.GPX_IMPORT, SessionOrigin.Kind.TCX_IMPORT, SessionOrigin.Kind.FIT_IMPORT), kinds, "in the order of their names")
    }

    @Test
    fun `an empty or unreadable folder imports nothing`() = runTest {
        assertEquals(ImportSummary(files = 0), import.importFolder(Uri.parse("content://tree/empty")))
        val broken = FileImport(repository, settings, zone = { TestZone }, open = { null }, listFolder = { throw SecurityException("no longer granted") }, restore = restore(), restoreRawRecords = { error("no raw records") })
        assertEquals(ImportSummary(files = 0), broken.importFolder(Uri.parse("content://tree/gone")))
        assertTrue(settings.sampleMode.value)
    }

    @Test
    fun `files that cannot be used are counted and nothing is stored`() = runTest {
        assertEquals(1, importOne(fileUri("notes.gpx", "hello".encodeToByteArray())).notActivityFiles)
        val route = """<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1"><rte><rtept lat="1" lon="2"/></rte></gpx>"""
        assertEquals(1, importOne(fileUri("route.gpx", route.encodeToByteArray())).noRecording)
        assertEquals(1, importOne(Uri.fromFile(File(context.cacheDir, "missing.gpx"))).unreadable)
        val failing = FileImport(repository, settings, zone = { TestZone }, open = { throw IOException("gone") }, listFolder = { emptyList() }, restore = restore(), restoreRawRecords = { error("no raw records") })
        assertEquals(1, failing.importFiles(listOf(gpx(GpxSamples.HUB_SHAPE_BARE))).unreadable)
        assertTrue(repository.sessionIds().isEmpty())
        assertTrue(settings.sampleMode.value, "a failed import leaves the sample setting alone")
    }

    @Test
    fun `folder files are chosen by their name`() {
        listOf("run.gpx", "RUN.TCX", "a.fit", "b.fit.gz", "c.GPX.GZ").forEach { assertTrue(FileImport.isActivityFileName(it), it) }
        listOf("run.gpx.zip", "notes.txt", "fit", "photo.jpg", "a.fitness").forEach { assertFalse(FileImport.isActivityFileName(it), it) }
    }

    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
}
