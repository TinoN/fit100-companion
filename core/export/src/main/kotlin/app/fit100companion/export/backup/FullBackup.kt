package app.fit100companion.export.backup

import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionArchive
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.ModelJson
import app.fit100companion.model.RawWatchRecord
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * The full backup: everything the app keeps on the phone, losslessly, in one ZIP file that the
 * app's own import reads back, on this phone or another.
 *
 * Inside, [MANIFEST] comes first and says what the file is. Each training is its own
 * [SessionArchive] (the same JSON the single-session "JSON archive" export writes) with the
 * watch's raw bytes, under `sessions/`; the raw records that belong to no session, the daily
 * activity and health, each live heart-rate recording and each meditation sit with its heart rate
 * follow in their own JSON entries. Every entry is read on its own, so a backup of any size needs
 * no more memory than its largest session.
 */
object FullBackup {
    const val FORMAT_ID = "fit100-companion-backup"
    const val CURRENT_VERSION = 1
    const val MANIFEST = "fit100-companion-backup.json"
    const val MIME_TYPE = "application/zip"

    private const val SESSIONS = "sessions/"
    private const val RAW_WITHOUT_SESSION = "raw-records/without-session.json"
    private const val DAILY_ACTIVITY = "daily/activity.json"
    private const val DAILY_HEALTH = "daily/health.json"
    private const val HEART_RATE = "heart-rate/"
    private const val MEDITATION = "meditation/"

    private val json = ModelJson.compact
    private val fileDate = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /** The backup's file name, dated the day it is made. */
    fun fileName(today: LocalDate): String = "fit100-companion-backup-${fileDate.format(today)}.zip"

