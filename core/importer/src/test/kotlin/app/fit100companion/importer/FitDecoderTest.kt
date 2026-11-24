package app.fit100companion.importer

import com.garmin.fit.Decode
import com.garmin.fit.MesgBroadcaster
import com.garmin.fit.RecordMesg
import com.garmin.fit.RecordMesgListener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The container format, byte by byte. Files a reference encoder would not write (compressed
 * timestamps, big-endian definitions, developer fields, chained files) are put together here and,
 * where Garmin's reference decoder can read them, checked against it.
 */
class FitDecoderTest {
    private val record = FitImporter.Message.RECORD

    /** A FIT timestamp with the low five bits 30, so the next compressed one rolls over. */
    private val t = 1_100_000_030L

    @Test
    fun `compressed timestamp headers count on from the last full timestamp, across a rollover`() {
        val bytes = RawFit()
            .definition(0, record, listOf(Field(253, 4, 0x86), Field(3, 1, 0x02)))
            .definition(1, record, listOf(Field(3, 1, 0x02)))
            .data(0, le32(t) + byteArrayOf(100))
            .compressed(1, ((t + 5) and 0x1F).toInt(), byteArrayOf(101))
            .compressed(1, ((t + 33) and 0x1F).toInt(), byteArrayOf(102))
            .file()
        val messages = FitDecoder.decode(bytes, setOf(record))
        assertEquals(listOf(t, t + 5, t + 33), messages.map { it.long(253) })
        assertEquals(listOf(100L, 101L, 102L), messages.map { it.long(3) })

        // Garmin's decoder reads the same file the same way.
        val reference = mutableListOf<RecordMesg>()
        val decode = Decode()
        val broadcaster = MesgBroadcaster(decode).apply { addListener(RecordMesgListener { reference += it }) }
        assertTrue(Decode().checkFileIntegrity(ByteArrayInputStream(bytes)))
        decode.read(ByteArrayInputStream(bytes), broadcaster, broadcaster)
        assertEquals(listOf(t, t + 5, t + 33), reference.map { it.timestamp.timestamp })
        assertEquals(listOf<Short>(100, 101, 102), reference.map { it.heartRate })
    }

    @Test
    fun `big-endian definitions, invalid values and arrays`() {
        val bytes = RawFit()
            .definition(0, record, listOf(Field(253, 4, 0x86), Field(5, 4, 0x86), Field(6, 2, 0x84), Field(3, 1, 0x02), Field(4, 2, 0x02)), bigEndian = true)
            .data(0, be32(t) + be32(123_456) + byteArrayOf(0x09, 0xC4.toByte()) + byteArrayOf(0xFF.toByte()) + byteArrayOf(80, 81))
            .file()
        assertTrue(Decode().checkFileIntegrity(ByteArrayInputStream(bytes)))
        val message = FitDecoder.decode(bytes, setOf(record)).single()
        assertEquals(t, message.long(253))
        assertEquals(123_456L, message.long(5), "distance in centimetres, big-endian")
        assertEquals(2500L, message.long(6), "speed in mm/s")
        assertNull(message.long(3), "0xFF is a uint8's invalid value: no heart rate")
        assertNull(message.long(4), "two values in one field are an array, not a cadence")
    }

    @Test
    fun `developer fields are skipped and messages nobody asked for are passed over`() {
        val bytes = RawFit()
            .definition(0, 21, listOf(Field(253, 4, 0x86), Field(0, 1, 0x00)))
            .data(0, le32(t) + byteArrayOf(0))
            .definition(1, record, listOf(Field(253, 4, 0x86), Field(3, 1, 0x02)), developer = listOf(Field(0, 3, 0)))
            .data(1, le32(t + 1) + byteArrayOf(120) + byteArrayOf(1, 2, 3))
            .data(1, le32(t + 2) + byteArrayOf(121) + byteArrayOf(4, 5, 6))
            .file()
        val messages = FitDecoder.decode(bytes, setOf(record))
        assertEquals(listOf(120L, 121L), messages.map { it.long(3) })
        assertEquals(listOf(t + 1, t + 2), messages.map { it.long(253) })
    }

    @Test
    fun `chained files are all read, and padding after the last is ignored`() {
        val one = RawFit().definition(0, record, listOf(Field(253, 4, 0x86))).data(0, le32(t)).file()
        val two = RawFit().definition(3, record, listOf(Field(253, 4, 0x86))).data(3, le32(t + 60)).file()
        val messages = FitDecoder.decode(one + two + ByteArray(4), setOf(record))
        assertEquals(listOf(t, t + 60), messages.map { it.long(253) })
    }

    @Test
    fun `broken files are refused`() {
        val good = RawFit().definition(0, record, listOf(Field(253, 4, 0x86))).data(0, le32(t)).file()
        assertFailsWith<FitFormatException> { FitDecoder.decode(good.copyOf(good.size - 1), setOf(record)) }
        val badCrc = good.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
        assertFailsWith<FitFormatException> { FitDecoder.decode(badCrc, setOf(record)) }
        val undefined = RawFit().data(5, le32(t)).file()
        assertFailsWith<FitFormatException> { FitDecoder.decode(undefined, setOf(record)) }
        val runsPast = RawFit().definition(0, record, listOf(Field(253, 4, 0x86))).data(0, byteArrayOf(1, 2)).file()
        assertFailsWith<FitFormatException> { FitDecoder.decode(runsPast, setOf(record)) }
        assertFalse(FitDecoder.looksLikeFit("<gpx></gpx>".encodeToByteArray()))
    }

    @Test
    fun `the checksum is the fit crc-16`() {
        // The check value of CRC-16/ARC, which the FIT protocol uses.
        assertEquals(0xBB3D, FitDecoder.crc("123456789".encodeToByteArray(), 0, 9))
    }

    private data class Field(val number: Int, val size: Int, val baseType: Int)

    /** Writes a FIT file byte by byte: a 14 byte header, the messages given, and the CRC. */
    private class RawFit {
        private val data = ByteArrayOutputStream()

        fun definition(local: Int, global: Int, fields: List<Field>, bigEndian: Boolean = false, developer: List<Field> = emptyList()) = apply {
            data.write(0x40 or local or (if (developer.isNotEmpty()) 0x20 else 0))
            data.write(0)
            data.write(if (bigEndian) 1 else 0)
            if (bigEndian) data.write(byteArrayOf((global shr 8).toByte(), global.toByte())) else data.write(byteArrayOf(global.toByte(), (global shr 8).toByte()))
            data.write(fields.size)
            fields.forEach { data.write(byteArrayOf(it.number.toByte(), it.size.toByte(), it.baseType.toByte())) }
            if (developer.isNotEmpty()) {
                data.write(developer.size)
                developer.forEach { data.write(byteArrayOf(it.number.toByte(), it.size.toByte(), it.baseType.toByte())) }
            }
        }

        fun data(local: Int, bytes: ByteArray) = apply {
            data.write(local)
            data.write(bytes)
        }

        fun compressed(local: Int, offset: Int, bytes: ByteArray) = apply {
            data.write(0x80 or (local shl 5) or offset)
            data.write(bytes)
        }

        fun file(): ByteArray {
            val body = data.toByteArray()
            val header = byteArrayOf(14, 0x20) + le16(2132) + le32(body.size.toLong()) + ".FIT".encodeToByteArray()
            val headerWithCrc = header + le16(FitDecoder.crc(header, 0, header.size))
            val all = headerWithCrc + body
            return all + le16(FitDecoder.crc(all, 0, all.size))
        }
    }
}

private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())

private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

private fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
