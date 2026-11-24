package app.fit100companion.protocol

import app.fit100companion.protocol.frame.V3Frame

/**
 * Byte vectors of a Fit100 M's connect and sync, for a reference round of 2015-11-15 17:20 that
 * reaches training and GPS: the watch's connect answers, events, announcement and close answers,
 * and every byte the phone writes. The whole records of that round are in [SyntheticRecords];
 * their values are invented, the device info, feature tables and answer layouts are the
 * Fit100 M's, and the firmware version is the made-up 1.2.3.
 *
 * Of each data answer only the first 28 payload bytes are given here, as a sync log that cuts every
 * notification after 40 bytes shows them: the 14-byte sync header and the first 14 head bytes.
 * The close answers and the announcement answer are shorter, so they are complete, CRC included.
 * [Answer] fills the unseen rest with a byte of the caller's choice, so a test can show that a
 * verdict depends only on the bytes such a log shows.
 */
object SyntheticSync {
    /** A data answer (frame 0x0004) of which the first bytes of the payload are known. */
    class Answer(knownHex: String, val payloadSize: Int, val sequence: Int) {
        val known: ByteArray = hex(knownHex)

        /** The payload, with every unseen byte set to [fill]. */
        fun payload(fill: Int = 0): ByteArray = known + ByteArray(payloadSize - known.size) { fill.toByte() }

        fun frame(fill: Int = 0): V3Frame = V3Frame(V3Frame.FRAME_ID_SYNC, sequence, payload(fill))

        /** The answer in record coordinates, as the sync assembler hands it to the parsers. */
        fun record(fill: Int = 0): ByteArray = frame(fill).recordView()
    }

    /** Training (0x04, today flag 0): frame seq 3, 126-byte payload, notified as 140 bytes. */
    val training = Answer("00 04 00 00 00 00 00 70 00 00 00 00 00 00  00 00 00 00 00 00 00 00 00 00 00 00 00 00", 126, 3)

    /** GPS (0x05, today flag 0): frame seq 5, 35-byte payload, notified as 49 bytes. */
    val gps = Answer("00 05 00 00 00 00 00 15 00 00 00 00 00 00  00 00 00 00 00 00 00 00 00 00 00 00 00 00", 35, 5)

    /** Steps (0x08, today flag 1): frame seq 1, 750-byte payload over four notifications. */
    val steps = Answer("00 08 01 00 00 46 00 24 00 bc 02 00 00 00  00 df 07 0b 0f 00 00 0f 2b 18 00 00 5c 05", 750, 1)

    /** Heart rate (0x03, today flag 1): frame seq 9, 843-byte payload over four notifications. */
    val heartRate = Answer("00 03 01 00 00 8f 01 1f 00 1e 03 00 00 00  df 07 0b 0f 53 a1 00 00 01 42 3c b5 00 8b", 843, 9)

    /** SpO2 (0x01, today flag 1): frame seq 11, 27-byte payload, every byte known. */
    val spo2 = Answer("00 01 01 00 00 00 00 0d 00 00 00 00 00 00  00 00 00 00 00 00 00 00 00 00 00 00 00", 27, 11)

    /** The first 40 bytes of the SpO2 notification: everything but the CRC's high byte. */
    val spo2NotificationStart = hex("33 da ad da ad 01 26 00 04 00 0b 00  00 01 01 00 00 00 00 0d 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00  f9")

    /** Complete close confirmations as notified, CRC included, by data type code. */
    val closeAnswers: Map<Int, ByteArray> = mapOf(
        0x08 to hex("33 da ad da ad 01 19 00 04 00 02 00 01 08 01 00 00 46 00 24 00 00 00 00 00 00 ab e0"),
        0x04 to hex("33 da ad da ad 01 19 00 04 00 04 00 01 04 00 00 00 00 00 70 00 00 00 00 00 00 92 03"),
        0x05 to hex("33 da ad da ad 01 19 00 04 00 06 00 01 05 00 00 00 00 00 15 00 00 00 00 00 00 25 cc"),
        0x03 to hex("33 da ad da ad 01 19 00 04 00 0a 00 01 03 01 00 00 8f 01 1f 00 00 00 00 00 00 17 42"),
        0x01 to hex("33 da ad da ad 01 19 00 04 00 0c 00 01 01 01 00 00 00 00 0d 00 00 00 00 00 00 c7 3f"),
    )

    /** The watch's answer to the sync announcement (frame 0x0005), complete: the data-held indicator 0x0746 = 1862. */
    val announceAnswer = hex("33 da ad da ad 01 10 00 05 00 00 00 46 07 00 00 00 3f 9f")

