package app.fit100companion.protocol

/**
 * A synthetic yoga session in the Fit100 M's layout: the training answer of a sync of
 * 2015-11-18 22:22 (+01:00), in record coordinates, for a session started on the watch as Yoga,
 * without GPS. Every value is invented.
 *
 * What the bytes say: a session started 2015-11-18 22:18:18 watch time, sport code 0x12 (head
 * byte 37), 194 s, 12 kcal, heart rate 63 average, 69 maximum, 58 minimum, and 39 heart-rate
 * samples.
 */
object SyntheticYoga {
    /** The training answer: data type 0x04, 112-byte head, 39-byte detail, 176 bytes in all. */
    val training: ByteArray = hex(
        listOf(
            "da ad da ad 01 b0 00 04 00 03 00 00 04 00 00 00 00 00 70 00 27 00 00 00 00 20 df 07 0b 12 16 12",
            "12 05 00 00 02 12 00 00 00 00 c2 00 00 00 0c 00 00 00 00 00 00 00 3f 45 3a 00 00 00 00 00 00 00",
            "00 00 00 00 00 00 00 00 00 96 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
            "00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 27 00 00 00 00 00 00 00 f9 f9 4c 56 00 00 00",
            "00 00 00 00 00 00 00 00 00 40 40 41 42 43 44 45 45 45 45 45 45 45 44 44 43 42 41 40 3f 3e 3d 3c",
            "3c 3b 3a 3a 3a 3a 3a 3a 3a 3b 3b 3c 3d 3e 3f 40",
        ).joinToString(" "),
    )
}
