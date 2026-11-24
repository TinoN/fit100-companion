package app.fit100companion.export.bulk

import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.ExportSource
import app.fit100companion.export.fit.GarminFitReader
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.DailyHeartRate
import app.fit100companion.model.DailySpo2
import app.fit100companion.model.DailyStress
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationHeartRate
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.MinuteActivity
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SleepSummary
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.toOverview
import com.garmin.fit.Sport
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortableExportTest {
    // 2015-11-14 07:30 in UTC+1, see SampleSessions.
    private val run = SampleSessions.outdoorRun()

    // The same run a day and two weeks later, so the trainings fall on different days.
    private val nextDay = run.copy(id = TrainingSession.idFor(run.startEpochSecond + 86_400), startEpochSecond = run.startEpochSecond + 86_400)
    private val later = SampleSessions.yoga().copy(id = TrainingSession.idFor(run.startEpochSecond + 14 * 86_400), startEpochSecond = run.startEpochSecond + 14 * 86_400)

    private val sit = MeditationSession(
        id = MeditationSession.idFor(1_447_482_600_000 + 86_400_000),
        startEpochMillis = 1_447_482_600_000 + 86_400_000,
        utcOffsetSeconds = 3_600,
        endEpochMillis = 1_447_482_600_000 + 86_400_000 + 55 * 60_000L,
        settleSeconds = 8,
        plannedMainSeconds = 2_700,
        plannedMettaSeconds = 600,
        mainSeconds = 2_700,
        mettaSeconds = 600,
        completed = true,
        title = "Sit, with \"metta\"",
        heartRate = MeditationHeartRate(averageBpm = 61, minBpm = 58, maxBpm = 66, sampleCount = 2),
    )
    private val plainSit = sit.copy(
        id = MeditationSession.idFor(sit.startEpochMillis + 86_400_000),
        startEpochMillis = sit.startEpochMillis + 86_400_000,
        endEpochMillis = sit.startEpochMillis + 86_400_000 + 600_000,
        plannedMainSeconds = 1_200,
        plannedMettaSeconds = null,
        mainSeconds = 600,
        mettaSeconds = 0,
        completed = false,
        title = null,
        heartRate = null,
    )
    private val day14 = DailyActivity("2015-11-14", 8_412, 380, 6_100, 3_900, 720, listOf(MinuteActivity(5_000, 200, 3_500), MinuteActivity(3_412, 180, 2_600)))
    private val day20 = DailyActivity("2015-11-20", 1_000, 40, 700, 600, 1_440)
    private val health14 = DailyHealth("2015-11-14", sleep = SleepSummary(1_380, 420, 90, 240, 80, 20, score = 79, wakeCount = 3, averageHeartRate = 51), heartRate = DailyHeartRate(52, 48, 151))
    private val health16 = DailyHealth("2015-11-16", spo2 = DailySpo2(97, 94, 99), stress = DailyStress(31, 5, 80))

    private val inventory = ExportInventory(
        trainings = listOf(later, nextDay, run).map { it.toOverview() },
        meditations = listOf(plainSit, sit),
        dailyActivity = listOf(day14, day20),
        dailyHealth = listOf(health14, health16),
    )

    private val source = object : ExportSource {
        val sessions = listOf(run, nextDay, later).associateBy { it.id }

        override suspend fun sessions(): List<SessionOverview> = inventory.trainings

        override suspend fun session(id: String): TrainingSession? = sessions[id]

        override suspend fun rawRecords(sessionId: String): List<RawWatchRecord> = emptyList()

        override suspend fun rawRecordsWithoutSession(): List<RawWatchRecord> = emptyList()

        override suspend fun dailyActivity(from: LocalDate, to: LocalDate) = inventory.dailyActivity

        override suspend fun dailyHealth(from: LocalDate, to: LocalDate) = inventory.dailyHealth

        override suspend fun meditations(): List<MeditationSession> = inventory.meditations

        override suspend fun meditationHeartRate(id: String): List<HeartRateSample> =
            if (id == sit.id) listOf(HeartRateSample(sit.startEpochMillis + 5_000, 66), HeartRateSample(sit.startEpochMillis + 65_000, 58)) else emptyList()

        override suspend fun heartRateRecordings(): List<HeartRateRecording> = emptyList()

        override suspend fun heartRateSamples(recordingId: Long): List<HeartRateSample> = emptyList()
    }

    private val clock = Clock.fixed(Instant.parse("2015-11-21T09:30:00Z"), ZoneOffset.ofHours(1))

    @Test
    fun `by default every day anything is on the phone is chosen, trainings only`() {
        val selection = inventory.defaultSelection()!!
        assertEquals(ExportSelection(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 28), includeDaily = false), selection)
        val plan = inventory.plan(selection)
        assertEquals(3, plan.trainings.size)
        assertEquals(2, plan.meditations.size)
        assertEquals(0, plan.days)
        assertEquals(
            listOf(
                "README.txt",
                "trainings/fit100-2015-11-14-0730-outdoor-running.fit",
                "trainings/fit100-2015-11-15-0730-outdoor-running.fit",
                "trainings/fit100-2015-11-28-0730-yoga.fit",
                "meditation/meditations.csv",
                "meditation/heart_rate.csv",
            ),
            plan.files,
        )
    }

    @Test
    fun `the count follows the days and the daily-data choice`() {
        val days = ExportSelection(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 16))
        val trainingsOnly = inventory.plan(days)
        assertEquals(2, trainingsOnly.trainings.size)
        assertEquals(2, trainingsOnly.meditations.size)
        assertEquals(0, trainingsOnly.days)
        assertEquals(1 + 2 + 2, trainingsOnly.files.size)

        val withDaily = inventory.plan(days.copy(includeDaily = true))
        assertEquals(2, withDaily.days, "the 14th and the 16th; the 20th lies outside")
        assertEquals(
            listOf("tagesdaten/steps.csv", "tagesdaten/steps_by_interval.csv", "tagesdaten/heart_rate.csv", "tagesdaten/sleep.csv", "tagesdaten/spo2.csv", "tagesdaten/stress.csv"),
            withDaily.dailyTables.map { it.path },
        )
        assertEquals(trainingsOnly.files.size + 6, withDaily.files.size)

        val oneDay = inventory.plan(ExportSelection(LocalDate.of(2015, 11, 20), LocalDate.of(2015, 11, 20), includeDaily = true))
        assertEquals(0, oneDay.trainings.size)
        assertEquals(1, oneDay.days)
        assertEquals(listOf("README.txt", "tagesdaten/steps.csv"), oneDay.files, "only tables with rows are written")
    }

    @Test
    fun `both ends of the range are included`() {
        val plan = inventory.plan(ExportSelection(LocalDate.of(2015, 11, 15), LocalDate.of(2015, 11, 28)))
        assertEquals(listOf(nextDay.id, later.id), plan.trainings.map { it.id })
        assertTrue(inventory.plan(ExportSelection(LocalDate.of(2015, 11, 29), LocalDate.of(2015, 12, 31))).isEmpty)
        assertFailsWith<IllegalArgumentException> { ExportSelection(LocalDate.of(2015, 11, 2), LocalDate.of(2015, 11, 1)) }
    }

    @Test
    fun `nothing on the phone gives no default range`() {
        assertNull(ExportInventory(emptyList(), emptyList(), emptyList(), emptyList()).defaultSelection())
    }

    @Test
    fun `two trainings in the same minute and sport get their own files`() {
        val twin = run.copy(id = "import-${run.startEpochSecond + 20}", startEpochSecond = run.startEpochSecond + 20)
        val plan = ExportInventory(listOf(run, twin).map { it.toOverview() }, emptyList(), emptyList(), emptyList())
            .plan(ExportSelection(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 14)))
        assertEquals(
            listOf("trainings/fit100-2015-11-14-0730-outdoor-running.fit", "trainings/fit100-2015-11-14-0730-outdoor-running-2.fit"),
            plan.trainingFiles.map { it.second },
        )
    }

    @Test
    fun `the ZIP holds a FIT file per training, the tables and a README`() = runTest {
        val plan = inventory.plan(inventory.defaultSelection()!!.copy(includeDaily = true))
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        val result = PortableExport.write(plan, source, out, ExportMetadata(appVersion = "1.2.3"), clock) { done, _ -> progress += done }
        val zip = unzip(out.toByteArray())

        assertEquals(plan.files.toSet(), zip.keys)
        assertEquals(PortableExportResult(trainings = 3, meditations = 2, days = 3, files = plan.files.size), result)
        assertEquals((1..plan.files.size).toList(), progress)

        val fit = GarminFitReader(zip.getValue("trainings/fit100-2015-11-14-0730-outdoor-running.fit"))
        assertTrue(fit.isIntact())
        assertEquals(Sport.RUNNING, fit.sessions.single().sport)
        assertEquals(1530f, fit.sessions.single().totalTimerTime)
        assertTrue(fit.records.any { it.heartRate != null })

        val readme = zip.getValue("README.txt").decodeToString()
        assertTrue("Exported:   2015-11-21 10:30 +01:00" in readme, readme)
        assertTrue("App:        Fit100 Companion 1.2.3" in readme)
        assertTrue("Days:       2015-11-14 to 2015-11-28" in readme)
        assertTrue("Trainings:  3" in readme)
        assertTrue("Daily data: 3 days" in readme)
        assertTrue("Files:      ${plan.files.size}, this README included" in readme)
        assertTrue("tagesdaten/sleep.csv" in readme && "fell_asleep" in readme, "every table's columns are explained")
    }

    @Test
    fun `daily tables hold a row per day with clean columns`() = runTest {
        val zip = write(ExportSelection(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 20), includeDaily = true))
        assertEquals(
            listOf("date,steps,active_kcal,distance_m,active_seconds", "2015-11-14,8412,380,6100,3900", "2015-11-20,1000,40,700,600"),
            zip.lines("tagesdaten/steps.csv"),
        )
        assertEquals(
            listOf(
                "date,start_time,interval_minutes,steps,active_kcal,distance_m",
                "2015-11-14,00:00,720,5000,200,3500",
                "2015-11-14,12:00,720,3412,180,2600",
            ),
            zip.lines("tagesdaten/steps_by_interval.csv"),
        )
        assertEquals(listOf("date,resting_bpm,min_bpm,max_bpm", "2015-11-14,52,48,151"), zip.lines("tagesdaten/heart_rate.csv"))
        assertEquals(
            listOf(
                "date,fell_asleep,woke_up,asleep_minutes,deep_minutes,light_minutes,rem_minutes,awake_minutes,sleep_score,wake_count,avg_heart_rate_bpm",
                "2015-11-14,2015-11-13T23:00,2015-11-14T07:00,410,90,240,80,20,79,3,51",
            ),
            zip.lines("tagesdaten/sleep.csv"),
        )
        assertEquals(listOf("date,latest_percent,min_percent,max_percent", "2015-11-16,97,94,99"), zip.lines("tagesdaten/spo2.csv"))
        assertEquals(listOf("date,average,min,max", "2015-11-16,31,5,80"), zip.lines("tagesdaten/stress.csv"))
    }

    @Test
    fun `meditation tables hold each sit with its split and its heart rate`() = runTest {
        val zip = write(ExportSelection(LocalDate.of(2015, 11, 15), LocalDate.of(2015, 11, 16)))
        assertEquals(
            listOf(
                "start,end,vipassana_seconds,metta_seconds,total_seconds,planned_vipassana_seconds,planned_metta_seconds,completed,settle_seconds,avg_bpm,min_bpm,max_bpm,title",
                "2015-11-15T07:30:00+01:00,2015-11-15T08:25:00+01:00,2700,600,3300,2700,600,true,8,61,58,66,\"Sit, with \"\"metta\"\"\"",
                "2015-11-16T07:30:00+01:00,2015-11-16T07:40:00+01:00,600,0,600,1200,,false,8,,,,",
            ),
            zip.lines("meditation/meditations.csv"),
        )
        assertEquals(
            listOf(
                "sit_start,time,bpm",
                "2015-11-15T07:30:00+01:00,2015-11-15T07:30:05+01:00,66",
                "2015-11-15T07:30:00+01:00,2015-11-15T07:31:05+01:00,58",
            ),
            zip.lines("meditation/heart_rate.csv"),
        )
    }

    @Test
    fun `the file name names the days`() {
        assertEquals(
            "fit100-companion-export-2015-11-14-to-2015-11-28.zip",
            PortableExport.fileName(ExportSelection(LocalDate.of(2015, 11, 14), LocalDate.of(2015, 11, 28))),
        )
    }

    private suspend fun write(selection: ExportSelection): Map<String, ByteArray> {
        val out = ByteArrayOutputStream()
        PortableExport.write(inventory.plan(selection), source, out, ExportMetadata(), clock)
        return unzip(out.toByteArray())
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes())
            }
        }
    }

    private fun Map<String, ByteArray>.lines(path: String): List<String> {
        val text = getValue(path).decodeToString()
        assertTrue(text.endsWith("\r\n"), "every record ends in CRLF")
        return text.removeSuffix("\r\n").split("\r\n")
    }
}
