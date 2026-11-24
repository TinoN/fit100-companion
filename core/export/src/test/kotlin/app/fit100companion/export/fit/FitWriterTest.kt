package app.fit100companion.export.fit

import com.garmin.fit.MesgNum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FitWriterTest {

    @Test
    fun `crc matches the FIT CRC-16 check value`() {
        // CRC-16/ARC check value for the ASCII string "123456789".
        assertEquals(0xBB3D, FitCrc.of("123456789".toByteArray(Charsets.US_ASCII)))
        assertEquals(0, FitCrc.of(ByteArray(0)))
    }

    @Test
    fun `empty file has a valid 14 byte header and trailing crc`() {
        val bytes = FitWriter().toByteArray()
        assertEquals(16, bytes.size)
        assertEquals(14, bytes[0].toInt())
        assertEquals(0x20, bytes[1].toInt())
        assertEquals(".FIT", String(bytes, 8, 4, Charsets.US_ASCII))
        val headerCrc = (bytes[12].toInt() and 0xFF) or ((bytes[13].toInt() and 0xFF) shl 8)
        assertEquals(FitCrc.of(bytes.copyOfRange(0, 12)), headerCrc)
        assertEquals(0, FitCrc.of(bytes), "CRC over a whole FIT file including its CRC is zero")
    }

    @Test
    fun `data size field counts only the message bytes`() {
        val writer = FitWriter()
        writer.write(FitMessageBuilder(MesgNum.FILE_ID).put(0, FitBaseType.ENUM, 4).build())
        val bytes = writer.toByteArray()
        val dataSize = (0 until 4).sumOf { (bytes[4 + it].toInt() and 0xFF) shl (8 * it) }
        assertEquals(bytes.size - 14 - 2, dataSize)
    }

    @Test
    fun `more than sixteen distinct definitions reuse local slots and still decode`() {
        val writer = FitWriter()
        writer.write(FitMessageBuilder(MesgNum.FILE_ID).put(0, FitBaseType.ENUM, 4).build())
        // Every record uses a different field set, forcing slot eviction and redefinition.
        val fieldSets = (0 until 40).map { i ->
            FitMessageBuilder(MesgNum.RECORD)
                .put(253, FitBaseType.UINT32, 1_000_000L + i)
                .put(3, FitBaseType.UINT8, if (i % 2 == 0) 100L + i else null)
                .put(4, FitBaseType.UINT8, if (i % 3 == 0) 80L else null)
                .put(5, FitBaseType.UINT32, if (i % 5 == 0) i * 100L else null)
                .put(73, FitBaseType.UINT32, if (i % 7 == 0) 2500L else null)
                .build()
        }
        fieldSets.forEach(writer::write)
        val reader = GarminFitReader(writer.toByteArray())
        assertTrue(reader.isIntact())
        val records = reader.records
        assertEquals(40, records.size)
        records.forEachIndexed { i, r ->
            assertEquals(1_000_000L + i, r.timestamp.timestamp)
            assertEquals(if (i % 2 == 0) (100 + i).toShort() else null, r.heartRate)
        }
    }

    @Test
    fun `strings are null terminated and arrays keep every element`() {
        val writer = FitWriter()
        writer.write(
            FitMessageBuilder(MesgNum.FILE_ID)
                .put(0, FitBaseType.ENUM, 4)
                .putText(8, "Fit100 Companion")
                .build(),
        )
        writer.write(
            FitMessageBuilder(MesgNum.SESSION)
                .put(253, FitBaseType.UINT32, 1_000_000)
                .putArray(65, FitBaseType.UINT32, listOf(1000, 2000, 3000, 4000, 5000))
                .build(),
        )
        val reader = GarminFitReader(writer.toByteArray())
        assertEquals("Fit100 Companion", reader.fileIds.single().productName)
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f), reader.sessions.single().timeInHrZone.toList())
    }
}
