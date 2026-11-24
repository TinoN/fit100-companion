package app.fit100companion.importer

import org.xml.sax.ContentHandler
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.InputStream
import java.io.StringReader
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToInt

/**
 * What the XML formats (GPX and TCX) share: a SAX parser that never loads external entities or
 * DTDs, so a file cannot make it reach anything else, and their ISO 8601 times.
 */
internal object ImportXml {

    /** Parses [input] with [handler], which also receives errors; a fatal one is thrown as [SAXParseException]. */
    fun <H> parse(input: InputStream, handler: H) where H : ContentHandler, H : ErrorHandler {
        val parser = factory().newSAXParser()
        parser.xmlReader.apply {
            entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(StringReader("")) }
            contentHandler = handler
            errorHandler = handler
            parse(InputSource(input))
        }
    }

    private fun factory(): SAXParserFactory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        // Each platform knows a different subset of these; an unknown one is simply not set.
        trySet(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        trySet("http://xml.org/sax/features/external-general-entities", false)
        trySet("http://xml.org/sax/features/external-parameter-entities", false)
        trySet("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    }

    private fun SAXParserFactory.trySet(feature: String, value: Boolean) {
        try {
            setFeature(feature, value)
        } catch (e: Exception) {
            // Not supported on this platform's parser.
        }
    }

    /** An element's local name in lower case, whatever namespace prefix the file gave it. */
    fun nameOf(localName: String?, qName: String?): String =
        (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')).lowercase()

    /** A time as the file wrote it: the instant, and the UTC offset when one other than UTC was given. */
    data class FileTime(val instant: Instant, val utcOffsetSeconds: Int?)

    /**
     * An ISO 8601 time as GPX and TCX write it. Without an offset it is UTC, as both formats
     * prescribe; an offset of zero ("Z", "+00:00") says only that the time is UTC, so it is not
     * kept as one.
     */
    fun parseTime(text: String): FileTime? {
        val iso = text.trim().replaceFirst(' ', 'T')
        return try {
            when (val parsed = DateTimeFormatter.ISO_DATE_TIME.parseBest(iso, OffsetDateTime::from, LocalDateTime::from)) {
                is OffsetDateTime -> FileTime(parsed.toInstant(), parsed.offset.totalSeconds.takeIf { it != 0 })
                is LocalDateTime -> FileTime(parsed.toInstant(ZoneOffset.UTC), null)
                else -> null
            }
        } catch (e: DateTimeParseException) {
            null
        }
    }

    /** A finite number, or null. */
    fun number(text: String?): Double? = text?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** A positive reading rounded to a whole number, or null. */
    fun positiveWhole(text: String?): Int? = number(text)?.takeIf { it > 0 }?.roundToInt()
}

/** Plausibility limits shared by every format: values outside them are sensor errors, not readings. */
internal object Readings {
    const val MIN_HEART_RATE = 20
    const val MAX_HEART_RATE = 250

    /** Cadences above this (per minute, as files write them) are sensor errors. */
    const val MAX_CADENCE = 300

    fun heartRate(bpm: Int?): Int? = bpm?.takeIf { it in MIN_HEART_RATE..MAX_HEART_RATE }

    fun cadence(perMinute: Int?): Int? = perMinute?.takeIf { it in 1..MAX_CADENCE }

    fun cadence(perMinute: Double?): Double? = perMinute?.takeIf { it.isFinite() && it > 0 && it <= MAX_CADENCE }

    fun latitude(degrees: Double?): Double? = degrees?.takeIf { it.isFinite() && it in -90.0..90.0 }

    fun longitude(degrees: Double?): Double? = degrees?.takeIf { it.isFinite() && it in -180.0..180.0 }
}
