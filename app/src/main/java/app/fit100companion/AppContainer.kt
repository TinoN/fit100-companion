package app.fit100companion

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat
import app.fit100companion.assist.AssistData
import app.fit100companion.assist.AssistSourceLookup
import app.fit100companion.assist.FileAssistStore
import app.fit100companion.assist.GitHubSdkLookup
import app.fit100companion.assist.HttpsAssistSource
import app.fit100companion.ble.AndroidGattTransport
import app.fit100companion.ble.AndroidHeartRateLink
import app.fit100companion.data.AppSettings
import app.fit100companion.data.CompanionDatabase
import app.fit100companion.data.GoalSettings
import app.fit100companion.data.HeartRateRepository
import app.fit100companion.data.InMemoryGoalSettings
import app.fit100companion.data.LocalDataExchange
import app.fit100companion.data.MeditationRepository
import app.fit100companion.data.MeditationSettings
import app.fit100companion.data.PreferenceMeditationSettings
import app.fit100companion.data.PreferenceGoalSettings
import app.fit100companion.data.PreferenceSettings
import app.fit100companion.data.SampleTrainingSource
import app.fit100companion.data.TrainingData
import app.fit100companion.data.TrainingRepository
import app.fit100companion.data.WatchTrainingSource
import androidx.core.net.toUri
import app.fit100companion.export.AutoBackup
import app.fit100companion.export.DocumentTreeBackupFolder
import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.PreferenceBackupPrefs
import app.fit100companion.export.backup.FullBackup
import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionExporter
import app.fit100companion.heartrate.HeartRateLink
import app.fit100companion.protocol.sync.PhonePreferences
import app.fit100companion.heartrate.HeartRateRecordings
import app.fit100companion.heartrate.LiveHeartRateMonitor
import app.fit100companion.importer.DocumentTreeLister
import app.fit100companion.importer.FileImport
import app.fit100companion.importer.SessionImport
import app.fit100companion.meditation.AndroidGongPlayer
import app.fit100companion.meditation.GongPlayer
import app.fit100companion.meditation.DoNotDisturb
import app.fit100companion.meditation.MeditationService
import app.fit100companion.meditation.MeditationSits
import app.fit100companion.meditation.MeditationStore
import app.fit100companion.meditation.QuietAccess
import app.fit100companion.meditation.SitHeartRateSource
import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.sync.DailySyncWorker
import app.fit100companion.sync.FileSyncDiagnostics
import app.fit100companion.sync.ForegroundSyncController
import app.fit100companion.sync.KeptDaysRedecode
import app.fit100companion.sync.PreferenceSyncOutcomeStore
import app.fit100companion.sync.PreferenceTrialTypes
import app.fit100companion.sync.RawJournal
import app.fit100companion.sync.SyncStore
import app.fit100companion.sync.WatchController
import app.fit100companion.sync.WatchSyncManager
import app.fit100companion.sync.WatchSyncService
import app.fit100companion.ui.analysis.MapLibreTrackMap
import app.fit100companion.ui.analysis.TrackMapRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.util.Locale

