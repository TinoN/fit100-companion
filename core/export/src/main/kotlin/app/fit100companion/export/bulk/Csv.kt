package app.fit100companion.export.bulk

import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * One CSV file of a portable export: UTF-8, comma-separated, the column names on the first line,
 * one record per line ending in CRLF, and a field quoted only when it holds a comma, a quote or
 * a line break (RFC 4180). Numbers use a decimal point and no grouping; an empty field means no
 * value.
 */
data class CsvTable(val path: String, val columns: List<Column>, val rows: List<List<String>>) {
    /** A column and what it holds, for the README. */
    data class Column(val name: String, val meaning: String)

    fun csv(): String = buildString {
        (listOf(columns.map { it.name }) + rows).forEach { row ->
            append(row.joinToString(",") { quote(it) })
            append("\r\n")
        }
    }

    fun bytes(): ByteArray = csv().toByteArray(Charsets.UTF_8)

    private fun quote(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + field.replace("\"", "\"\"") + "\"" else field
}

private fun col(name: String, meaning: String) = CsvTable.Column(name, meaning)

private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val minuteStamp: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)
private val offsetStamp: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx", Locale.ROOT)

private fun Number?.field(): String = this?.toString().orEmpty()

/** The daily data ("Tagesdaten") as one table per kind, a row per day that has it. */
object DailyCsv {
    val STEPS = "${PortableExport.DAILY}steps.csv"
    val STEPS_BY_INTERVAL = "${PortableExport.DAILY}steps_by_interval.csv"
    val HEART_RATE = "${PortableExport.DAILY}heart_rate.csv"
    val SLEEP = "${PortableExport.DAILY}sleep.csv"
    val SPO2 = "${PortableExport.DAILY}spo2.csv"
    val STRESS = "${PortableExport.DAILY}stress.csv"

    private val date = col("date", "the day, yyyy-MM-dd, as the watch counted it")

    fun tables(activity: List<DailyActivity>, health: List<DailyHealth>): List<CsvTable> {
        val days = activity.sortedBy { it.date }
        val readings = health.sortedBy { it.date }
        return listOf(
            CsvTable(
                STEPS,
                listOf(
                    date,
                    col("steps", "steps of the day"),
                    col("active_kcal", "kilocalories burned by movement, as the watch shows them (without the resting share)"),
                    col("distance_m", "distance in metres"),
                    col("active_seconds", "active time in seconds"),
                ),
                days.map { listOf(it.date, it.steps.field(), it.calories.field(), it.distanceMeters.field(), it.activeSeconds.field()) },
            ),
            CsvTable(
                STEPS_BY_INTERVAL,
                listOf(
                    date,
                    col("start_time", "local time the interval starts, HH:mm"),
                    col("interval_minutes", "length of the interval in minutes"),
                    col("steps", "steps in the interval"),
                    col("active_kcal", "kilocalories burned by movement in the interval"),
                    col("distance_m", "distance in metres in the interval"),
                ),
                days.flatMap { day ->
                    day.items.mapIndexed { i, item ->
                        val start = LocalTime.MIDNIGHT.plusMinutes(i.toLong() * day.itemIntervalMinutes)
                        listOf(day.date, clock.format(start), day.itemIntervalMinutes.field(), item.steps.field(), item.calories.field(), item.distanceMeters.field())
                    }
                },
            ),
            CsvTable(
                HEART_RATE,
                listOf(date, col("resting_bpm", "the watch's own resting heart rate in beats per minute; empty when it gave none"), col("min_bpm", "lowest heart rate"), col("max_bpm", "highest heart rate")),
                readings.mapNotNull { day -> day.heartRate?.let { listOf(day.date, it.restingBpm.field(), it.minBpm.field(), it.maxBpm.field()) } },
            ),
            CsvTable(
                SLEEP,
                listOf(
                    col("date", "the morning the night ended on, yyyy-MM-dd"),
                    col("fell_asleep", "local time of falling asleep, yyyy-MM-ddTHH:mm"),
                    col("woke_up", "local time of waking up, yyyy-MM-ddTHH:mm"),
                    col("asleep_minutes", "minutes asleep: deep, light and REM"),
                    col("deep_minutes", "minutes of deep sleep"),
                    col("light_minutes", "minutes of light sleep"),
                    col("rem_minutes", "minutes of REM sleep"),
                    col("awake_minutes", "minutes awake during the night"),
                    col("sleep_score", "the watch's own sleep score, 0 to 100; empty when it gave none"),
                    col("wake_count", "how often the watch counted the user awake"),
                    col("avg_heart_rate_bpm", "the watch's average heart rate asleep"),
                ),
                readings.mapNotNull { day ->
                    day.sleep?.let { sleep ->
                        val morning = LocalDate.parse(day.date)
                        val fellAsleep = morning.minusDays(1).atStartOfDay().plusMinutes(sleep.fallAsleepMinuteOfDay.toLong())
                        val wokeUp = morning.atStartOfDay().plusMinutes(sleep.wakeUpMinuteOfDay.toLong())
                        listOf(
                            day.date,
                            minuteStamp.format(fellAsleep),
                            minuteStamp.format(wokeUp),
                            sleep.asleepMinutes.field(),
                            sleep.deepMinutes.field(),
                            sleep.lightMinutes.field(),
                            sleep.remMinutes.field(),
                            sleep.awakeMinutes.field(),
                            sleep.score.field(),
                            sleep.wakeCount.field(),
                            sleep.averageHeartRate.field(),
                        )
                    }
                },
            ),
            CsvTable(
                SPO2,
                listOf(date, col("latest_percent", "latest blood oxygen reading in percent"), col("min_percent", "lowest reading"), col("max_percent", "highest reading")),
                readings.mapNotNull { day -> day.spo2?.let { listOf(day.date, it.latestPercent.field(), it.minPercent.field(), it.maxPercent.field()) } },
            ),
            CsvTable(
                STRESS,
                listOf(date, col("average", "average stress on the watch's scale of 0 to 100"), col("min", "lowest stress"), col("max", "highest stress")),
                readings.mapNotNull { day -> day.stress?.let { listOf(day.date, it.average.field(), it.min.field(), it.max.field()) } },
            ),
        )
    }
}

