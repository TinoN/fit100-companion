package app.fit100companion.export

import app.fit100companion.data.TrainingData
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SessionOverview
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Why a session cannot be written in the format asked for. */
enum class NotExportable {
    /** A meditation sit is no workout: no format holds it. */
    MEDITATION,

    /** GPX is a route, and this session has none. */
    NO_ROUTE,

    /** It was deleted since it was picked. */
    GONE,
}

class Unavailable(val session: SessionOverview, val reason: NotExportable)

/** The files of several sessions, and the sessions that have none. */
class BatchExportResult(val files: List<File>, val unavailable: List<Unavailable>)

/**
 * Writes several sessions as one file each, in one format, the same files the single export
 * makes. It only makes files; handing them on is the caller's step, all at once or one by one.
 */
class BatchExport(
    private val data: TrainingData,
    private val exporter: SessionExporter,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Writes [sessions] as [format] into [dir], which must be empty. Each file is written as soon
     * as it is made, so memory holds one at a time. [onProgress] hears the sessions done.
     */
    suspend fun export(
        sessions: List<SessionOverview>,
        format: ExportFormat,
        dir: File,
        onProgress: (done: Int) -> Unit = {},
    ): BatchExportResult = withContext(dispatcher) {
        val files = mutableListOf<File>()
        val unavailable = mutableListOf<Unavailable>()
        val names = mutableSetOf<String>()
        sessions.forEachIndexed { index, overview ->
            ensureActive()
            val meditation = MeditationSession.isMeditationId(overview.id)
            val session = if (meditation) null else data.session(overview.id)
            when {
                meditation -> unavailable += Unavailable(overview, NotExportable.MEDITATION)
                session == null -> unavailable += Unavailable(overview, NotExportable.GONE)
                format !in exporter.availableFormats(session) -> unavailable += Unavailable(overview, NotExportable.NO_ROUTE)
                else -> {
                    val raw = if (format == ExportFormat.JSON_ARCHIVE) data.rawRecords(overview.id) else emptyList()
                    val exported = exporter.export(session.copy(title = overview.title), format, raw)
                    files += File(dir, unique(exported.fileName, names)).apply { writeBytes(exported.bytes) }
                }
            }
            onProgress(index + 1)
        }
        BatchExportResult(files, unavailable)
    }

    /** [name], or with "-2", "-3"... before its extension when [taken] has it already; adds it there. */
    private fun unique(name: String, taken: MutableSet<String>): String {
        var candidate = name
        var number = 1
        while (!taken.add(candidate)) {
            number++
            candidate = "${name.substringBeforeLast('.')}-$number.${name.substringAfterLast('.')}"
        }
        return candidate
    }
}