/** The app's long-lived objects, wired by hand. */
class AppContainer(
    val settings: AppSettings,
    val data: TrainingData,
    val exporter: SessionExporter,
    val clock: Clock,
    val watch: WatchController,
    val imports: SessionImport,
    /** The watch's live heart rate, over a connection of its own, apart from the sync. */
    val heartRateLink: HeartRateLink,
    /** Live heart-rate recordings, on the phone only. */
    val heartRateRecordings: HeartRateRecordings,
    /** Work that outlives the screen that started it, such as saving a recording when the user leaves its screen. */
    val background: CoroutineScope,
    val trackMap: TrackMapRenderer = MapLibreTrackMap,
    /** The user's daily goals; on the phone only, never sent to the watch. */
    val goals: GoalSettings = InMemoryGoalSettings(),
    /** The meditation sits kept on the phone. */
    val meditations: MeditationStore,
    /** The meditation timer: one sit at a time, kept going by its foreground service. */
    val meditationSits: MeditationSits,
    /** The timer's last setup. */
    val meditationSettings: MeditationSettings,
    /** Sounds the chosen gong tone on the meditation screen; the sits have their own player. */
    val gongPreview: GongPlayer,
    /** Whether the app may switch Do Not Disturb on for a sit; null where it never can. */
    val quietAccess: QuietAccess?,
    /** Everything on the phone, as exports and the full backup read it. */
    val dataExchange: ExportSource,
    /** Names the app and its version inside exported files. */
    val exportMetadata: ExportMetadata = ExportMetadata(),
    /** Today, again whenever it changes: at midnight, and when the time or the time zone is set. */
    val today: Flow<LocalDate> = flowOf(LocalDate.now(clock)),
    /** The automatic backup into the user's folder; null where there is none. */
    val backups: AutoBackup? = null,
    /** Reads the GPS assist download address from IDO's public SDK, on the user's tap only. */
    val assistSourceLookup: AssistSourceLookup = GitHubSdkLookup(),
) {
    companion object {
        fun create(context: Context): AppContainer {
            // Follows a change of the phone's time zone at once (see PhoneClock).
            val clock: Clock = PhoneClock
            val settings = PreferenceSettings(context)
            val database = CompanionDatabase.open(context)
            val repository = TrainingRepository(database)
            val app = context.applicationContext
            // Every record the watch hands over is on the phone twice before its close: in the
            // raw journal, never deleted, and in the database.
            val store = SyncStore(repository, RawJournal(File(app.filesDir, "journal")) { clock.zone })
            val heartRateRecordings = HeartRateRepository(database)
            val meditations = MeditationRepository(database)
            val exchange = LocalDataExchange(repository, meditations, heartRateRecordings)
            val metadata = ExportMetadata(appVersion = BuildConfig.VERSION_NAME)
            val backups = AutoBackup(
                prefs = PreferenceBackupPrefs(app),
                open = { folder -> DocumentTreeBackupFolder(app.contentResolver, folder.uri.toUri()) },
                writeBackup = { out -> FullBackup.write(exchange, out, metadata, clock) },
                clock = clock,
            )
            // Syncs outlive the screen that started them, but not the app process.
            val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // Everything the phone holds the bytes of belongs on its screens, also without a sync. At
            // start, in this order: the records the history test of earlier versions kept raw only
            // become the days, nights, workouts and tracks they are; every workout and track kept
            // is read again; days and nights saved by an earlier decoding follow the current one,
            // once; workouts saved with a sport code this version newly knows gain their sport.
            // A failure leaves everything as it was; the next start or sync tries again.
            background.launch {
                for (step in listOf<suspend () -> Unit>(
                    { store.adoptKeptOther() },
                    { store.recoverKept(clock.zone) },
                    { KeptDaysRedecode(app, store).runIfDue() },
                    { repository.resolveUnknownSports(IdoSportCatalog.Default) },
                )) {
                    try {
                        step()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                    }
                }
            }
            val syncs = WatchSyncManager(
                settings = settings,
                transportFor = { paired ->
                    val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: error("this phone has no Bluetooth")
                    AndroidGattTransport(app, adapter.getRemoteDevice(paired.address))
                },
                save = store::save,
                scope = background,
                clock = clock,
                diagnostics = FileSyncDiagnostics(File(File(app.filesDir, "diagnostics"), "last-sync.txt")),
                logHeader = listOf(
                    "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), built ${BuildConfig.BUILD_DATE}",
                    "Phone: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
                ),
                rawRecords = repository::allRawRecords,
                recoverKept = { store.recoverKept(clock.zone) },
                outcomes = PreferenceSyncOutcomeStore(app),
                afterSync = { backups.backUp() },
                trials = PreferenceTrialTypes(app),
                assistData = AssistData(FileAssistStore(File(app.filesDir, "agps")), HttpsAssistSource { settings.assistBaseUrl.value }),
                phonePreferences = { PhonePreferences.ofLocale(Locale.getDefault(), DateFormat.is24HourFormat(app)) },
            )
            // The user's daily sync runs while it is turned on, and only then.
            background.launch {
                settings.dailySync.collect { enabled -> DailySyncWorker.apply(app, enabled) }
            }
            // Each sync runs under the foreground service, so it carries on when the user leaves the app.
            val watch = ForegroundSyncController(syncs) { WatchSyncService.start(app) }
            val heartRateLink = AndroidHeartRateLink(app) { settings.pairedWatch.value?.address }
            // No sit runs while the app starts: one left open by an app that was stopped is finished
            // from its last note, and interruptions it silenced come back.
            background.launch {
                try {
                    meditations.finishInterrupted()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
            val meditationSettings = PreferenceMeditationSettings(app)
            val quiet = DoNotDisturb(app).also { it.restoreLeftover() }
            val sits = MeditationSits(
                store = meditations,
                gongs = AndroidGongPlayer(app) { meditationSettings.preferences.value.tone },
                quiet = quiet,
                // The sit consumes the live heart rate as the live screen does: its own connection,
                // never while a sync runs.
                heartRate = SitHeartRateSource { recordings, scope, persistScope ->
                    LiveHeartRateMonitor(heartRateLink, recordings, watch.state.map { it.phase.busy }, scope, persistScope, clock::millis)
                },
                // The main thread runs one thing at a time, as the timer needs.
                scope = MainScope(),
                elapsedMillis = SystemClock::elapsedRealtime,
                wallMillis = clock::millis,
                zone = { clock.zone },
                keepRunning = { MeditationService.start(app) },
                // A sit kept is the user's own data, shown at once, as after an import.
                onSaved = { settings.setSampleMode(false) },
            )
            return AppContainer(
                settings = settings,
                data = TrainingData(settings, WatchTrainingSource(repository), SampleTrainingSource(clock), meditations),
                exporter = SessionExporter(metadata),
                clock = clock,
                watch = watch,
                imports = FileImport(
                    repository,
                    settings,
                    zone = { clock.zone },
                    open = { app.contentResolver.openInputStream(it) },
                    listFolder = DocumentTreeLister(app.contentResolver)::list,
                    restore = exchange,
                    restoreRawRecords = { store.importKept(it, clock.zone) },
                ),
                heartRateLink = heartRateLink,
                heartRateRecordings = heartRateRecordings,
                background = background,
                goals = PreferenceGoalSettings(app),
                meditations = meditations,
                meditationSits = sits,
                meditationSettings = meditationSettings,
                gongPreview = AndroidGongPlayer(app) { meditationSettings.preferences.value.tone },
                quietAccess = quiet,
                dataExchange = exchange,
                exportMetadata = metadata,
                today = Today.of(app, clock),
                backups = backups,
            )
        }
    }
}