/** The meditation sits, and the heart rate recorded during them. */
object MeditationCsv {
    val SITS = "${PortableExport.MEDITATION}meditations.csv"
    val HEART_RATE = "${PortableExport.MEDITATION}heart_rate.csv"

    val sitColumns = listOf(
        col("start", "the start gong, local time with its UTC offset, yyyy-MM-ddTHH:mm:ss+hh:mm"),
        col("end", "the end gong, or when the sit was ended early"),
        col("vipassana_seconds", "seconds of the main sit (Vipassana)"),
        col("metta_seconds", "seconds of Metta after it; 0 without Metta"),
        col("total_seconds", "seconds sat in all, without the settle moment"),
        col("planned_vipassana_seconds", "the main sit as planned"),
        col("planned_metta_seconds", "Metta as planned; empty when the sit was planned without Metta"),
        col("completed", "true when the sit ran to its end gong, false when it was ended early"),
        col("settle_seconds", "the settle moment before the start gong"),
        col("avg_bpm", "average heart rate during the sit, when it was recorded"),
        col("min_bpm", "lowest heart rate during the sit"),
        col("max_bpm", "highest heart rate during the sit"),
        col("title", "the name given to the sit, if any"),
    )

    val heartRateColumns = listOf(
        col("sit_start", "the start of the sit, as in meditations.csv"),
        col("time", "when the reading arrived, local time with its UTC offset"),
        col("bpm", "heart rate in beats per minute"),
    )

    fun sits(meditations: List<MeditationSession>): CsvTable = CsvTable(
        SITS,
        sitColumns,
        meditations.sortedBy { it.startEpochMillis }.map { m ->
            listOf(
                stamp(m.startEpochMillis, m.utcOffsetSeconds),
                stamp(m.endEpochMillis, m.utcOffsetSeconds),
                m.mainSeconds.field(),
                m.mettaSeconds.field(),
                m.durationSeconds.field(),
                m.plannedMainSeconds.field(),
                m.plannedMettaSeconds.field(),
                m.completed.toString(),
                m.settleSeconds.field(),
                m.heartRate?.averageBpm.field(),
                m.heartRate?.minBpm.field(),
                m.heartRate?.maxBpm.field(),
                m.title.orEmpty(),
            )
        },
    )

    fun heartRate(readings: List<Pair<MeditationSession, List<HeartRateSample>>>): CsvTable = CsvTable(
        HEART_RATE,
        heartRateColumns,
        readings.sortedBy { it.first.startEpochMillis }.flatMap { (m, samples) ->
            val start = stamp(m.startEpochMillis, m.utcOffsetSeconds)
            samples.sortedBy { it.atEpochMillis }.map { listOf(start, stamp(it.atEpochMillis, m.utcOffsetSeconds), it.bpm.field()) }
        },
    )

    private fun stamp(epochMillis: Long, offsetSeconds: Int): String =
        offsetStamp.format(OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.ofTotalSeconds(offsetSeconds)).truncatedTo(ChronoUnit.SECONDS))
}
