package app.fit100companion

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import app.fit100companion.data.AppSettings
import app.fit100companion.data.GoalSettings
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.data.InMemoryMeditationSettings
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.MeditationSettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.data.TrainingSource
import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionExporter
import app.fit100companion.heartrate.FakeHeartRateLink
import app.fit100companion.heartrate.HeartRateLink
import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.heartrate.InMemoryHeartRateRecordings
import app.fit100companion.importer.ImportSummary
import app.fit100companion.importer.SessionImport
import app.fit100companion.meditation.FakeGongPlayer
import app.fit100companion.meditation.FakeQuietMode
import app.fit100companion.meditation.InMemoryMeditationStore
import app.fit100companion.meditation.MeditationSits
import app.fit100companion.meditation.MeditationStore
import app.fit100companion.meditation.QuietAccess
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.toOverview
import app.fit100companion.sync.WatchController
import app.fit100companion.sync.WatchUiState
import app.fit100companion.ui.analysis.SketchTrackMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** A fixed moment for every UI test: Sunday 15 November 2015, 18:00 in Berlin. */
val TestZone: ZoneId = ZoneId.of("Europe/Berlin")
val TestClock: Clock = Clock.fixed(LocalDateTime.of(2015, 11, 15, 18, 0).atZone(TestZone).toInstant(), TestZone)

/** Synced data as a list in memory, standing in for the database; renames and deletes change it. */
class FakeWatchSource(
    sessions: List<TrainingSession> = emptyList(),
    private val days: List<DailyActivity> = emptyList(),
    private val healthDays: List<DailyHealth> = emptyList(),
) : TrainingSource {
    private val stored = MutableStateFlow(sessions)

    override fun sessions(): Flow<List<SessionOverview>> = stored.map { list -> list.map { it.toOverview() } }

    override suspend fun session(id: String) = stored.value.firstOrNull { it.id == id }

    override suspend fun rawRecords(sessionId: String): List<RawWatchRecord> = emptyList()

    override fun daily(from: LocalDate, to: LocalDate): Flow<List<DailyActivity>> =
        flowOf(days.filter { LocalDate.parse(it.date) in from..to })

    override fun health(from: LocalDate, to: LocalDate): Flow<List<DailyHealth>> =
        flowOf(healthDays.filter { LocalDate.parse(it.date) in from..to })

    override suspend fun rename(sessionId: String, title: String?) {
        stored.update { list -> list.map { if (it.id == sessionId) it.copy(title = title) else it } }
    }

    override suspend fun delete(sessionId: String) {
        stored.update { list -> list.filterNot { it.id == sessionId } }
    }
}

/** The activity list's model, for tests that share nothing. */
fun testActivitiesViewModel(data: TrainingData, clock: Clock, imports: SessionImport) =
    app.fit100companion.ui.activities.ActivitiesViewModel(data, clock, imports, SessionExporter(), { error("this test shares nothing") }, { error("this test shares nothing") })

/** A watch controller whose state a test sets directly; it records the user's actions. */
class FakeWatchController(initial: WatchUiState = WatchUiState()) : WatchController {
    override val state = MutableStateFlow(initial)
    val actions = mutableListOf<String>()

    override fun pair(watch: PairedWatch) {
        actions += "pair ${watch.address}"
        state.value = state.value.copy(paired = watch)
    }

    override fun forget() {
        actions += "forget"
        state.value = WatchUiState()
    }

    override fun syncNow() {
        actions += "sync"
    }

    override fun stop() {
        actions += "stop"
    }

    var log: String? = null

    override fun diagnosticLog(): String? = log

    var rawRecords: String? = null

    override suspend fun rawRecordsReport(): String? = rawRecords

    /** GPS assist data; null (the default) leaves its card out, as on the sample screens. */
    override val assist = MutableStateFlow<app.fit100companion.assist.AssistRecord?>(null)

    var assistLogText: String? = null

    override fun assistLog(): String? = assistLogText

    override fun updateAssistData() {
        actions += "assist update"
    }
}

/** An import that answers with [summary] and records the files and folders it was handed. */
class FakeImport(private val summary: ImportSummary = ImportSummary(files = 1, notActivityFiles = 1)) : SessionImport {
    val files = mutableListOf<android.net.Uri>()
    val folders = mutableListOf<android.net.Uri>()

    override suspend fun importFiles(files: List<android.net.Uri>, onProgress: (done: Int, total: Int) -> Unit): ImportSummary {
        this.files += files
        return summary
    }

    override suspend fun importFolder(tree: android.net.Uri, onProgress: (done: Int, total: Int) -> Unit): ImportSummary {
        folders += tree
        return summary
    }
}

/** The watch's data and the sits as exports read them, from the fakes the test set up. */
class FakeExportSource(private val watch: TrainingSource, private val meditations: MeditationStore) : ExportSource {
    override suspend fun sessions(): List<SessionOverview> = watch.sessions().first()

    override suspend fun session(id: String): TrainingSession? = watch.session(id)

    override suspend fun rawRecords(sessionId: String): List<RawWatchRecord> = watch.rawRecords(sessionId)

    override suspend fun rawRecordsWithoutSession(): List<RawWatchRecord> = emptyList()

    override suspend fun dailyActivity(from: LocalDate, to: LocalDate): List<DailyActivity> = watch.daily(from, to).first()

