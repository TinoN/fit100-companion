package app.fit100companion.importer

import app.fit100companion.model.TrainingSession
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId
import java.util.zip.GZIPInputStream

/** The file formats an import reads. */
enum class ImportFormat { GPX, TCX, FIT }

/** What reading one file for import gave, whatever its format. */
sealed interface ActivityReadResult {
    /** One session per recorded activity in the file. */
    data class Sessions(val format: ImportFormat, val sessions: List<TrainingSession>) : ActivityReadResult

    /** The file is GPX, TCX or FIT but holds no recording: a planned route, course or workout. */
    data class NoRecording(val format: ImportFormat) : ActivityReadResult

    /** The file is GPX, TCX or FIT but damaged: cut short, failing its checksum, or breaking its format. */
    data class Damaged(val format: ImportFormat, val reason: String) : ActivityReadResult

    /** The file is none of the formats an import reads. */
    data class Unsupported(val reason: String) : ActivityReadResult
}

/**
 * Reads a file of any supported format: it tells GPX, TCX and FIT apart by their content, not
 * their name (a file picked from a phone often has none that helps), and reads each with its
 * importer ([GpxImporter], [TcxImporter], [FitImporter]). A gzip-compressed file, as bulk exports
 * often hold them (`.fit.gz`, `.gpx.gz`), is unpacked on the way.
 *
 * XML is told apart by its root element, read from the first [SNIFF_BYTES] of the file without
 * parsing the rest twice. A FIT file is read whole, up to [MAX_FIT_BYTES].
 */
object ActivityFileImporter {

    /** How much of a file is looked at to tell its format. */
    const val SNIFF_BYTES = 64 * 1024

    /** Larger FIT files are refused rather than read into memory; a day-long activity is a few megabytes. */
    const val MAX_FIT_BYTES = 64 * 1024 * 1024

    /**
     * Reads [input] for import; [zone] gives the local time for a file that states no UTC offset.
     * Throws [IOException] when the file cannot be read to its end.
     */
    fun read(input: InputStream, zone: ZoneId): ActivityReadResult = read(input, zone, compressed = false)

    private fun read(input: InputStream, zone: ZoneId, compressed: Boolean): ActivityReadResult {
        val stream = BufferedInputStream(input, SNIFF_BYTES)
        stream.mark(SNIFF_BYTES)
        val head = readUpTo(stream, SNIFF_BYTES)
        stream.reset()
        if (head.isEmpty()) return ActivityReadResult.Unsupported("empty file")
        if (!compressed && head.size >= 2 && head[0] == GZIP_MAGIC_0 && head[1] == GZIP_MAGIC_1) {
            return read(GZIPInputStream(stream), zone, compressed = true)
        }
        if (FitDecoder.looksLikeFit(head)) return readFit(stream, zone)
        return when (rootElementOf(head)) {
            "gpx" -> when (val result = GpxImporter.read(stream, zone)) {
                is GpxReadResult.Sessions -> ActivityReadResult.Sessions(ImportFormat.GPX, result.sessions)
                GpxReadResult.NoRecording -> ActivityReadResult.NoRecording(ImportFormat.GPX)
                is GpxReadResult.NotGpx -> ActivityReadResult.Damaged(ImportFormat.GPX, result.reason)
            }
            "trainingcenterdatabase" -> when (val result = TcxImporter.read(stream, zone)) {
                is TcxReadResult.Sessions -> ActivityReadResult.Sessions(ImportFormat.TCX, result.sessions)
                TcxReadResult.NoRecording -> ActivityReadResult.NoRecording(ImportFormat.TCX)
                is TcxReadResult.NotTcx -> ActivityReadResult.Damaged(ImportFormat.TCX, result.reason)
            }
            null -> ActivityReadResult.Unsupported("neither GPX, TCX nor FIT")
            else -> ActivityReadResult.Unsupported("XML, but neither GPX nor TCX")
        }
    }

    private fun readFit(stream: InputStream, zone: ZoneId): ActivityReadResult {
        val bytes = readUpTo(stream, MAX_FIT_BYTES + 1)
        if (bytes.size > MAX_FIT_BYTES) return ActivityReadResult.Damaged(ImportFormat.FIT, "larger than ${MAX_FIT_BYTES / (1024 * 1024)} MB")
        return when (val result = FitImporter.read(bytes, zone)) {
            is FitReadResult.Sessions -> ActivityReadResult.Sessions(ImportFormat.FIT, result.sessions)
            FitReadResult.NoRecording -> ActivityReadResult.NoRecording(ImportFormat.FIT)
            is FitReadResult.Damaged -> ActivityReadResult.Damaged(ImportFormat.FIT, result.reason)
            is FitReadResult.NotFit -> ActivityReadResult.Unsupported(result.reason)
        }
    }

    /** Up to [limit] bytes of [stream], fewer only at its end (`InputStream.readNBytes` needs Android 13). */
    private fun readUpTo(stream: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < limit) {
            val n = stream.read(buffer, 0, minOf(buffer.size, limit - total))
            if (n < 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** The lower-case local name of the root element in [head], or null when it holds no XML element. */
    private fun rootElementOf(head: ByteArray): String? {
        val finder = RootFinder()
        try {
            ImportXml.parse(ByteArrayInputStream(head), finder)
        } catch (e: RootFound) {
            return e.name
        } catch (e: SAXException) {
            return null
        } catch (e: IOException) {
            return null
        }
        return null
    }

    private class RootFound(val name: String) : SAXException()

    private class RootFinder : DefaultHandler() {
        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            throw RootFound(ImportXml.nameOf(localName, qName))
        }

        override fun fatalError(e: SAXParseException) = throw e
    }

    private const val GZIP_MAGIC_0 = 0x1F.toByte()
    private const val GZIP_MAGIC_1 = 0x8B.toByte()
}
