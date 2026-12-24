package app.fit100companion.sync

import android.os.Build
import app.fit100companion.assist.AssistAttempt
import app.fit100companion.assist.AssistData
import app.fit100companion.assist.AssistDownloadException
import app.fit100companion.assist.AssistFetch
import app.fit100companion.assist.AssistPolicy
import app.fit100companion.assist.AssistRecord
import app.fit100companion.assist.AssistSuccess
import app.fit100companion.assist.CachedAssist
import app.fit100companion.data.AppSettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.assist.AssistPushResult
import app.fit100companion.protocol.assist.AssistTransfer
import app.fit100companion.protocol.assist.IcoeAssist
import app.fit100companion.protocol.link.ConnectException
import app.fit100companion.protocol.link.ConnectStep
import app.fit100companion.protocol.link.GattTransport
import app.fit100companion.protocol.link.WatchConnection
import app.fit100companion.protocol.link.WatchConnector
import app.fit100companion.protocol.sync.ExchangeAbortedException
import app.fit100companion.protocol.sync.HistoryResult
import app.fit100companion.protocol.sync.MissedDays
import app.fit100companion.protocol.sync.Pacing
import app.fit100companion.protocol.sync.RawRecordReport
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.SyncLedger
import app.fit100companion.protocol.sync.SyncLog
import app.fit100companion.protocol.sync.SyncOutput
import app.fit100companion.protocol.sync.SyncProgress
import app.fit100companion.protocol.sync.SyncRecovery
import app.fit100companion.protocol.sync.SyncReport
import app.fit100companion.protocol.sync.TypeResult
import app.fit100companion.protocol.sync.PhonePreferences
import app.fit100companion.protocol.sync.WatchHandshake
import app.fit100companion.protocol.sync.WatchInfo
import app.fit100companion.protocol.sync.WatchSession
import app.fit100companion.protocol.sync.WatchSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.TimeSource

/** What the app is doing with the watch right now. */
sealed interface WatchPhase {
    data object Idle : WatchPhase
    data class Connecting(val step: ConnectStep) : WatchPhase

    /** Binding and reading the watch's details. */
    data object Preparing : WatchPhase
    data class Syncing(val type: SyncDataType, val index: Int, val total: Int, val attempt: Int = 1) : WatchPhase

    /** The round is done; the earlier days or nights of [type] are being fetched, [records] of them so far. */
    data class History(val type: SyncDataType, val records: Int) : WatchPhase

    /** The watch stopped answering; a fresh connection is being opened to carry on. */
    data object Reconnecting : WatchPhase

    /** GPS assist data is being fetched (no [total] yet) or sent: [acknowledged] of [total] pieces confirmed by the watch. */
    data class UpdatingAssist(val acknowledged: Int, val total: Int) : WatchPhase
    data object Stopping : WatchPhase

    val busy: Boolean get() = this != Idle
}

/** How one data type fared in the last sync's round. */
@Serializable
data class TypeStatus(val type: SyncDataType, val state: State, val detail: String? = null) {
    enum class State {
        SYNCED,

        /** The watch answered, but sent nothing of this type. */
        EMPTY,

        /** The watch did not answer the fetch at all: nothing is known of what it holds. */
        NO_ANSWER,
        FAILED,
        NOT_REACHED,
    }
}

/** How the last sync ended, kept on the phone ([SyncOutcomeStore]). */
@Serializable
data class SyncOutcome(
    val kind: Kind,
    val atEpochMillis: Long,
    /** Workouts new to the phone. */
    val sessions: Int = 0,
    /** Days the phone now holds more of than before: steps, heart rate or SpO2. */
    val days: Int = 0,
    /** Nights of sleep the phone now holds more of than before. */
    val nights: Int = 0,
    /** The watch still holds records this sync did not fetch; the next sync brings them. */
    val moreWaiting: Boolean = false,
    /** Technical detail for the user who wants it; the UI shows its own wording first. */
    val detail: String? = null,
    /** Each type of the sync's round, in the order it was asked for; empty when no type had its turn. */
    val types: List<TypeStatus> = emptyList(),
    /**
     * The days since the last finished sync the watch no longer held ([MissedDays]), as "2015-11-20":
     * another app most likely collected them, and any workout of those days, first.
     */
    val missedDays: List<String> = emptyList(),
) {
    /** True when the sync brought nothing the phone did not hold already. */
    val nothingNew: Boolean get() = sessions == 0 && days == 0 && nights == 0

    enum class Kind {
        /** Every type of the round was fetched and closed. */
        COMPLETE,

        /** Some types did not sync; what arrived is saved. */
        PARTIAL,

        /** The user stopped the sync. */
        STOPPED,

        /** The sync was cut off with the app (the system ended it, or the phone restarted); what arrived before is saved. */
        INTERRUPTED,

        /** No connection could be made (watch out of reach, Bluetooth off, pairing declined). */
        NOT_CONNECTED,
    }
}

