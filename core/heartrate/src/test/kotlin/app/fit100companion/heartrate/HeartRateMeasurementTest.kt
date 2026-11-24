package app.fit100companion.heartrate

import app.fit100companion.heartrate.HeartRateMeasurement.SensorContact
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeartRateMeasurementTest {
    private fun decode(vararg bytes: Int) = HeartRateMeasurement.decode(ByteArray(bytes.size) { bytes[it].toByte() })

    @Test
    fun `flag bit 0 clear reads the heart rate from one byte`() {
        assertEquals(HeartRateMeasurement(82, SensorContact.UNSUPPORTED), decode(0x00, 82))
    }

    @Test
    fun `an 8-bit heart rate is unsigned`() {
        assertEquals(200, decode(0x00, 200)?.bpm)
        assertEquals(255, decode(0x00, 0xFF)?.bpm)
    }

    @Test
    fun `flag bit 0 set reads the heart rate from two bytes, little-endian`() {
        assertEquals(82, decode(0x01, 82, 0x00)?.bpm)
        assertEquals(0x0123, decode(0x01, 0x23, 0x01)?.bpm)
        assertEquals(300, decode(0x01, 0x2C, 0x01)?.bpm)
    }

    @Test
    fun `the 8-bit form reads only byte 1, whatever follows`() {
        // Flags 0x10: RR intervals follow the heart rate (here 0x0400, 1 s in 1/1024 s).
        assertEquals(75, decode(0x10, 75, 0x00, 0x04)?.bpm)
    }

    @Test
    fun `the 16-bit form is read before energy expended and RR intervals`() {
        // Flags 0x19: 16-bit heart rate, energy expended and RR intervals present.
        assertEquals(0x0102, decode(0x19, 0x02, 0x01, 0x10, 0x00, 0x00, 0x04)?.bpm)
    }

    @Test
    fun `sensor contact comes from flag bits 1 and 2`() {
        assertEquals(SensorContact.UNSUPPORTED, decode(0x00, 80)?.contact)
        assertEquals(SensorContact.UNSUPPORTED, decode(0x02, 80)?.contact, "bit 1 alone, without bit 2, means no support")
        assertEquals(SensorContact.NOT_DETECTED, decode(0x04, 80)?.contact)
        assertEquals(SensorContact.DETECTED, decode(0x06, 80)?.contact)
        assertEquals(SensorContact.DETECTED, decode(0x07, 80, 0)?.contact)
    }

    @Test
    fun `a reading needs a heart rate above 0 and no reported lack of contact`() {
        assertTrue(decode(0x00, 80)!!.isReading)
        assertTrue(decode(0x06, 80)!!.isReading)
        assertFalse(decode(0x04, 80)!!.isReading)
        assertFalse(decode(0x00, 0)!!.isReading)
        assertFalse(decode(0x06, 0)!!.isReading)
    }

    @Test
    fun `a value too short for its heart rate is no measurement`() {
        assertNull(decode())
        assertNull(decode(0x00))
        assertNull(decode(0x01, 82))
    }
}
