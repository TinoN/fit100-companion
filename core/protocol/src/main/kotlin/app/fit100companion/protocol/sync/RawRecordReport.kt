package app.fit100companion.protocol.sync

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.parse.SyncRecordAssembler
import app.fit100companion.protocol.parse.keptKindOf
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Every raw watch record kept on the phone as one text file, for the user to share when a
 * record needs decoding. One line per record, oldest first:
 * ```
 * type=0x04 seq=3 kind=activity received=2015-11-15T17:20:51+01:00 session=kept-raw len=137 da ad da ad 01 ...
 * ```
 * `type` is the data type the watch put in the answer, `seq` the frame's sequence number (as in
 * the sync log), `session` the session decoded from the record or `kept-raw`, and the hex is
 * the whole record from the magic `da ad da ad` to the last data byte (the frame without its
 * leading 0x33 and its CRC), never shortened.
 *
 * Because nothing is shortened, the file is also a backup of the raw records: [read] gives them
 * back, so they can be restored into the phone's archive, on this phone or another one.
 */
object RawRecordReport {
    /** The first line of every report the app writes, by which [mayBeReport] knows one. */
    const val TITLE = "Fit100 Companion raw watch records"

    private val TIME: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    /** The line under the header that says how to read a record line. */
    const val LEGEND = "Each line: type=<data type> seq=<frame sequence> kind received session=<decoded session or kept-raw> len=<bytes> <every byte as hex, from the magic da ad da ad>"

    fun render(records: List<StoredRawRecord>, zone: ZoneId, header: List<String> = emptyList()): String = buildString {
        header.forEach { append(it).append('\n') }
        append("Records: ${records.size}\n")
        append(LEGEND).append('\n')
        append('\n')
        records.forEach { append(line(it, zone)).append('\n') }
    }

    fun line(stored: StoredRawRecord, zone: ZoneId): String {
        val bytes = stored.record.bytes
        val type = bytes.getOrNull(SyncRecordAssembler.DATA_TYPE_OFFSET)?.let { "0x%02x".format(it.toInt() and 0xFF) } ?: "?"
        val seq = if (bytes.size > SEQUENCE_OFFSET + 1) {
            ((bytes[SEQUENCE_OFFSET].toInt() and 0xFF) or ((bytes[SEQUENCE_OFFSET + 1].toInt() and 0xFF) shl 8)).toString()
        } else {
            "?"
        }
        val received = TIME.format(Instant.ofEpochMilli(stored.record.receivedAtEpochMillis).atZone(zone).withNano(0))
        return "type=$type seq=$seq kind=${stored.record.kind.name.lowercase()} received=$received " +
            "session=${stored.sessionId ?: KEPT_RAW} len=${bytes.size} ${SyncLog.hex(bytes, Int.MAX_VALUE)}"
    }

    /** What [read] found in a report: the records, and the record lines it could not read. */
    class Read(val records: List<StoredRawRecord>, val damagedLines: Int)

    /** Whether [head], the first bytes of a file, is the start of a report: its [TITLE] line. */
    fun mayBeReport(head: ByteArray): Boolean =
        head.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith(TITLE)

    /**
     * Reads the records back from a report [render] wrote: every record line, in the file's order,
     * with the session it names (null for `kept-raw`). A record's kind is read from its bytes as the
     * phone keeps it now ([keptKindOf]), so a day the history test of an earlier version kept as
     * `other` comes back as the day it is; the line's own kind stands only when the bytes name none.
     * A line whose bytes are not whole hex, or not as many as its `len` says, is counted in
     * [Read.damagedLines] and left out; header and legend lines are passed over.
     */
    fun read(text: String): Read {
        val records = mutableListOf<StoredRawRecord>()
        var damaged = 0
        text.lineSequence().map { it.trim() }.filter { it.startsWith("type=") }.forEach { line ->
            val record = readLine(line)
            if (record == null) damaged++ else records += record
        }
        return Read(records, damaged)
    }

    private fun readLine(line: String): StoredRawRecord? {
        val tokens = line.split(' ').filter { it.isNotEmpty() }
        if (tokens.size < FIELDS) return null
        val fields = tokens.take(FIELDS).associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val length = fields["len"]?.toIntOrNull() ?: return null
        val received = try {
            OffsetDateTime.parse(fields["received"] ?: return null, TIME).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            return null
        }
        val hex = tokens.drop(FIELDS)
        if (hex.size != length || hex.any { it.length != 2 }) return null
        val values = hex.map { it.toIntOrNull(16) ?: return null }
        val bytes = ByteArray(length) { values[it].toByte() }
        val kind = keptKindOf(bytes)
            ?: RawRecordKind.entries.firstOrNull { it.name.equals(fields["kind"], ignoreCase = true) }
            ?: RawRecordKind.OTHER
        val session = fields["session"]?.takeIf { it.isNotEmpty() && it != KEPT_RAW }
        return StoredRawRecord(RawWatchRecord(kind, received, bytes), session)
    }

    /** What a line names a record no session was decoded from. */
    private const val KEPT_RAW = "kept-raw"

    /** The named fields before a line's bytes: type, seq, kind, received, session, len. */
    private const val FIELDS = 6

    /** Record offset of the frame's sequence number. */
    private const val SEQUENCE_OFFSET = 9
}
