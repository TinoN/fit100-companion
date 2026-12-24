package app.fit100companion.assist

import app.fit100companion.protocol.assist.EpoContainer
import app.fit100companion.protocol.assist.IcoeAssist
import app.fit100companion.protocol.assist.PglFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * GPS assist data on the phone (`docs/fit100-protocol.md`, section 3.5): the four
 * prediction files downloaded and checked, merged into the watch's `EPO.DAT`, kept with their
 * times, and the record of every push, which says how current the watch's data is and when the
 * user may push again ([AssistPolicy]).
 *
 * The download is an anonymous HTTPS request for public files: nothing about the user, the
 * phone or the watch is sent. The source is a subscriber's path of a commercial service that IDO
 * publishes in its open-source SDK, not an official free source; it may change or stop working.
 * The app does not ship it: the user sets it up ([AssistSourceUrl]).
 */
class AssistData(val store: AssistStore, val source: AssistSource)

/** One file as the server handed it out, with its ETag (the server's MD5 of the file). */
class FetchedFile(val name: String, val bytes: ByteArray, val etag: String?)

/** Where the prediction files come from: [HttpsAssistSource] in the app, a fake in tests. */
fun interface AssistSource {
    /** Downloads [name]; throws [AssistDownloadException] (or an [IOException]) when it cannot. */
    suspend fun fetch(name: String): FetchedFile

    /** Where the files come from, for the update's log; null when not known. */
    val origin: String? get() = null
}

class AssistDownloadException(message: String) : IOException(message)

/**
 * Downloads the files from the address [baseUrl] gives at the time (the user's setting), without
 * cookies, caches or redirects to elsewhere, and with the system's default User-Agent: nothing
 * names the app to the server.
 */
class HttpsAssistSource(private val baseUrl: () -> String?) : AssistSource {
    override val origin: String?
        get() = baseUrl()?.let { runCatching { URL(it).host }.getOrNull() }

    override suspend fun fetch(name: String): FetchedFile = withContext(Dispatchers.IO) {
        val base = baseUrl()?.takeIf { it.isNotEmpty() } ?: throw AssistDownloadException("no download address is set up for GPS assist data")
        val connection = URL(base + name).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw AssistDownloadException("$name: the server answered HTTP $code")
            val bytes = connection.inputStream.use { readAtMost(it, PglFile.MAX_SIZE, name) }
            FetchedFile(name, bytes, connection.getHeaderField("ETag"))
        } finally {
            connection.disconnect()
        }
    }

    private fun readAtMost(input: InputStream, limit: Int, name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
            if (out.size() > limit) throw AssistDownloadException("$name is larger than $limit bytes")
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 20_000
    }
}

/** One checked prediction file, as kept in the record. */
@Serializable
data class AssistFileInfo(val name: String, val bytes: Int, val md5: String, val generatedAtMillis: Long)

/** A merged `EPO.DAT` ready for the watch, and what it was made of. */
class AssistBundle(val container: ByteArray, val files: List<AssistFileInfo>) {
    /** The oldest generation time of its files: what its validity counts from. */
    val generatedAtMillis: Long get() = files.minOf { it.generatedAtMillis }
}

/** Downloads, checks and merges the four prediction files. */
object AssistFetch {
    /**
     * Downloads each of [IcoeAssist.FILES], checks it against the server's MD5 (the ETag) and its
     * `.pgl` header, refuses files that are already expired at [nowMillis], and merges them. Any
     * failure throws [AssistDownloadException] and nothing is kept.
     */
    suspend fun fetch(source: AssistSource, nowMillis: Long, note: (String) -> Unit = {}): AssistBundle {
        val files = IcoeAssist.FILES.map { name ->
            val fetched = source.fetch(name)
            val md5 = digest("MD5", fetched.bytes)
            val etag = fetched.etag?.trim()?.removePrefix("W/")?.trim('"')?.lowercase()
            if (etag == null || !MD5.matches(etag)) throw AssistDownloadException("$name: the server sent no MD5 checksum (ETag ${fetched.etag ?: "missing"})")
            if (etag != md5) throw AssistDownloadException("$name: the download does not match the server's checksum ($md5, expected $etag)")
            val pgl = PglFile(name, fetched.bytes)
            pgl.problem()?.let { throw AssistDownloadException(it) }
            val generated = pgl.generatedAtEpochSeconds!! * 1000
            if (nowMillis - generated >= IcoeAssist.PREDICTION.inWholeMilliseconds) throw AssistDownloadException("$name is already expired (generated ${(nowMillis - generated) / 3_600_000} h ago)")
            note("downloaded $name: ${fetched.bytes.size} bytes, MD5 $md5 matches the server's, generated ${(nowMillis - generated) / 60_000} min ago")
            fetched.bytes to AssistFileInfo(name, fetched.bytes.size, md5, generated)
        }
        val container = EpoContainer.build(files.map { (bytes, info) -> info.name to bytes })
        note("merged ${IcoeAssist.WATCH_FILE_NAME}: ${container.size} bytes, SHA-256 ${digest("SHA-256", container)}")
        return AssistBundle(container, files.map { it.second })
    }

    fun digest(algorithm: String, bytes: ByteArray): String = MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    private val MD5 = Regex("[0-9a-f]{32}")
}

/** The merged file kept on the phone. */
@Serializable
data class CachedAssist(
    val downloadedAtMillis: Long,
    val generatedAtMillis: Long,
    val bytes: Int,
    val sha256: String,
    val files: List<AssistFileInfo>,
)