    /** The announcement answer of the 18:11 sync (from `docs/fit100-protocol.md` section 6.2): 0x0792 = 1938. */
    val announceAnswer1811 = hex("33 da ad da ad 01 10 00 05 00 00 00 92 07 00 00 00 db 21")

    /**
     * The watch's answers to the connect sequence at 17:20, complete as notified, by command and
     * key. The bind (`04 01`) was never answered, as the watch never answers it.
     */
    val connectAnswers: Map<Pair<Int, Int>, ByteArray> = mapOf(
        (0x02 to 0x01) to hex("02 01 54 1f 01 01 00 56 01 00 01 00 62 02 02 03 06 00 00 03"),
        (0x02 to 0x02) to hex("02 02 fb 0a ff 43 3f 6f 68 15 3f 0a 88 00 02 00 51 cf 63 3f"),
        (0x02 to 0x07) to hex("02 07 24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14"),
        (0x02 to 0xEB) to hex("02 eb 01 02 03 00 01 00 01 01 00 01"),
        (0x02 to 0x05) to hex("02 05 00 87 10 00 56 00 00 00 00 00 00 00 01"),
        (0x03 to 0x23) to hex("03 23"),
        (0x03 to 0x01) to hex("03 01"),
    )

    /**
     * The payload of the device info answer, with its bound flag (`p6`, packet byte 8)
     * set to [bound]: true as a set-up watch reports it, false for a watch never set up with a phone.
     */
    fun deviceInfoPayload(bound: Boolean): ByteArray =
        connectAnswers.getValue(0x02 to 0x01).copyOfRange(2, 20).also { it[6] = if (bound) 1 else 0 }

    /** The watch event of 17:20:29, 765 ms into the bind wait of the first connect after pairing. */
    val bindEvent = hex("07 40 18 00 00 00 00 00 00 00 00 00 00 00")

    /** The watch event that followed the announcement answer by 1345 ms at 17:20 (0.6 to 1.4 s in every capture). */
    val announceEvent = hex("07 40 37 00 00 00 00 00 00 00 00 00 00 00")
    const val ANNOUNCE_EVENT_DELAY_MILLIS = 1345L
    const val BIND_EVENT_DELAY_MILLIS = 765L

    /** The phone's clock when it set the watch's at 17:20:39 (+01:00). */
    const val SET_TIME_1720 = "2015-11-15T16:20:39Z"

    /**
     * Every byte the phone wrote on the first connection of the 17:20 sync, in order: the round
     * that ran without a hang and that the rebuilt round repeats. The announcement (114 bytes) is
     * known only to the first 40 bytes the log kept; every other write is complete. The second
     * write acknowledges [bindEvent]. The phone of 17:20 never acknowledged [announceEvent].
     */
    val phoneWrites1720: List<ByteArray> = listOf(
        "04 01 02 02 01 03",
        "07 40 18 00 00 00 00 00 00 00 00 00 00 00",
        "02 01",
        "02 02",
        "02 07",
        "02 eb",
        "02 05",
        "03 23 02 00",
        "03 01 df 07 0b 0f 11 14 27 06 00 00 00 00 01 00",
        "33 da ad da ad 01 6f 00 05 00 00 00 08 00 00 00 00 04 00 00 00 00 05 00 00 00 00 09 00 00 00 00 03 00 00 00 00 01 00 00",
        "33 da ad da ad 01 10 00 04 00 01 00 00 08 01 00 00 4e f3",
        "33 da ad da ad 01 10 00 04 00 02 00 01 08 01 00 00 9d 81",
        "33 da ad da ad 01 10 00 04 00 03 00 00 04 00 00 00 af eb",
        "33 da ad da ad 01 10 00 04 00 04 00 01 04 00 00 00 ba 58",
        "33 da ad da ad 01 10 00 04 00 05 00 00 05 00 00 00 3e 3c",
        "33 da ad da ad 01 10 00 04 00 06 00 01 05 00 00 00 ed 4e",
        "33 da ad da ad 01 10 00 04 00 07 00 00 09 00 00 00 ef 13",
        "33 da ad da ad 01 10 00 04 00 08 00 01 09 00 00 00 57 33",
        "33 da ad da ad 01 10 00 04 00 09 00 00 03 01 00 00 fc 7e",
        "33 da ad da ad 01 10 00 04 00 0a 00 01 03 01 00 00 2f 0c",
        "33 da ad da ad 01 10 00 04 00 0b 00 00 01 01 00 00 77 f3",
        "33 da ad da ad 01 10 00 04 00 0c 00 01 01 01 00 00 62 40",
    ).map(::hex)

    /** Index of the announcement in [phoneWrites1720], the one write known only in part. */
    const val ANNOUNCE_WRITE_1720 = 9
}
