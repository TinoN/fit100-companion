package app.fit100companion.protocol.assist

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * GPS assist data for the Fit100 M (`fit100-companion-agps/report.md`, sections 2 and 7).
 *
 * The watch reports IDO's GNSS platform 3 ("ICOE"), and for that platform IDO's own SDK feeds it
 * four 3-day orbit prediction files (`.pgl`, one per constellation) from Rx Networks' StarCourse
 * service, merged into one `EPO.DAT` with [EpoContainer]. The files are opaque to the phone: it
 * checks their header and checksum, never their content, and hands them over unchanged.
 */
object IcoeAssist {
    /**
     * Deliberately empty: this project never ships the download path. The app reads it at run
     * time from IDO's open-source SDK (`epo_enum.dart`) or the user enters it, and keeps it in
     * its settings. It is a subscriber's path of a commercial service, not an official free source.
     */
    const val BASE_URL = ""

    /**
     * The four prediction files, in the order IDO's own merge wrote them in the reference run (the
     * watch finds each by its name in the index, since IDO's order follows the directory listing).
     */
    val FILES: List<String> = listOf("f1e1J3.pgl", "f1e1G3.pgl", "f1e1E3.pgl", "f1e1C3.pgl")

    /** The name the watch expects the merged file under (Hub `txe.java:1863`, IDO `base_file.dart:460`). */
    const val WATCH_FILE_NAME = "EPO.DAT"

    /** How far a set of files predicts, from its generation time: the "3" in the file names (**Derived**). */
    val PREDICTION: Duration = 3.days
}

/**
 * One downloaded `.pgl` prediction file. Its header starts `01 00`, then the time it was generated
 * as big-endian Unix seconds (bytes 2..5); the rest is opaque.
 */
class PglFile(val name: String, val bytes: ByteArray) {
    /** The generation time in Unix seconds, or null when the header is not a `.pgl` header. */
    val generatedAtEpochSeconds: Long?
        get() {
            if (bytes.size < MIN_SIZE || bytes[0].toInt() != 1 || bytes[1].toInt() != 0) return null
            val seconds = (0..3).fold(0L) { acc, i -> (acc shl 8) or (bytes[2 + i].toLong() and 0xFF) }
            return seconds.takeIf { it in PLAUSIBLE_SECONDS }
        }

    /** Why this file must not be used, or null when its size and header are sound. */
    fun problem(): String? = when {
        bytes.size < MIN_SIZE -> "$name has only ${bytes.size} bytes"
        bytes.size > MAX_SIZE -> "$name has ${bytes.size} bytes, more than $MAX_SIZE"
        generatedAtEpochSeconds == null -> "$name does not start with a .pgl header"
        else -> null
    }

    companion object {
        /** The smallest file seen was 3903 bytes (QZSS); a header alone is 64. */
        const val MIN_SIZE = 64

        /** Far above the largest seen (about 29 KB), well below anything the watch could hold. */
        const val MAX_SIZE = 256 * 1024

        /** 2020-01-01 to 2100-01-01: anything else is not a generation time. */
        private val PLAUSIBLE_SECONDS = 1_577_836_800L..4_102_444_800L
    }
}

/**
 * IDO's `EPO.DAT` container, as its native `mkEpoFile(dir, out, count)` writes it
 * (`libprotocol_c.so` `mkGpsFile::makeFile` `0x384a7c`, `addResItem` `0x383eb0`; byte-identical to
 * IDO's own output on the same four files apart from the bytes after each name's terminating zero,
 * which IDO leaves uninitialised and this writes as zeros):
 *
 * ```
 * 0      1  0x10
 * 1      1  number of files n
 * 2      4  total size of the container, little-endian
 * 6   38*n  index, one entry per file:
 *              30  file name, zero-terminated and zero-padded
 *               4  offset of the file's bytes in the container, little-endian
 *               4  size of the file, little-endian
 * ...       the files' bytes, unchanged, one after the other in index order
 * ```
 */
object EpoContainer {
    const val MARKER = 0x10
    const val HEADER_SIZE = 6
    const val ENTRY_SIZE = 38
    const val NAME_SIZE = 30

    /** One file of a container. */
    class Entry(val name: String, val offset: Int, val size: Int)

    /** Builds the container of [files] (name to bytes), in the given order. */
    fun build(files: List<Pair<String, ByteArray>>): ByteArray {
        require(files.isNotEmpty()) { "an EPO.DAT holds at least one file" }
        require(files.size <= 0xFF) { "an EPO.DAT holds at most 255 files" }
        require(files.map { it.first }.toSet().size == files.size) { "file names must differ" }
        val indexEnd = HEADER_SIZE + ENTRY_SIZE * files.size
        val total = indexEnd.toLong() + files.sumOf { it.second.size.toLong() }
        require(total <= Int.MAX_VALUE) { "an EPO.DAT of $total bytes is too large" }
        val out = ByteArray(total.toInt())
        out[0] = MARKER.toByte()
        out[1] = files.size.toByte()
        putIntLe(out, 2, total.toInt())
        var offset = indexEnd
        for ((i, file) in files.withIndex()) {
            val (name, bytes) = file
            val ascii = name.toByteArray(Charsets.US_ASCII)
            require(name.all { it.code in 0x21..0x7E } && ascii.size < NAME_SIZE) { "file name '$name' does not fit an index entry" }
            val entry = HEADER_SIZE + ENTRY_SIZE * i
            ascii.copyInto(out, entry)
            putIntLe(out, entry + NAME_SIZE, offset)
            putIntLe(out, entry + NAME_SIZE + 4, bytes.size)
            bytes.copyInto(out, offset)
            offset += bytes.size
        }
        return out
    }

    /** Reads the index of [container]; throws when it is not a well-formed container. */
    fun entries(container: ByteArray): List<Entry> {
        require(container.size >= HEADER_SIZE && container[0].toInt() and 0xFF == MARKER) { "not an EPO.DAT container" }
        val count = container[1].toInt() and 0xFF
        require(getIntLe(container, 2) == container.size) { "the size field says ${getIntLe(container, 2)}, the container has ${container.size}" }
        val indexEnd = HEADER_SIZE + ENTRY_SIZE * count
        require(container.size >= indexEnd) { "the index of $count entries does not fit" }
        var expected = indexEnd
        return (0 until count).map { i ->
            val at = HEADER_SIZE + ENTRY_SIZE * i
            val nameBytes = container.copyOfRange(at, at + NAME_SIZE)
            val end = nameBytes.indexOf(0).takeIf { it >= 0 } ?: NAME_SIZE
            val entry = Entry(String(nameBytes, 0, end, Charsets.US_ASCII), getIntLe(container, at + NAME_SIZE), getIntLe(container, at + NAME_SIZE + 4))
            require(entry.offset == expected && entry.size >= 0 && entry.offset + entry.size <= container.size) { "entry ${entry.name} is out of place" }
            expected += entry.size
            entry
        }.also { require(expected == container.size) { "the files do not fill the container" } }
    }

    private fun putIntLe(out: ByteArray, at: Int, value: Int) {
        for (i in 0..3) out[at + i] = (value ushr (8 * i)).toByte()
    }

    private fun getIntLe(bytes: ByteArray, at: Int): Int =
        (0..3).fold(0) { acc, i -> acc or ((bytes[at + i].toInt() and 0xFF) shl (8 * i)) }
}
