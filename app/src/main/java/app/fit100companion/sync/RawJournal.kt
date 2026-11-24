package app.fit100companion.sync

import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.sync.RawRecordReport
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The raw journal: every record the watch hands over, appended to one file per month in [dir]
 * (`2026-11.txt`) in the raw-records export format ([RawRecordReport]), and forced to storage
 * before the sync may close the record. It is the second copy on the phone, independent of the
 * database: the database is the index and the decoded view, the journal the watch's own bytes.
 *
 * Nothing in the app ever deletes or rewrites a journal file, and each file reads back like any
 * raw-records export, so "Restore" rebuilds the archive from it (see
 * [app.fit100companion.importer.FileImport]). A record already appended by this process is not
 * appended again (a workout's record comes once more when its track joins it); one that arrives
 * again in a later sync is, which a restore takes in its stride, since it keeps each record once.
 */
class RawJournal(private val dir: File, private val zone: () -> ZoneId) {
    /** Records appended by this process, newest last, so a record handed out twice is written once. */
    private val recent = LinkedHashSet<String>()

    /** Appends [records] and forces them to storage; throws when they could not be written. */
    @Synchronized
    fun append(records: List<StoredRawRecord>) {
        val fresh = records.filter { it.record.sha256 !in recent }.distinctBy { it.record.sha256 }
        if (fresh.isEmpty()) return
        if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("cannot create the journal folder $dir")
        val zone = zone()
        fresh.groupBy { MONTH.format(Instant.ofEpochMilli(it.record.receivedAtEpochMillis).atZone(zone)) }.forEach { (month, group) ->
            val file = File(dir, "$month.txt")
            val text = buildString {
                if (file.length() == 0L) {
                    append(RawRecordReport.TITLE).append('\n')
                    append("Journal of $month: every record the watch handed over, appended before its close").append('\n')
                    append(RawRecordReport.LEGEND).append('\n').append('\n')
                }
                group.forEach { append(RawRecordReport.line(it, zone)).append('\n') }
            }
            FileOutputStream(file, true).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        }
        fresh.forEach { recent += it.record.sha256 }
        while (recent.size > REMEMBERED) recent.remove(recent.first())
    }

    /** The journal's files, oldest month first. */
    fun files(): List<File> = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().sortedBy { it.name }

    private companion object {
        val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")
        const val REMEMBERED = 512
    }
}