    /** What a backup made now would hold. */
    suspend fun contents(source: ExportSource): BackupContents = BackupContents(
        sessions = source.sessions().size,
        rawRecordsWithoutSession = source.rawRecordsWithoutSession().size,
        dailyActivityDays = source.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY).size,
        dailyHealthDays = source.dailyHealth(ExportSource.FIRST_DAY, ExportSource.LAST_DAY).size,
        heartRateRecordings = source.heartRateRecordings().size,
        meditations = source.meditations().size,
    )

    /**
     * Writes everything in [source] to [out] as a backup and returns what it holds; [onProgress]
     * hears how many of the entries are written. [out] is left open.
     */
    suspend fun write(
        source: ExportSource,
        out: OutputStream,
        metadata: ExportMetadata = ExportMetadata(),
        clock: Clock = Clock.systemUTC(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): BackupContents {
        val sessions = source.sessions()
        val unlinked = source.rawRecordsWithoutSession()
        val activity = source.dailyActivity(ExportSource.FIRST_DAY, ExportSource.LAST_DAY)
        val health = source.dailyHealth(ExportSource.FIRST_DAY, ExportSource.LAST_DAY)
        val recordings = source.heartRateRecordings()
        val meditations = source.meditations()
        val contents = BackupContents(sessions.size, unlinked.size, activity.size, health.size, recordings.size, meditations.size)
        val exportedAt = clock.instant().epochSecond
        val total = 4 + sessions.size + recordings.size + meditations.size
        var done = 0
        val zip = ZipOutputStream(NonClosing(out))
        fun <T> entry(name: String, serializer: KSerializer<T>, value: T) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            onProgress(++done, total)
        }
        entry(MANIFEST, BackupManifest.serializer(), BackupManifest(creator = metadata.creatorName, creatorVersion = metadata.appVersion, exportedAtEpochSecond = exportedAt, contents = contents))
        sessions.forEach { overview ->
            coroutineContext.ensureActive()
            val session = source.session(overview.id)
            if (session != null) {
                val archive = SessionArchive(
                    creator = metadata.creatorName,
                    creatorVersion = metadata.appVersion,
                    exportedAtEpochSecond = exportedAt,
                    session = session,
                    rawRecords = source.rawRecords(session.id),
                )
                entry("$SESSIONS${safeName(session.id)}.json", SessionArchive.serializer(), archive)
            } else {
                onProgress(++done, total)
            }
        }
        entry(RAW_WITHOUT_SESSION, ListSerializer(RawWatchRecord.serializer()), unlinked)
        entry(DAILY_ACTIVITY, ListSerializer(DailyActivity.serializer()), activity)
        entry(DAILY_HEALTH, ListSerializer(DailyHealth.serializer()), health)
        recordings.forEach { recording ->
            coroutineContext.ensureActive()
            val summary = recording.summary
            val backup = BackupHeartRateRecording(
                startedAtEpochMillis = summary.startedAtEpochMillis,
                endedAtEpochMillis = summary.endedAtEpochMillis,
                samples = source.heartRateSamples(recording.id).map(::BackupHeartRateSample),
            )
            entry("$HEART_RATE${summary.startedAtEpochMillis}.json", BackupHeartRateRecording.serializer(), backup)
        }
        meditations.forEach { meditation ->
            coroutineContext.ensureActive()
            val backup = BackupMeditation(meditation, source.meditationHeartRate(meditation.id).map(::BackupHeartRateSample))
            entry("$MEDITATION${safeName(meditation.id)}.json", BackupMeditation.serializer(), backup)
        }
        // Closing the ZIP frees its compressor; the caller's stream stays open.
        zip.close()
        return contents
    }

    /** Whether [head], the first bytes of a file, may start a backup: it is a ZIP file. */
    fun mayBeBackup(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()

    /**
     * Reads a backup from [input] into [sink], entry by entry, and returns what it brought.
     * Throws [NotABackupException] when [input] is not a backup of this app, or of a newer version
     * of it, before anything reaches [sink]; throws [IOException] when it cannot be read to its end.
     */
    suspend fun read(input: InputStream, sink: BackupSink): RestoreSummary {
        val zip = ZipInputStream(input)
        val first = try {
            zip.nextEntry
        } catch (e: IOException) {
            throw NotABackupException("not a ZIP file")
        }
        if (first == null || first.name != MANIFEST) throw NotABackupException("a ZIP file, but not a Fit100 Companion backup")
        val manifest = try {
            json.decodeFromString(BackupManifest.serializer(), zip.readEntry())
        } catch (e: IllegalArgumentException) {
            throw NotABackupException("its description cannot be read")
        }
        if (manifest.format != FORMAT_ID) throw NotABackupException("not a Fit100 Companion backup: format '${manifest.format}'")
        if (manifest.version !in 1..CURRENT_VERSION) {
            throw NotABackupException("made by a newer version of the app (backup version ${manifest.version})")
        }
        var summary = RestoreSummary()
        val days = mutableSetOf<String>()
        while (true) {
            coroutineContext.ensureActive()
            val entry = zip.nextEntry ?: break
            val name = entry.name
            if (entry.isDirectory) continue
            summary = when {
                name.startsWith(SESSIONS) -> {
                    val archive = json.decodeFromString(SessionArchive.serializer(), zip.readEntry())
                    val id = archive.session.id
                    if (sink.session(archive)) summary.copy(sessionsAdded = summary.sessionsAdded + id) else summary.copy(sessionsExisting = summary.sessionsExisting + id)
                }
                name == RAW_WITHOUT_SESSION -> {
                    val records = json.decodeFromString(ListSerializer(RawWatchRecord.serializer()), zip.readEntry())
                    summary.copy(rawRecordsAdded = summary.rawRecordsAdded + sink.rawRecordsWithoutSession(records))
                }
                name == DAILY_ACTIVITY -> {
                    json.decodeFromString(ListSerializer(DailyActivity.serializer()), zip.readEntry()).forEach { if (sink.dailyActivity(it)) days += it.date }
                    summary.copy(daysAdded = days.size)
                }
                name == DAILY_HEALTH -> {
                    json.decodeFromString(ListSerializer(DailyHealth.serializer()), zip.readEntry()).forEach { if (sink.dailyHealth(it)) days += it.date }
                    summary.copy(daysAdded = days.size)
                }
                name.startsWith(HEART_RATE) -> {
                    val recording = json.decodeFromString(BackupHeartRateRecording.serializer(), zip.readEntry())
                    if (sink.heartRateRecording(recording)) summary.copy(heartRateRecordingsAdded = summary.heartRateRecordingsAdded + 1) else summary
                }
                name.startsWith(MEDITATION) -> {
                    val meditation = json.decodeFromString(BackupMeditation.serializer(), zip.readEntry())
                    if (sink.meditation(meditation)) {
                        summary.copy(meditationsAdded = summary.meditationsAdded + 1)
                    } else {
                        summary.copy(meditationsExisting = summary.meditationsExisting + 1)
                    }
                }
                // An entry a later version adds is left for that version.
                else -> summary
            }
        }
        return summary
    }

    private fun ZipInputStream.readEntry(): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Ids are made of letters, digits and dashes; anything else is kept out of entry names. */
    private fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** Leaves the caller's stream open when the ZIP is finished. */
    private class NonClosing(out: OutputStream) : java.io.FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

        override fun close() = flush()
    }
}

