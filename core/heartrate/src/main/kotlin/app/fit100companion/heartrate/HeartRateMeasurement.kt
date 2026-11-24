package app.fit100companion.heartrate

/**
 * The standard Bluetooth Heart Rate Service, as the Fit100 M offers it while its heart rate
 * broadcast ("Herzfrequenzübertragung") is on. It is a public Bluetooth profile, entirely apart
 * from the watch's own sync service.
 */
object HeartRateGatt {
    /** Heart Rate Service, 0x180D. */
    const val SERVICE = "0000180d-0000-1000-8000-00805f9b34fb"

    /** Heart Rate Measurement, 0x2A37: read and notify, about once a second on the Fit100 M. */
    const val MEASUREMENT = "00002a37-0000-1000-8000-00805f9b34fb"

    /** Client Characteristic Configuration, 0x2902: switches the measurement's notifications on and off. */
    const val CLIENT_CONFIG = "00002902-0000-1000-8000-00805f9b34fb"
}

/**
 * One Heart Rate Measurement (characteristic 0x2A37) of the Bluetooth Heart Rate Profile.
 *
 * The first byte holds flags. Bit 0 gives the format of the heart rate that follows: 0 for one
 * byte, 1 for two bytes, little-endian. Bits 1 and 2 give the sensor contact status. Energy
 * expended and RR intervals may follow; they are not needed here and are passed over.
 */
data class HeartRateMeasurement(val bpm: Int, val contact: SensorContact) {
    enum class SensorContact {
        /** The sensor does not report skin contact. */
        UNSUPPORTED,

        /** The sensor reports that it is not touching the skin. */
        NOT_DETECTED,
        DETECTED,
    }

    /** A heart rate measured on the skin, worth showing; 0 bpm or a reported lack of contact is no reading. */
    val isReading: Boolean get() = bpm > 0 && contact != SensorContact.NOT_DETECTED

    companion object {
        private const val FORMAT_16_BIT = 0x01

        /** Decodes [value] as sent by the watch; null when it is too short to hold a heart rate. */
        fun decode(value: ByteArray): HeartRateMeasurement? {
            if (value.isEmpty()) return null
            val flags = value[0].toInt() and 0xFF
            val bpm = if (flags and FORMAT_16_BIT != 0) {
                if (value.size < 3) return null
                (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
            } else {
                if (value.size < 2) return null
                value[1].toInt() and 0xFF
            }
            // Bit 2: contact status supported; bit 1: contact detected.
            val contact = when ((flags shr 1) and 0x03) {
                0b10 -> SensorContact.NOT_DETECTED
                0b11 -> SensorContact.DETECTED
                else -> SensorContact.UNSUPPORTED
            }
            return HeartRateMeasurement(bpm, contact)
        }
    }
}
