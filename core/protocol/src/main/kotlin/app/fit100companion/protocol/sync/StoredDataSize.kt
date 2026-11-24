package app.fit100companion.protocol.sync

/**
 * The watch's answer to the sync announcement (frame 0x0005, which the official app names
 * "get health data size"), read as the number of bytes of health data the watch holds:
 * ```
 * p 0..3  size in bytes, little-endian (meaning inferred, see below)
 * p 4     seen zero only
 * ```
 * Neither our sources nor the reference client read this answer. The reading comes from two
 * syncs of a Fit100 M on one day: the answer was `46 07 00 00 00` (1862) at 17:20 and
 * `92 07 00 00 00` (1938) at 18:11, 76 bytes more, while the steps answer grew by 30
 * bytes (three 10-byte items) and the heart-rate answer by 44 (22 two-byte items). It did not
 * change with the types announced (all six, then sleep alone, a minute apart).
 *
 * So it is noted in the sync log as a size, to be compared before and after a workout is
 * recorded, and never used to decide what to ask for.
 */
object StoredDataSize {
    private const val SIZE_BYTES = 4

    /** The size the answer [payload] gives, or null when it is too short to hold one. */
    fun read(payload: ByteArray): Long? {
        if (payload.size < SIZE_BYTES) return null
        return (0 until SIZE_BYTES).fold(0L) { value, i -> value or ((payload[i].toLong() and 0xFF) shl (8 * i)) }
    }
}