    override suspend fun dailyHealth(from: LocalDate, to: LocalDate): List<DailyHealth> = watch.health(from, to).first()

    override suspend fun meditations(): List<MeditationSession> = meditations.sessions().first()

    override suspend fun meditationHeartRate(id: String): List<HeartRateSample> = meditations.heartRate(id)

    override suspend fun heartRateRecordings(): List<HeartRateRecording> = emptyList()

    override suspend fun heartRateSamples(recordingId: Long): List<HeartRateSample> = emptyList()
}

/** Do Not Disturb access a test grants or not. */
class FakeQuietAccess(var granted: Boolean = false) : QuietAccess {
    override fun granted(): Boolean = granted

    override fun settingsIntent() = android.content.Intent("test.QUIET_SETTINGS")
}

/** A meditation timer on the main thread with a fake gong and Do Not Disturb, as the UI tests drive it. */
fun testSits(
    store: MeditationStore,
    gongs: FakeGongPlayer = FakeGongPlayer(now = { android.os.SystemClock.elapsedRealtime() }),
    quiet: FakeQuietMode = FakeQuietMode(),
    elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
): MeditationSits = MeditationSits(
    store = store,
    gongs = gongs,
    quiet = quiet,
    heartRate = null,
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    elapsedMillis = elapsed,
    wallMillis = { TestClock.millis() + elapsed() },
    zone = { TestZone },
)

fun testContainer(
    sampleMode: Boolean = true,
    watch: TrainingSource = FakeWatchSource(),
    controller: WatchController = FakeWatchController(),
    imports: SessionImport = FakeImport(),
    goals: GoalSettings = InMemoryGoalSettings(),
    heartRateLink: HeartRateLink = FakeHeartRateLink(),
    heartRateRecordings: HeartRateRecordings = InMemoryHeartRateRecordings(),
    settings: AppSettings = InMemorySettings(sampleMode = sampleMode),
    meditations: MeditationStore = InMemoryMeditationStore(),
    sits: MeditationSits = testSits(meditations),
    meditationSettings: MeditationSettings = InMemoryMeditationSettings(),
    gongPreview: FakeGongPlayer = FakeGongPlayer(now = { 0L }),
    quietAccess: QuietAccess = FakeQuietAccess(),
    backups: app.fit100companion.export.AutoBackup? = null,
    /** Never the network in tests: GitHub "cannot be reached" unless a test says otherwise. */
    assistSourceLookup: app.fit100companion.assist.AssistSourceLookup = app.fit100companion.assist.AssistSourceLookup { app.fit100companion.assist.SdkLookup.Unreachable },
): AppContainer {
    return AppContainer(
        settings = settings,
        data = TrainingData(settings, watch, SampleTrainingSource(TestClock), meditations),
        exporter = SessionExporter(),
        clock = TestClock,
        watch = controller,
        imports = imports,
        heartRateLink = heartRateLink,
        heartRateRecordings = heartRateRecordings,
        background = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        trackMap = SketchTrackMap,
        goals = goals,
        meditations = meditations,
        meditationSits = sits,
        meditationSettings = meditationSettings,
        gongPreview = gongPreview,
        quietAccess = quietAccess,
        dataExchange = FakeExportSource(watch, meditations),
        backups = backups,
        assistSourceLookup = assistSourceLookup,
    )
}

/**
 * The app's objects around a real database, as [AppContainer.create] wires them; only the watch,
 * the file picker, the gong and Do Not Disturb are stood in for.
 */
fun databaseContainer(
    db: app.fit100companion.data.CompanionDatabase,
    settings: AppSettings,
    imports: (app.fit100companion.data.LocalDataExchange) -> SessionImport = { FakeImport() },
    controller: WatchController = FakeWatchController(),
    clock: Clock = TestClock,
): AppContainer {
    val repository = app.fit100companion.data.TrainingRepository(db)
    val meditations = app.fit100companion.data.MeditationRepository(db)
    val heartRate = app.fit100companion.data.HeartRateRepository(db)
    val exchange = app.fit100companion.data.LocalDataExchange(repository, meditations, heartRate)
    return AppContainer(
        settings = settings,
        data = TrainingData(settings, app.fit100companion.data.WatchTrainingSource(repository), SampleTrainingSource(clock), meditations),
        exporter = SessionExporter(),
        clock = clock,
        watch = controller,
        imports = imports(exchange),
        heartRateLink = FakeHeartRateLink(),
        heartRateRecordings = heartRate,
        background = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        trackMap = SketchTrackMap,
        meditations = meditations,
        meditationSits = testSits(meditations),
        meditationSettings = InMemoryMeditationSettings(),
        gongPreview = FakeGongPlayer(now = { 0L }),
        quietAccess = FakeQuietAccess(),
        dataExchange = exchange,
    )
}

/**
 * Makes the app's FileProvider look up its folders again. It keeps them in a static cache for the
 * whole test run, while Robolectric gives every test a fresh cache folder, so a test that shares a
 * file through it calls this first; otherwise only the first such test in a run could share.
 */
fun forgetFileProviderRoots() {
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    synchronized(cache.get(null)!!) { (cache.get(null) as MutableMap<*, *>).clear() }
}

/** Saves a PNG under build/snapshots for visual review; it is not compared automatically. */
fun ComposeContentTestRule.snapshot(name: String) {
    val dir = File("build/snapshots").apply { mkdirs() }
    File(dir, "$name.png").outputStream().use {
        onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
}
