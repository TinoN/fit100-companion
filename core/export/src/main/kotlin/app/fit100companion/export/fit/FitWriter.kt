package app.fit100companion.export.fit

import java.io.ByteArrayOutputStream

/**
 * A small, self-contained FIT file encoder written from the public FIT protocol description.
 *
 * It writes the 14-byte header, definition and data messages (little-endian), developer
 * fields, and both CRCs. Definitions are assigned to the 16 local message slots automatically
 * and only re-sent when a slot has to be reused.
 */
class FitWriter(private val profileVersion: Int = PROFILE_VERSION) {
    private val body = ByteArrayOutputStream()
    private val slots = arrayOfNulls<List<Any>>(LOCAL_SLOTS)
    private val slotLastUse = LongArray(LOCAL_SLOTS)
    private var useCounter = 0L

    fun write(message: FitMessage) {
        val local = localSlotFor(message)
        body.write(local)
        for (field in message.fields) writeValue(field)
        for (dev in message.developerFields) writeInt(dev.value, dev.type.size)
    }

    fun writeAll(messages: Iterable<FitMessage>) = messages.forEach(::write)

    /** The complete FIT file: header, messages and trailing CRC. */
    fun toByteArray(): ByteArray {
        val data = body.toByteArray()
        val header = ByteArrayOutputStream()
        header.write(HEADER_SIZE)
        header.write(PROTOCOL_VERSION)
        header.write(profileVersion and 0xFF)
        header.write((profileVersion shr 8) and 0xFF)
        for (i in 0 until 4) header.write((data.size shr (8 * i)) and 0xFF)
        header.write(".FIT".toByteArray(Charsets.US_ASCII))
        val headerCrc = FitCrc.of(header.toByteArray())
        header.write(headerCrc and 0xFF)
        header.write((headerCrc shr 8) and 0xFF)

        val file = header.toByteArray() + data
        val fileCrc = FitCrc.of(file)
        return file + byteArrayOf((fileCrc and 0xFF).toByte(), ((fileCrc shr 8) and 0xFF).toByte())
    }

    private fun localSlotFor(message: FitMessage): Int {
        useCounter++
        val existing = slots.indexOfFirst { it == message.definitionKey }
        if (existing >= 0) {
            slotLastUse[existing] = useCounter
            return existing
        }
        val free = slots.indexOfFirst { it == null }
        val slot = if (free >= 0) free else slotLastUse.indices.minBy { slotLastUse[it] }
        slots[slot] = message.definitionKey
        slotLastUse[slot] = useCounter
        writeDefinition(slot, message)
        return slot
    }

    private fun writeDefinition(slot: Int, message: FitMessage) {
        val hasDev = message.developerFields.isNotEmpty()
        body.write(DEFINITION_FLAG or (if (hasDev) DEVELOPER_FLAG else 0) or slot)
        body.write(0) // reserved
        body.write(0) // architecture: little-endian
        writeInt(message.globalNumber.toLong(), 2)
        body.write(message.fields.size)
        for (field in message.fields) {
            body.write(field.num)
            body.write(field.size)
            body.write(field.type.id)
        }
        if (hasDev) {
            body.write(message.developerFields.size)
            for (dev in message.developerFields) {
                body.write(dev.num)
                body.write(dev.type.size)
                body.write(dev.developerDataIndex)
            }
        }
    }

    private fun writeValue(field: FitValue) {
        when (field) {
            is FitValue.Scalar -> writeInt(field.value, field.type.size)
            is FitValue.Array -> field.values.forEach { writeInt(it, field.type.size) }
            is FitValue.Text -> body.write(field.bytes)
        }
    }

    private fun writeInt(value: Long, size: Int) {
        for (i in 0 until size) body.write(((value shr (8 * i)) and 0xFF).toInt())
    }

    companion object {
        const val HEADER_SIZE = 14

        /** Protocol 2.0, required for developer fields. */
        const val PROTOCOL_VERSION = 0x20

        /** The FIT profile version this encoder targets (21.x). */
        const val PROFILE_VERSION = 2132

        private const val LOCAL_SLOTS = 16
        private const val DEFINITION_FLAG = 0x40
        private const val DEVELOPER_FLAG = 0x20
    }
}

/** The CRC-16 used by FIT (reflected polynomial 0xA001, initial value 0). */
object FitCrc {
    fun of(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }
}