data class WatchUiState(
    val paired: PairedWatch? = null,
    val phase: WatchPhase = WatchPhase.Idle,
    val info: WatchInfo? = null,
    val lastOutcome: SyncOutcome? = null,
    val lastSyncMillis: Long? = null,
    /** A diagnostic log of the last sync is kept and can be viewed and shared. */
    val hasDiagnostics: Boolean = false,
)

/** The watch as the screens see it: its state and the user's actions. */
interface WatchController {
    val state: StateFlow<WatchUiState>

    /** Remembers [watch] and switches the screens from sample data to the watch's data. */
    fun pair(watch: PairedWatch)

    /** Forgets the paired watch. Synced data stays on the phone. */
    fun forget()

    /**
     * Brings everything the watch holds that the phone does not have yet: today, every workout
     * and route it has not handed over, and the earlier days and nights it keeps.
     */
    fun syncNow()

    /** Stops a running sync as gently as the protocol allows. */
    fun stop()

    /** The diagnostic log of the last sync, as readable text, or null when there is none. */
    fun diagnosticLog(): String?

    /**
     * Every raw watch record kept on the phone, one line each with all its bytes, ready to be
     * shared for decoding; null when there is none yet.
     */
    suspend fun rawRecordsReport(): String?

    /** What the app keeps about GPS assist data; null where the app has none (sample screens, tests). */
    val assist: StateFlow<AssistRecord?> get() = MutableStateFlow(null)

    /**
     * The user's "update now": fetches fresh assist files when the cached ones are old, then sends
     * them to the watch on a connection of its own, when [AssistPolicy.manualReady] allows it. A
     * complete sync does the same by itself when [AssistPolicy.refreshDue].
     */
    fun updateAssistData() = Unit

    /** The log of the last assist update, as readable text, or null when none ran. */
    fun assistLog(): String? = null
}

/** Where the diagnostic log of the last sync is kept on the phone. */
interface SyncDiagnosticsStore {
    fun save(text: String)
    fun load(): String?
    val hasLog: Boolean get() = load() != null

    class InMemory(private var text: String? = null) : SyncDiagnosticsStore {
        override fun save(text: String) {
            this.text = text
        }

        override fun load(): String? = text
    }
}

/**
 * Runs one sync at a time: connect, the connect sequence that makes the watch take the phone
 * as its companion, then the round and the history phase of [WatchSync], save, disconnect.
 *
 * When the watch stops answering part-way, the sync closes the connection, opens a fresh one,
 * runs the connect sequence again and carries on with the types still to come (see
 * [WatchSync]). Every connection is closed afterwards, whatever happened, so a failed or
 * stopped sync never leaves a half-open link. Data is saved record by record as it arrives,
 * before the watch is told it may move on, and the outcome counts only what the phone did not
 * hold before: new workouts, days and nights.
 *
 * Every sync writes a diagnostic log (requests, answers, timeouts, recoveries) that is kept on
 * the phone for the user to view and share; see [diagnosticLog]. After every sync the records
 * kept raw are read again ([recoverKept]), so a workout or route the app could not place when
 * it arrived reaches Activities as soon as this app version can read it.
 *
 * The outcome of the last sync is kept on the phone ([outcomes]); a sync that began and never
 * ended, because the system ended the app with it, is shown as cut off at the next start.
 */
