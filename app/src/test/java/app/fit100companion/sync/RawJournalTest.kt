package app.fit100companion.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.sync.RawRecordReport
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The raw journal: one export-format file per month, appended, each record once per process, read back by Restore. */
class RawJournalTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val dir: File = Files.createTempDirectory("journal").toFile()

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun at(month: Int, day: Int) = LocalDateTime.of(2015, month, day, 18, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `records are appended to the file of their month and read back like an export`() {
        val journal = RawJournal(dir) { zone }
        val training = StoredRawRecord(RawWatchRecord(RawRecordKind.ACTIVITY, at(10, 31), SyntheticSync.training.record()), "session-1")
        val steps = StoredRawRecord(RawWatchRecord(RawRecordKind.DAILY, at(11, 1), SyntheticSync.steps.record()), null)

        journal.append(listOf(training))
        journal.append(listOf(training, steps))
        RawJournal(dir) { zone }.append(listOf(steps))

        assertEquals(listOf("2015-10.txt", "2015-11.txt"), journal.files().map { it.name })
        val october = RawRecordReport.read(File(dir, "2015-10.txt").readText())
        assertEquals(listOf("session-1"), october.records.map { it.sessionId }, "a record handed out twice is written once")
        assertContentEquals(SyntheticSync.training.record(), october.records.single().record.bytes)
        val november = File(dir, "2015-11.txt").readText()
        assertTrue(RawRecordReport.mayBeReport(november.toByteArray()), "Restore knows it as an export")
        assertEquals(1, november.lines().count { it.startsWith(RawRecordReport.TITLE) }, "one header, then lines appended")
        assertEquals(2, RawRecordReport.read(november).records.size, "another process appends what it hands out again")
    }
}
