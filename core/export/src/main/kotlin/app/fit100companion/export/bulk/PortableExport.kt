package app.fit100companion.export.bulk

import app.fit100companion.export.ExportFormat
import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.ExportSource
import app.fit100companion.export.SessionExporter
import app.fit100companion.export.SessionNaming
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SessionOverview
import kotlinx.coroutines.ensureActive
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/** What the user picked for a portable export: the days, both ends included, and whether daily data comes along. */
data class ExportSelection(
    val from: LocalDate,
    val to: LocalDate,
    /** Daily data as CSV; off by default, so an export holds the trainings only. */
    val includeDaily: Boolean = false,
) {
    init {
        require(!to.isBefore(from)) { "the range ends before it starts: $from to $to" }
    }

    operator fun contains(day: LocalDate): Boolean = !day.isBefore(from) && !day.isAfter(to)
}

/** Everything on the phone a portable export can hold, as listed before choosing the days. */
data class ExportInventory(
    /** Workouts from the watch and sessions imported from files. */
    val trainings: List<SessionOverview>,
    val meditations: List<MeditationSession>,
    val dailyActivity: List<DailyActivity>,
    val dailyHealth: List<DailyHealth>,
) {
    /** From the first to the last day anything is on the phone, or null when nothing is. */
    val span: ClosedRange<LocalDate>?
        get() {
            val days = trainings.map { it.startLocal.toLocalDate() } +
                meditations.map { it.startLocal.toLocalDate() } +
                dailyActivity.map { LocalDate.parse(it.date) } +
                dailyHealth.map { LocalDate.parse(it.date) }
            val first = days.minOrNull() ?: return null
            return first..days.max()
        }

    /** The default selection: every day anything is on the phone, trainings only; null when nothing is. */
    fun defaultSelection(): ExportSelection? = span?.let { ExportSelection(it.start, it.endInclusive) }

    /** What an export of [selection] holds, file by file. */
    fun plan(selection: ExportSelection): PortableExportPlan {
        val trainings = trainings.filter { it.startLocal.toLocalDate() in selection }.sortedBy { it.startEpochSecond }
        val meditations = meditations.filter { it.startLocal.toLocalDate() in selection }.sortedBy { it.startEpochMillis }
        val activity = if (selection.includeDaily) dailyActivity.filter { LocalDate.parse(it.date) in selection }.sortedBy { it.date } else emptyList()
        val health = if (selection.includeDaily) dailyHealth.filter { LocalDate.parse(it.date) in selection }.sortedBy { it.date } else emptyList()
        return PortableExportPlan(selection, trainings, meditations, activity, health)
    }
}

/** A portable export of one selection: which trainings, sits and days it holds, and its files. */
data class PortableExportPlan(
    val selection: ExportSelection,
    /** Oldest first. */
    val trainings: List<SessionOverview>,
    /** Oldest first. */
    val meditations: List<MeditationSession>,
    /** Empty unless daily data is included. */
    val dailyActivity: List<DailyActivity>,
    val dailyHealth: List<DailyHealth>,
) {
    /** Days with any daily data in the export. */
    val days: Int get() = (dailyActivity.map { it.date } + dailyHealth.map { it.date }).toSet().size

    /** Each training's FIT file, named after its start and sport, never two alike. */
    val trainingFiles: List<Pair<SessionOverview, String>> by lazy {
        val taken = mutableSetOf<String>()
        trainings.map { session ->
            val base = SessionNaming.fileName(session.startLocal, session.sportKind, ExportFormat.FIT).removeSuffix(".fit")
            var name = "$base.fit"
            var n = 2
            while (!taken.add(name)) name = "$base-${n++}.fit"
            session to "${PortableExport.TRAININGS}$name"
        }
    }

    /** The daily-data tables that have rows, in the order they are written. */
    val dailyTables: List<CsvTable> by lazy {
        if (!selection.includeDaily) emptyList() else DailyCsv.tables(dailyActivity, dailyHealth).filter { it.rows.isNotEmpty() }
    }

    /** The meditation tables: the sits, and their heart rate when any sit has one. */
    val meditationFiles: List<String>
        get() = listOfNotNull(
            MeditationCsv.SITS.takeIf { meditations.isNotEmpty() },
            MeditationCsv.HEART_RATE.takeIf { meditations.any { it.heartRate != null } },
        )

    /** Every file of the export, the README first. */
    val files: List<String>
        get() = listOf(PortableExport.README) + trainingFiles.map { it.second } + meditationFiles + dailyTables.map { it.path }

    /** Whether there is anything to export besides the README. */
    val isEmpty: Boolean get() = trainings.isEmpty() && meditations.isEmpty() && days == 0
}

/**
 * The portable export: a ZIP for other apps, with one FIT file per training (every stream FIT
 * can carry), the meditation sits and, when chosen, the daily data as plain CSV tables, and a
 * README that says what is inside. Unlike the full backup, it is meant to be read elsewhere,
 * not to be brought back into this app.
 */
object PortableExport {
    const val README = "README.txt"
    const val TRAININGS = "trainings/"
    const val MEDITATION = "meditation/"
    const val DAILY = "tagesdaten/"
    const val MIME_TYPE = "application/zip"

    private val fileDate = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /** The ZIP's name, after the days it covers. */
    fun fileName(selection: ExportSelection): String =
        "fit100-companion-export-${fileDate.format(selection.from)}-to-${fileDate.format(selection.to)}.zip"

    /**
     * Writes [plan] to [out], reading each training from [source] as it goes, and returns what was
     * written; [onProgress] hears how many files are done. [out] is left open.
     */
    suspend fun write(
        plan: PortableExportPlan,
        source: ExportSource,
        out: OutputStream,
        metadata: ExportMetadata = ExportMetadata(),
        clock: Clock = Clock.systemDefaultZone(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): PortableExportResult {
        val exporter = SessionExporter(metadata, clock)
        val total = plan.files.size
        var done = 0
        val zip = ZipOutputStream(object : java.io.FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() = flush()
        })
        fun entry(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
            onProgress(++done, total)
        }
        var trainings = 0
        for ((overview, name) in plan.trainingFiles) {
            coroutineContext.ensureActive()
            val session = source.session(overview.id)
            if (session == null) {
                // Deleted since the export was planned.
                onProgress(++done, total)
                continue
            }
            entry(name, exporter.export(session, ExportFormat.FIT).bytes)
            trainings++
        }
        val meditationFiles = plan.meditationFiles
        if (MeditationCsv.SITS in meditationFiles) entry(MeditationCsv.SITS, MeditationCsv.sits(plan.meditations).bytes())
        if (MeditationCsv.HEART_RATE in meditationFiles) {
            val readings = plan.meditations.filter { it.heartRate != null }.map { it to source.meditationHeartRate(it.id) }
            entry(MeditationCsv.HEART_RATE, MeditationCsv.heartRate(readings).bytes())
        }
        plan.dailyTables.forEach { entry(it.path, it.bytes()) }
        val result = PortableExportResult(
            trainings = trainings,
            meditations = plan.meditations.size,
            days = plan.days,
            files = 1 + trainings + meditationFiles.size + plan.dailyTables.size,
        )
        entry(README, Readme.text(plan, result, metadata, ZonedDateTime.now(clock)).toByteArray(Charsets.UTF_8))
        zip.close()
        return result
    }
}

/** What a portable export holds once written. */
data class PortableExportResult(val trainings: Int, val meditations: Int, val days: Int, val files: Int)
