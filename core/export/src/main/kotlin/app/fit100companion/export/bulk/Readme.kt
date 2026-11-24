package app.fit100companion.export.bulk

import app.fit100companion.export.ExportMetadata
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The README at the root of a portable export: what is inside, when and by what it was made, and how the tables read. */
internal object Readme {
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx", Locale.ROOT)

    fun text(plan: PortableExportPlan, result: PortableExportResult, metadata: ExportMetadata, now: ZonedDateTime): String = buildString {
        val selection = plan.selection
        line("${metadata.creatorName} export")
        line("=".repeat(metadata.creatorName.length + 7))
        line()
        line("Exported:   ${stamp.format(now)}")
        line("App:        ${metadata.creatorName} ${metadata.appVersion}")
        line("Days:       ${selection.from} to ${selection.to}")
        line("Trainings:  ${result.trainings}")
        line("Meditation: ${result.meditations} sits")
        line("Daily data: " + if (selection.includeDaily) "${result.days} days" else "not included")
        line("Files:      ${result.files}, this README included")
        line()
        line("Everything was made on the phone, from the data the app keeps there. Nothing was sent anywhere.")
        line("This export is meant for other apps and for reading. To move all of the app's data to another")
        line("phone, use the app's full backup instead, which the app reads back without loss.")
        line()
        line("Folders")
        line("-------")
        line()
        line("${PortableExport.TRAININGS}")
        line("  One FIT activity file per training, from the watch or imported, named after its start")
        line("  (local time) and sport: session, laps, a record every few seconds with heart rate,")
        line("  cadence, speed, distance and position, and the time in each heart-rate zone. FIT opens in")
        line("  most training apps and tools.")
        line()
        if (plan.meditationFiles.isNotEmpty()) {
            line("${PortableExport.MEDITATION}")
            line("  The meditation sits timed with the app, as CSV tables (see below).")
            line()
        }
        if (selection.includeDaily) {
            line("${PortableExport.DAILY}")
            line("  The daily data (\"Tagesdaten\") as CSV tables, one row per day that has the value (see below).")
            line()
        }
        val tables = plan.meditationFiles.map { path ->
            if (path == MeditationCsv.SITS) path to MeditationCsv.sitColumns else path to MeditationCsv.heartRateColumns
        } + plan.dailyTables.map { it.path to it.columns }
        if (tables.isNotEmpty()) {
            line("Tables")
            line("------")
            line()
            line("UTF-8 text, comma-separated, the column names on the first line. Numbers use a decimal")
            line("point. A quoted field may hold commas. An empty field means no value.")
            line()
            tables.forEach { (path, columns) ->
                line(path)
                val width = columns.maxOf { it.name.length }
                columns.forEach { line("  ${it.name.padEnd(width)}  ${it.meaning}") }
                line()
            }
        }
    }

    private fun StringBuilder.line(text: String = "") {
        append(text)
        append("\r\n")
    }
}