class WatchSyncManager(
    private val settings: AppSettings,
    private val transportFor: (PairedWatch) -> GattTransport,
    /** Saves what the watch handed out; returns what the phone now holds that it did not before. */
    private val save: suspend (SyncOutput) -> SyncSaved,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val connector: WatchConnector = WatchConnector(),
    /** The clock the protocol's pauses and answer times are measured with. */
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /** A fixed round; null builds the round from the watch's own feature table. */
    private val plan: List<SyncDataType>? = null,
    private val diagnostics: SyncDiagnosticsStore = SyncDiagnosticsStore.InMemory(),
    /** First lines of every diagnostic log, such as the app version. */
    private val logHeader: List<String> = emptyList(),
    /** The raw watch records kept on the phone, for [rawRecordsReport]. */
    private val rawRecords: suspend () -> List<StoredRawRecord> = { emptyList() },
    /** Reads the kept workout and route records again; see [SyncStore.recoverKept]. */
    private val recoverKept: suspend () -> KeptRecovery = { KeptRecovery.NONE },
    /** Where the last outcome is kept, and a running sync noted. */
    private val outcomes: SyncOutcomeStore = SyncOutcomeStore.InMemory(),
    /**
     * Runs once a sync that brought something new has ended and its log is kept, such as the
     * automatic backup; a failure there is the caller's to show and never changes the outcome.
     */
    private val afterSync: suspend (SyncOutcome) -> Unit = {},
    /** What this watch did with the trial types, so one it does not serve is never asked again. */
    private val trials: TrialTypes = TrialTypes.InMemory(),
    /** GPS assist data: the files, their record and the push log; null leaves the feature out. */
    private val assistData: AssistData? = null,
    /** The phone's language, clock format and week as they are now, set on the watch on every connection. */
    private val phonePreferences: () -> PhonePreferences = { PhonePreferences.ofLocale(Locale.getDefault(), uses24HourClock = true) },
) : WatchController {
    private val mutable = MutableStateFlow(
        WatchUiState(
            paired = settings.pairedWatch.value,
            lastSyncMillis = settings.lastSyncMillis.value,
            hasDiagnostics = diagnostics.hasLog,
            lastOutcome = restoredOutcome(),
        ),
    )
    override val state: StateFlow<WatchUiState> = mutable.asStateFlow()


    private val assistRecord = MutableStateFlow(assistData?.let { data -> runCatching { data.store.load() }.getOrNull() ?: AssistRecord() })
    override val assist: StateFlow<AssistRecord?> = assistRecord.asStateFlow()

    /** One download or push of assist data at a time. */
    private val assistLock = Mutex()

    @Volatile private var job: Job? = null

    @Volatile private var active: WatchSession? = null

    /** The user asked the running sync to stop; a connection opened from now on is stopped at once. */
    @Volatile private var stopping = false

    override fun pair(watch: PairedWatch) {
        if (mutable.value.phase.busy) return
        if (watch.address != settings.pairedWatch.value?.address) trials.clear()
        settings.setPairedWatch(watch)
        settings.setSampleMode(false)
        mutable.update { it.copy(paired = watch, info = null, lastOutcome = null) }
    }

    override fun forget() {
        stop()
        settings.setPairedWatch(null)
        mutable.update { WatchUiState(lastSyncMillis = it.lastSyncMillis, hasDiagnostics = it.hasDiagnostics) }
    }

    override fun syncNow() {
        val watch = settings.pairedWatch.value ?: return
        if (job?.isActive == true) return
        stopping = false
        mutable.update { it.copy(phase = WatchPhase.Connecting(ConnectStep.CONNECTING)) }
        runCatching { outcomes.started(clock.millis()) }
        job = scope.launch { runSync(watch) }.also { started ->
            // A sync cancelled before it ran never reaches its own clean-up; settle the state here.
            started.invokeOnCompletion {
                if (mutable.value.phase.busy) finish(SyncOutcome(SyncOutcome.Kind.STOPPED, clock.millis()))
            }
        }
    }

    /**
     * The outcome kept from the last sync. A sync noted as running is one the app never saw end:
     * the system ended the app with it. It is shown as cut off, and kept so.
     */
    private fun restoredOutcome(): SyncOutcome? = runCatching {
        val since = outcomes.runningSince() ?: return@runCatching outcomes.load()
        SyncOutcome(SyncOutcome.Kind.INTERRUPTED, since).also {
            outcomes.save(it)
            outcomes.finished()
        }
    }.getOrNull()

    override fun stop() {
        val running = job ?: return
        if (!running.isActive) return
        mutable.update { it.copy(phase = WatchPhase.Stopping) }
        stopping = true
        val session = active
        // While a session runs, abort it so the round can close the type it is on; otherwise
        // (connecting or reconnecting) there is nothing to close, so cancel outright.
        if (session != null) session.abort() else running.cancel()
    }

    override fun diagnosticLog(): String? = runCatching { diagnostics.load() }.getOrNull()

    override fun assistLog(): String? = assistData?.let { runCatching { it.store.loadLog() }.getOrNull() }

    override fun updateAssistData() {
        val watch = settings.pairedWatch.value ?: return
        val record = assistRecord.value ?: return
        if (job?.isActive == true || mutable.value.phase.busy) return
        if (!AssistPolicy.manualReady(record, clock.millis())) return
        stopping = false
        mutable.update { it.copy(phase = WatchPhase.UpdatingAssist(0, 0)) }
        job = scope.launch { runAssist(watch, manual = true) }.also { started ->
            started.invokeOnCompletion { if (mutable.value.phase.busy) mutable.update { it.copy(phase = WatchPhase.Idle) } }
        }
    }

    private fun saveAssist(record: AssistRecord) {
        val data = assistData ?: return
        runCatching { data.store.save(record) }
        assistRecord.value = record
    }

    /** Downloads, checks and merges fresh files, and keeps them; returns the merged file. */
    private suspend fun download(data: AssistData, log: SyncLog): ByteArray {
        log.note("GPS assist: downloading the prediction files" + (data.source.origin?.let { " from $it" } ?: ""))
        val bundle = AssistFetch.fetch(data.source, clock.millis(), log::note)
        data.store.saveFile(bundle.container)
        val cached = CachedAssist(clock.millis(), bundle.generatedAtMillis, bundle.container.size, AssistFetch.digest("SHA-256", bundle.container), bundle.files)
        saveAssist((assistRecord.value ?: AssistRecord()).copy(cached = cached))
        return bundle.container
    }

    /** The file to push: the cached one while it is fresh and intact, otherwise a new download. */
    private suspend fun freshFile(data: AssistData, log: SyncLog): Pair<ByteArray, CachedAssist> {
        val record = assistRecord.value ?: AssistRecord()
        val cached = record.cached
        if (cached != null && !AssistPolicy.needsDownload(record, clock.millis())) {
            val bytes = runCatching { data.store.loadFile() }.getOrNull()
            if (bytes != null && AssistFetch.digest("SHA-256", bytes) == cached.sha256) {
                log.note("GPS assist: using the files downloaded ${DATE_TIME.format(Instant.ofEpochMilli(cached.downloadedAtMillis).atZone(clock.zone))}")
                return bytes to cached
            }
            log.note("GPS assist: the kept file does not match its checksum; downloading again")
        }
        val bytes = download(data, log)
        return bytes to assistRecord.value!!.cached!!
    }

    /**
     * One assist update, started by the user ([manual]) or after a complete sync: fresh files, then a connection of its own, the
     * connect sequence, [WatchSession.pushAssistFile], disconnect. The attempt is kept before the
     * first write, so a hang or a killed app still shows that a push began; every step goes to the
     * push log.
     */
    private suspend fun runAssist(watch: PairedWatch, manual: Boolean) {
        val data = assistData ?: return
        val log = SyncLog(clock::millis)
        // After a sync the screen keeps saying what the connection is for.
        val sync = Sync(watch, log, showSteps = manual)
        val startedBy = if (manual) "by the user" else "after a sync"
        // The state at rest an earlier push found; the automatic one writes nothing else to a watch in another.
        val before = assistRecord.value ?: AssistRecord()
        val idleGpsState = if (manual) null else before.lastSuccess?.idleGpsState ?: AssistTransfer.GPS_AT_REST
        log.note("GPS assist: update started $startedBy for ${watch.name}")
        var attempt = AssistAttempt(clock.millis(), manual, AssistAttempt.STARTED)
        var success: AssistSuccess? = null
        var pushed: CachedAssist? = null
        var result: AssistPushResult? = null
        try {
            assistLock.withLock {
                val (file, cached) = freshFile(data, log)
                pushed = cached
                if (stopping) throw ExchangeAbortedException("GPS assist push")
                // The sync's connection has just closed: give the watch time to notice.
                if (!manual) delay(Pacing.RECONNECT_PAUSE)
                val session = sync.connect()
                if (stopping) throw ExchangeAbortedException("GPS assist push")
                saveAssist((assistRecord.value ?: before).copy(lastAttempt = attempt))
                val chunk = session.pieceSize - AssistTransfer.PIECE_HEADER
                phase(WatchPhase.UpdatingAssist(0, (file.size + chunk - 1) / chunk))
                val pushedResult = session.pushAssistFile(file, IcoeAssist.WATCH_FILE_NAME, idleGpsState) { done, total ->
                    phase(WatchPhase.UpdatingAssist(done, total))
                }
                result = pushedResult
                attempt = attempt.copy(outcome = pushedResult.outcome.name, piecesSent = pushedResult.piecesSent, piecesTotal = pushedResult.piecesTotal, detail = pushedResult.detail)
                if (pushedResult.succeeded) success = AssistSuccess(clock.millis(), cached.generatedAtMillis, pushedResult.gpsBefore?.gpsState)
            }
        } catch (e: CancellationException) {
            attempt = attempt.copy(outcome = AssistAttempt.STOPPED, detail = if (stopping) "stopped by the user" else "the app stopped it")
            saveAssist((assistRecord.value ?: before).copy(lastAttempt = attempt))
            throw e
        } catch (e: ExchangeAbortedException) {
            attempt = attempt.copy(outcome = AssistAttempt.STOPPED, detail = "stopped by the user")
        } catch (e: AssistDownloadException) {
            log.note("GPS assist: download failed: ${e.message}")
            attempt = attempt.copy(outcome = AssistAttempt.DOWNLOAD_FAILED, detail = e.message)
        } catch (e: java.io.IOException) {
            log.note("GPS assist: download failed: ${e.javaClass.simpleName}: ${e.message}")
            attempt = attempt.copy(outcome = AssistAttempt.DOWNLOAD_FAILED, detail = e.message ?: e.javaClass.simpleName)
        } catch (e: ConnectException) {
            log.note("GPS assist: could not connect: ${e.message}")
            if (e.unreachable) log.note("GPS assist: $UNREACHABLE_NOTE")
            attempt = attempt.copy(outcome = if (e.unreachable) AssistAttempt.UNREACHABLE else AssistAttempt.NOT_CONNECTED, detail = e.message)
        } catch (e: SecurityException) {
            log.note("GPS assist: Bluetooth permission missing: ${e.message}")
            attempt = attempt.copy(outcome = AssistAttempt.NOT_CONNECTED, detail = "Bluetooth permission missing")
        } catch (e: Exception) {
            log.note("GPS assist: failed: ${e.javaClass.simpleName}: ${e.message}")
            attempt = attempt.copy(outcome = AssistAttempt.FAILED, detail = e.message ?: e.javaClass.simpleName)
        } finally {
            sync.disconnect()
            val record = (assistRecord.value ?: before).let { r ->
                // An attempt that did not reach the watch never blocks the next try.
                r.copy(lastAttempt = attempt, lastSuccess = success ?: r.lastSuccess)
            }
            saveAssist(record)
            val header = listOf("Fit100 Companion GPS assist update log") + logHeader + listOfNotNull(
                "Started: $startedBy",
                "Result: ${attempt.outcome.lowercase().replace('_', ' ')}" + (attempt.detail?.let { ", $it" } ?: ""),
                result?.let { "Pieces: ${it.piecesSent} of ${it.piecesTotal} acknowledged, ${it.bytesSent} of ${it.fileBytes} bytes; PRN granted ${it.grantedPrn ?: "-"}; last watch error ${it.watchError ?: "-"}" },
                result?.let { "GPS status before: ${it.gpsBefore ?: "no answer"}; after: ${it.gpsAfter ?: "no answer"}" },
                pushed?.let { p -> "File: ${IcoeAssist.WATCH_FILE_NAME}, ${p.bytes} bytes, SHA-256 ${p.sha256}, generated ${DATE_TIME.format(Instant.ofEpochMilli(p.generatedAtMillis).atZone(clock.zone))}; " + p.files.joinToString { "${it.name} ${it.bytes} B MD5 ${it.md5}" } },
                // The host only, as in the download lines: the full address stays out of shared logs.
                data.source.origin?.let { "Source: $it (Rx Networks StarCourse, over the address IDO publishes in its public SDK; not an official free source)" }
                    ?: "Source: none, no download address is set up for GPS assist data",
            )
            runCatching { data.store.saveLog(log.render(clock.zone, header)) }
            // Idle also when the app cancels it, so a complete sync before it keeps its outcome.
            mutable.update { it.copy(phase = WatchPhase.Idle) }
        }
    }

    override suspend fun rawRecordsReport(): String? {
        val records = rawRecords()
        if (records.isEmpty()) return null
        val header = buildList {
            add(RawRecordReport.TITLE)
            addAll(logHeader)
            add("Exported: ${DATE_TIME.format(Instant.ofEpochMilli(clock.millis()).atZone(clock.zone))}")
            settings.pairedWatch.value?.let { add("Watch: ${it.name}, firmware ${mutable.value.info?.firmware ?: "?"}") }
        }
        return RawRecordReport.render(records, clock.zone, header)
    }

    /**
     * One sync's connections and log. Every connection of the sync gets a fresh [WatchSession]
     * with the sync's one [SyncLedger], so a reconnect never starts the count of what was asked over.
     */
    private inner class Sync(
        private val watch: PairedWatch,
        val log: SyncLog,
        /** False keeps the screen's step as it is while connecting. */
        private val showSteps: Boolean = true,
    ) {
        private val ledger = SyncLedger()
        var info: WatchInfo? = null
            private set
        private var connection: WatchConnection? = null

        /** True once a connection of this sync sent the one-time bind: a reconnect does not send it again. */
        private var bindSent = false

        /** Opens a connection and runs the connect sequence; returns its ready session. */
        suspend fun connect(): WatchSession {
            val transport = try {
                transportFor(watch)
            } catch (e: Exception) {
                throw ConnectException(ConnectStep.CONNECTING, e.message ?: "Bluetooth is not available", e)
            }
            val opened = connector.open(transport) { step ->
                log.note("connect: $step")
                if (showSteps) phase(WatchPhase.Connecting(step))
            }
            connection = opened
            val session = WatchSession(opened.link, scope, ledger, log, timeSource).also { active = it }
            // A stop that came while this connection opened stops its session before anything is written.
            if (stopping) session.abort()
            log.note("connect: connected, MTU ${opened.mtu}, the link carries ${opened.link.maxWriteSize} bytes per write, requests are cut at ${session.pieceSize}")
            if (showSteps) phase(WatchPhase.Preparing)
            log.note("handshake: start")
            val found = WatchHandshake(session, clock, Build.VERSION.SDK_INT, bindAllowed = !bindSent, preferences = phonePreferences()).run()
            if (found.bind.sent) bindSent = true
            log.note(
                "handshake: done, ${found.summary}; firmware ${found.firmware ?: "?"}, battery ${found.batteryPercent ?: "?"}%, " +
                    "feature table ${SyncLog.hex(found.featureTable)}, extended table ${SyncLog.hex(found.extendedTable)}",
            )
            info = found
            mutable.update { it.copy(info = found) }
            return session
        }

        /** Closes the session and the connection, if any. */
        fun disconnect() {
            active?.close()
            active = null
            connection?.close()
            if (connection != null) log.note("connect: disconnected")
            connection = null
        }

        val recovery = SyncRecovery { reason ->
            if (stopping) throw ExchangeAbortedException("reconnect")
            phase(WatchPhase.Reconnecting)
            log.note("recovery: closing the connection ($reason)")
            disconnect()
            delay(Pacing.RECONNECT_PAUSE)
            if (stopping) throw ExchangeAbortedException("reconnect")
            connect()
        }
    }

    private suspend fun runSync(watch: PairedWatch) {
        val log = SyncLog(clock::millis)
        val sync = Sync(watch, log)
        var saved = SyncSaved.NONE
        var dataHeld: Long? = null
        var history = emptyList<HistoryResult>()
        var refreshAssist = false
        // The day of the last finished sync before this one: the stored days after it are due now.
        val lastSyncDay = settings.lastSyncMillis.value?.let { Instant.ofEpochMilli(it).atZone(clock.zone).toLocalDate() }
        log.note("sync: started for ${watch.name}")
        try {
            val first = sync.connect()
            val info = sync.info!!
            val full = plan ?: info.syncPlan
            val retired = full.filter { it.trial && trials.state(it) == TrialTypes.State.RETIRED }
            if (retired.isNotEmpty()) log.note("sync: not asked, the watch did not serve them before: ${retired.joinToString(", ") { it.name.lowercase() }}")
            val report = WatchSync(
                first,
                clock.zone,
                full - retired.toSet(),
                nowMillis = clock::millis,
                recovery = sync.recovery,
                log = log,
            ).run(
                onProgress = { progress ->
                    // A trial type counts as not served until the watch answers it, so a sync cut off on it never asks it again.
                    if (progress is SyncProgress.Round && progress.type.trial && trials.state(progress.type) != TrialTypes.State.ANSWERED) {
                        trials.set(progress.type, TrialTypes.State.RETIRED)
                    }
                    phase(
                        when (progress) {
                            is SyncProgress.Round -> WatchPhase.Syncing(progress.type, progress.index, progress.total, progress.attempt)
                            is SyncProgress.History -> WatchPhase.History(progress.type, progress.records)
                        },
                    )
                },
            ) { output ->
                val brought = save(output)
                saved += brought
                log.note("saved ${if ((output as? SyncOutput.Daily)?.stored == true) "stored " else ""}${output.type.name.lowercase()}: ${describe(output)}; ${describe(brought)}")
            }
            dataHeld = report.dataHeldBytes
            history = report.history
            noteTrials(report, log)
            saved += SyncSaved(workouts = recoverKeptRecords(log).sessions)
            val missed = MissedDays.of(lastSyncDay, Instant.ofEpochMilli(clock.millis()).atZone(clock.zone).toLocalDate(), report.history)
            if (missed.isNotEmpty()) {
                log.note(
                    "history: the watch no longer held ${missed.joinToString(", ")}, days after the last finished sync (${lastSyncDay}); " +
                        "another app most likely collected them, and any workout of those days, first",
                )
            }
            val outcome = outcomeOf(report, sync.info ?: info, saved, missed.map { it.toString() })
            // Only now, with everything saved. The phase goes straight on to it, never idle in between.
            refreshAssist = outcome.kind == SyncOutcome.Kind.COMPLETE && assistRefreshDue()
            finish(outcome, if (refreshAssist) WatchPhase.UpdatingAssist(0, 0) else WatchPhase.Idle)
        } catch (e: CancellationException) {
            log.note("sync: cancelled")
            finish(stoppedOutcome(saved))
            throw e
        } catch (e: ConnectException) {
            log.note("sync: could not connect: ${e.message}")
            if (e.unreachable) log.note("sync: $UNREACHABLE_NOTE")
            finish(SyncOutcome(SyncOutcome.Kind.NOT_CONNECTED, clock.millis(), detail = e.message))
        } catch (e: SecurityException) {
            log.note("sync: Bluetooth permission missing: ${e.message}")
            finish(SyncOutcome(SyncOutcome.Kind.NOT_CONNECTED, clock.millis(), detail = "Bluetooth permission missing: ${e.message}"))
        } catch (e: ExchangeAbortedException) {
            log.note("sync: stopped by the user")
            finish(stoppedOutcome(saved))
        } catch (e: Exception) {
            log.note("sync: failed: ${e.javaClass.simpleName}: ${e.message}")
            finish(
                SyncOutcome(
                    SyncOutcome.Kind.PARTIAL, clock.millis(), saved.workouts, saved.days.size, saved.nights.size,
                    moreWaiting = true, detail = e.message ?: e.javaClass.simpleName,
                ),
            )
        } finally {
            sync.disconnect()
            keepLog(log, watch, sync.info, dataHeld, history)
        }
        val outcome = mutable.value.lastOutcome
        if (outcome != null && !outcome.nothingNew) {
            try {
                // A Stop aimed at the assist update that follows never cuts this off.
                withContext(if (refreshAssist) NonCancellable else EmptyCoroutineContext) { afterSync(outcome) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The sync and its data are saved; what follows it never changes that.
            }
        }
        // Its failures are kept with the assist record and never touch the sync's outcome; the next sync tries again.
        if (refreshAssist) runAssist(watch, manual = false)
    }

    /** True when a complete sync also sends fresh assist data: a source is set up and the policy says due. */
    private fun assistRefreshDue(): Boolean {
        val data = assistData ?: return false
        val record = assistRecord.value ?: return false
        return data.source.origin != null && AssistPolicy.refreshDue(record, clock.millis())
    }

    /**
     * Keeps what the watch did with each trial type of [report]: answered, or left unanswered,
     * stalled on, or (in the history phase) left a stored fetch unanswered, after which it is
     * never asked again. A trial type the sync did not reach stays as it was.
     */
    private fun noteTrials(report: SyncReport, log: SyncLog) {
        for (result in report.results.filter { it.type.trial }) {
            val silentLater = report.history.any { it.type == result.type && it.outcome == HistoryResult.Outcome.SILENT }
            val state = when {
                result is TypeResult.Synced && !result.silent && !silentLater -> TrialTypes.State.ANSWERED
                result is TypeResult.Synced || result is TypeResult.Failed -> TrialTypes.State.RETIRED
                else -> continue
            }
            trials.set(result.type, state)
            if (state == TrialTypes.State.RETIRED) log.note("type ${result.type.name.lowercase()}: the watch does not serve it; it is never asked again")
        }
    }

    private fun stoppedOutcome(saved: SyncSaved) =
        SyncOutcome(SyncOutcome.Kind.STOPPED, clock.millis(), saved.workouts, saved.days.size, saved.nights.size)

    /**
     * Reads the kept workout and route records again. The round has saved its data by now, so a
     * failure here is noted and never fails the sync.
     */
    private suspend fun recoverKeptRecords(log: SyncLog): KeptRecovery = try {
        recoverKept().also { found ->
            if (found != KeptRecovery.NONE) {
                log.note("kept records: ${found.sessions} workout(s) new to this phone and ${found.tracks} route(s) joined, read again from records kept earlier")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.note("kept records: could not be read again: ${e.javaClass.simpleName}: ${e.message}")
        KeptRecovery.NONE
    }

    private fun describe(output: SyncOutput): String = when (output) {
        is SyncOutput.Daily -> "${output.records.size} record(s), ${output.empty} empty, ${output.failures.size} kept raw only"
        is SyncOutput.Sessions -> "${output.sessions.size} session(s), ${output.unmatchedTracks.size} unmatched track(s), " +
            "${output.empty} empty answer(s), ${output.failures.size} kept raw only"
    }

    /** What a save brought, for the log. */
    private fun describe(saved: SyncSaved): String =
        if (saved.nothing) {
            "the phone held all of it already"
        } else {
            listOfNotNull(
                saved.workouts.takeIf { it > 0 }?.let { "$it new workout(s)" },
                saved.days.takeIf { it.isNotEmpty() }?.let { "more of ${it.sorted().joinToString(", ")}" },
                saved.nights.takeIf { it.isNotEmpty() }?.let { "the night ending ${it.sorted().joinToString(", ")}" },
            ).joinToString("; ")
        }

    /** Saves the log with a header that says what the sync was and how it ended. */
    private fun keepLog(log: SyncLog, watch: PairedWatch, info: WatchInfo?, dataHeld: Long?, history: List<HistoryResult>) {
        val outcome = mutable.value.lastOutcome
        val header = buildList {
            add("Fit100 Companion sync log")
            addAll(logHeader)
            add("Started: ${log.entries().firstOrNull()?.let { DATE_TIME.format(Instant.ofEpochMilli(it.atMillis).atZone(clock.zone)) } ?: "?"}")
            add("Watch: ${watch.name}, firmware ${info?.firmware ?: "?"}")
            dataHeld?.let { add("Data held: the watch reported $it byte(s) of stored data when the round began") }
            add("Outcome: ${outcome?.kind?.name?.lowercase() ?: "?"}" + (outcome?.let { ", ${it.sessions} new workout(s), ${it.days} day(s) and ${it.nights} night(s) gained" + if (it.moreWaiting) ", more is waiting on the watch" else "" } ?: ""))
            outcome?.types?.forEach { add("  ${it.type.name.lowercase()}: ${it.state.name.lowercase().replace('_', ' ')}${it.detail?.let { d -> " - $d" } ?: ""}") }
            outcome?.missedDays?.takeIf { it.isNotEmpty() }?.let { add("Missed: the watch no longer held ${it.joinToString(", ")}; another app most likely collected them first") }
            if (history.isNotEmpty()) {
                add("Earlier days, nights and workouts, after the round on the same connection:")
                history.forEach { add("  ${it.line}") }
            }
            outcome?.detail?.let { add("Details: $it") }
            add("Lines: local time, time since the line before, event. '>' request, '<' answer, '->' bytes written, '<-' bytes notified, 'x' failure, '~' silence.")
            add("'record' lines say what became of each answer; 'record bytes' lines carry every byte of it, from the magic da ad da ad on.")
        }
        runCatching { diagnostics.save(log.render(clock.zone, header)) }
            .onSuccess { mutable.update { it.copy(hasDiagnostics = true) } }
    }

    private fun outcomeOf(report: SyncReport, info: WatchInfo, saved: SyncSaved, missedDays: List<String>): SyncOutcome {
        val now = clock.millis()
        val types = report.results.map { result ->
            when (result) {
                is TypeResult.Synced -> TypeStatus(
                    result.type,
                    when {
                        result.silent -> TypeStatus.State.NO_ANSWER
                        result.empty -> TypeStatus.State.EMPTY
                        else -> TypeStatus.State.SYNCED
                    },
                )
                is TypeResult.Failed -> TypeStatus(result.type, TypeStatus.State.FAILED, result.reason)
                is TypeResult.NotReached -> TypeStatus(result.type, TypeStatus.State.NOT_REACHED, result.reason)
            }
        }
        fun outcome(kind: SyncOutcome.Kind, detail: String? = null) =
            SyncOutcome(kind, now, saved.workouts, saved.days.size, saved.nights.size, report.moreWaiting, detail, types, missedDays)
        if (report.finished) {
            settings.setLastSync(now)
            mutable.update { it.copy(lastSyncMillis = now) }
            // A stop during the history phase is the user's stop, though the round itself was complete.
            return outcome(if (report.historyStoppedByUser) SyncOutcome.Kind.STOPPED else SyncOutcome.Kind.COMPLETE)
        }
        val kind = if (report.stoppedByUser) SyncOutcome.Kind.STOPPED else SyncOutcome.Kind.PARTIAL
        val stop = report.stopReason?.let { "$it; " }.orEmpty()
        return outcome(kind, "$stop${report.summary} (${info.summary})")
    }

    private fun phase(phase: WatchPhase) {
        mutable.update { if (it.phase == WatchPhase.Stopping) it else it.copy(phase = phase) }
    }

    private fun finish(outcome: SyncOutcome, next: WatchPhase = WatchPhase.Idle) {
        mutable.update { it.copy(phase = if (next.busy && it.phase == WatchPhase.Stopping) it.phase else next, lastOutcome = outcome) }
        runCatching {
            outcomes.save(outcome)
            outcomes.finished()
        }
    }

    private companion object {
        val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx")

        /** What a connect that the watch never answered means, in the log the user shares. */
        const val UNREACHABLE_NOTE = "the watch is not reachable: it takes one connection at a time, so it may be connected to another device (a computer, another phone or app), or it is out of range; nothing was sent, try again"
    }
}