/** One push the app started, whatever became of it. */
@Serializable
data class AssistAttempt(
    val atMillis: Long,
    /** True when the user started it; false when a sync did. */
    val manual: Boolean,
    /** An [app.fit100companion.protocol.assist.AssistPushOutcome] name, or why it never reached the watch. */
    val outcome: String,
    val piecesSent: Int = 0,
    val piecesTotal: Int = 0,
    val detail: String? = null,
) {
    val succeeded: Boolean get() = outcome == SUCCESS

    companion object {
        const val SUCCESS = "SUCCESS"
        const val STARTED = "STARTED"
        const val STOPPED = "STOPPED"
        const val DOWNLOAD_FAILED = "DOWNLOAD_FAILED"
        const val NOT_CONNECTED = "NOT_CONNECTED"

        /** The watch never answered the connection: out of range, or held by another device. */
        const val UNREACHABLE = "UNREACHABLE"
        const val NOTHING_NEWER = "NOTHING_NEWER"
        const val FAILED = "FAILED"
    }
}

/** The last push the watch confirmed. */
@Serializable
data class AssistSuccess(
    val atMillis: Long,
    /** When the pushed files were generated: what the watch's data is valid from. */
    val generatedAtMillis: Long,
    /** The GPS state `02 A5` reported before that push; null when it went unanswered. Kept for the record only. */
    val idleGpsState: Int? = null,
)

/** Everything the app keeps about GPS assist data. */
@Serializable
data class AssistRecord(
    val cached: CachedAssist? = null,
    val lastAttempt: AssistAttempt? = null,
    val lastSuccess: AssistSuccess? = null,
)

/** How current the watch's assist data is, as far as the phone knows. */
enum class AssistStatus {
    /** The app never sent it. */
    NEVER,
    CURRENT,

    /** Less than [AssistPolicy.REFRESH_BEFORE] of validity left: due. */
    EXPIRING,
    EXPIRED,
}

/**
 * When assist data may be pushed: by the user's "update now", and after a complete sync when the
 * data was never sent or the last push is a day old, so the next workout is covered (the data is
 * valid for three days from its generation). The status says how current the watch's data is; once
 * a push succeeded, the next is possible a day later at the earliest.
 */
object AssistPolicy {
    val REFRESH_BEFORE: Duration = 1.days
    val MIN_GAP: Duration = 1.days

    /** A cached download younger than this is pushed as it is; an older one is downloaded again first. */
    val FRESH_DOWNLOAD: Duration = 6.hours

    fun validUntilMillis(record: AssistRecord): Long? = record.lastSuccess?.let { it.generatedAtMillis + IcoeAssist.PREDICTION.inWholeMilliseconds }

    fun status(record: AssistRecord, nowMillis: Long): AssistStatus {
        val until = validUntilMillis(record) ?: return AssistStatus.NEVER
        return when {
            nowMillis >= until -> AssistStatus.EXPIRED
            nowMillis >= until - REFRESH_BEFORE.inWholeMilliseconds -> AssistStatus.EXPIRING
            else -> AssistStatus.CURRENT
        }
    }

    /** When the user may push again; null when now. */
    fun nextManualMillis(record: AssistRecord, nowMillis: Long): Long? =
        record.lastSuccess?.let { it.atMillis + MIN_GAP.inWholeMilliseconds }?.takeIf { it > nowMillis }

    fun manualReady(record: AssistRecord, nowMillis: Long): Boolean = nextManualMillis(record, nowMillis) == null

    /** A complete sync sends fresh data when this is true: never sent, or the last push at least [MIN_GAP] old. */
    fun refreshDue(record: AssistRecord, nowMillis: Long): Boolean = manualReady(record, nowMillis)

    /** The cached download must be renewed before a push. */
    fun needsDownload(record: AssistRecord, nowMillis: Long): Boolean {
        val cached = record.cached ?: return true
        return nowMillis - cached.generatedAtMillis >= FRESH_DOWNLOAD.inWholeMilliseconds
    }
}

/** Where the record, the merged file and the last push's log are kept. */
interface AssistStore {
    fun load(): AssistRecord
    fun save(record: AssistRecord)
    fun loadFile(): ByteArray?
    fun saveFile(bytes: ByteArray)
    fun saveLog(text: String)
    fun loadLog(): String?

    class InMemory(private var record: AssistRecord = AssistRecord()) : AssistStore {
        private var file: ByteArray? = null
        private var log: String? = null
        override fun load() = record
        override fun save(record: AssistRecord) {
            this.record = record
        }

        override fun loadFile() = file
        override fun saveFile(bytes: ByteArray) {
            file = bytes.copyOf()
        }

        override fun saveLog(text: String) {
            log = text
        }

        override fun loadLog() = log
    }
}

/** [AssistStore] in [dir] of the app's private storage; each file is replaced whole, never half-written. */
class FileAssistStore(private val dir: File) : AssistStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val recordFile get() = File(dir, "assist.json")
    private val dataFile get() = File(dir, IcoeAssist.WATCH_FILE_NAME)
    private val logFile get() = File(dir, "last-push.txt")

    override fun load(): AssistRecord = runCatching { json.decodeFromString(AssistRecord.serializer(), recordFile.readText()) }.getOrNull() ?: AssistRecord()

    override fun save(record: AssistRecord) = replace(recordFile, json.encodeToString(AssistRecord.serializer(), record).toByteArray())

    override fun loadFile(): ByteArray? = dataFile.takeIf { it.isFile }?.readBytes()

    override fun saveFile(bytes: ByteArray) = replace(dataFile, bytes)

    override fun saveLog(text: String) = replace(logFile, text.toByteArray())

    override fun loadLog(): String? = logFile.takeIf { it.isFile }?.readText()

    private fun replace(file: File, bytes: ByteArray) {
        dir.mkdirs()
        val partial = File(file.path + ".partial")
        partial.writeBytes(bytes)
        if (!partial.renameTo(file)) {
            file.writeBytes(bytes)
            partial.delete()
        }
    }
}