/** What a backup holds, as its manifest states it. */
@Serializable
data class BackupContents(
    val sessions: Int = 0,
    val rawRecordsWithoutSession: Int = 0,
    val dailyActivityDays: Int = 0,
    val dailyHealthDays: Int = 0,
    val heartRateRecordings: Int = 0,
    val meditations: Int = 0,
) {
    /** Whether the backup holds nothing at all. */
    val isEmpty: Boolean
        get() = sessions == 0 && rawRecordsWithoutSession == 0 && dailyActivityDays == 0 && dailyHealthDays == 0 &&
            heartRateRecordings == 0 && meditations == 0
}

/** The first entry of a backup: what the file is, who made it, when, and what it holds. */
@Serializable
data class BackupManifest(
    val format: String = FullBackup.FORMAT_ID,
    val version: Int = FullBackup.CURRENT_VERSION,
    val creator: String,
    val creatorVersion: String,
    val exportedAtEpochSecond: Long,
    val contents: BackupContents,
)

/** A live heart-rate recording in a backup. */
@Serializable
data class BackupHeartRateRecording(
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val samples: List<BackupHeartRateSample>,
)

@Serializable
data class BackupHeartRateSample(val atEpochMillis: Long, val bpm: Int) {
    constructor(sample: HeartRateSample) : this(sample.atEpochMillis, sample.bpm)

    fun toSample() = HeartRateSample(atEpochMillis, bpm)
}

/** A meditation sit in a backup, with the heart rate recorded during it. */
@Serializable
data class BackupMeditation(val session: MeditationSession, val heartRate: List<BackupHeartRateSample> = emptyList())

/**
 * Where a restored backup goes. Restoring never replaces or removes what is on the phone: what
 * is already there stays as it is, with the user's edits, and only what is missing is added.
 */
interface BackupSink {
    /** Adds [archive]'s session unless one with its id is on the phone, and its raw records either way; true when the session was new. */
    suspend fun session(archive: SessionArchive): Boolean

    /** Adds the raw records not on the phone yet; returns how many were new. */
    suspend fun rawRecordsWithoutSession(records: List<RawWatchRecord>): Int

    /** Adds the day's activity unless the phone holds that day; true when it was new. */
    suspend fun dailyActivity(day: DailyActivity): Boolean

    /** Adds the day's health readings, filling in what the phone lacks for the day; true when anything was added. */
    suspend fun dailyHealth(day: DailyHealth): Boolean

    /** Adds the recording unless one that started at the same moment is on the phone; true when it was new. */
    suspend fun heartRateRecording(recording: BackupHeartRateRecording): Boolean

    /** Adds the sit unless one with its id is on the phone; true when it was new. */
    suspend fun meditation(meditation: BackupMeditation): Boolean
}

/** What restoring a backup brought onto the phone. */
data class RestoreSummary(
    val sessionsAdded: List<String> = emptyList(),
    /** Sessions in the backup that were on the phone already. */
    val sessionsExisting: List<String> = emptyList(),
    val rawRecordsAdded: Int = 0,
    /** Days whose daily activity or health readings were added, wholly or in part. */
    val daysAdded: Int = 0,
    val heartRateRecordingsAdded: Int = 0,
    val meditationsAdded: Int = 0,
    val meditationsExisting: Int = 0,
)

/** The file is not a backup this app can read. */
class NotABackupException(message: String) : IOException(message)
