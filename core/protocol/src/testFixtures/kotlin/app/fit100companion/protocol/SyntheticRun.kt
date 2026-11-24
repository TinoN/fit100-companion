package app.fit100companion.protocol

/**
 * A synthetic workout and its route in the Fit100 M's layouts: the training answer and the GPS
 * answer of a sync of 2015-11-15 19:03 (+01:00), in record coordinates, from the magic
 * `da ad da ad` on, as the phone keeps them. Every value is invented; the records keep the
 * watch's sizes and item counts, so they exercise the same decoders as the watch's own answers.
 *
 * What the bytes say: a session started 2015-11-15 18:53:09 watch time, sport code 0x30, 577 s,
 * 812 m, 1094 steps, 38 kcal, heart rate 121 average, 133 maximum, 82 minimum, 341 s and 236 s in
 * the two lowest zones, 116 heart-rate and 116 pace samples; and a track of 290 points every 2 s
 * from the same start, one absolute point at a placeholder position (47° 00.4321' N,
 * 9° 00.8765' E) then offsets, a closed loop of about 810 m.
 */
object SyntheticRun {
    /** The training answer: data type 0x04, 112-byte head, 348-byte detail, 485 bytes in all. */
    val training: ByteArray = hex(
        listOf(
            "da ad da ad 01 e5 01 04 00 03 00 00 04 00 00 00 00 00 70 00 5c 01 00 00 00 20 df 07 0b 0f 12 35",
            "09 05 00 00 02 30 46 04 00 00 41 02 00 00 26 00 00 00 2c 03 00 00 79 85 52 72 79 00 00 00 00 00",
            "00 c7 02 78 02 00 00 00 00 55 01 00 00 ec 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00",
            "00 00 00 00 00 00 00 00 00 00 00 00 00 74 00 00 00 74 00 00 00 00 00 00 00 d7 d6 48 56 00 00 00",
            "00 00 00 00 00 00 00 00 00 52 56 5a 5c 5e 5a 5d 5d 61 66 64 65 68 68 6c 68 68 6c 6a 71 6f 6f 71",
            "74 75 70 75 74 73 77 79 74 78 74 77 75 76 76 7b 7b 77 7a 7d 79 7b 7e 79 7d 7b 80 7d 7d 7f 7c 7d",
            "7c 80 7c 82 7f 7e 7c 7f 82 81 82 7d 7e 82 82 83 7f 7d 82 80 83 83 82 81 82 84 83 7f 80 80 82 81",
            "84 82 81 83 85 7f 82 80 84 85 82 82 84 80 81 83 84 85 84 84 81 7f 82 84 83 7f 85 80 83 b2 02 ba",
            "02 c1 02 d9 02 d2 02 fd 02 fe 02 ec 02 ed 02 07 03 f1 02 0d 03 eb 02 0f 03 15 03 f4 02 04 03 0f",
            "03 fe 02 10 03 fe 02 f1 02 f7 02 ec 02 ea 02 d5 02 c0 02 b8 02 c7 02 c7 02 b7 02 b5 02 b1 02 b1",
            "02 95 02 a9 02 8c 02 8c 02 88 02 78 02 80 02 87 02 7e 02 7b 02 93 02 95 02 8e 02 9a 02 a9 02 a5",
            "02 92 02 a8 02 c3 02 b1 02 cd 02 c5 02 db 02 c9 02 ea 02 e4 02 db 02 e2 02 ed 02 e0 02 0b 03 f8",
            "02 10 03 15 03 05 03 12 03 0b 03 f9 02 09 03 fa 02 05 03 04 03 00 03 0e 03 ee 02 fd 02 ea 02 e4",
            "02 d7 02 df 02 e2 02 d0 02 d5 02 bd 02 b9 02 be 02 9c 02 9c 02 b0 02 89 02 a2 02 89 02 a7 02 92",
            "02 86 02 86 02 a0 02 94 02 99 02 99 02 9c 02 a9 02 ab 02 ae 02 a8 02 a7 02 c8 02 ae 02 c6 02 ce",
            "02 cc 02 e6 02",
        ).joinToString(" "),
    )

    /** The GPS answer: data type 0x05, 21-byte head, 1454 bytes of point items, 1500 bytes in all. */
    val gps: ByteArray = hex(
        listOf(
            "da ad da ad 01 dc 05 04 00 05 00 00 05 00 00 00 22 01 15 00 ae 05 00 00 00 00 df 07 0b 0f 12 35",
            "09 02 22 01 ae 05 00 00 00 00 00 00 00 00 01 84 83 3d 22 5c 92 e1 10 42 1d 00 02 00 42 34 00 03",
            "00 c2 49 00 04 00 c2 68 00 02 00 c2 80 00 00 00 c2 9a 00 06 00 c2 b1 00 08 00 c2 ca 00 07 00 c2",
            "eb 00 0a 00 c2 03 01 0d 00 c2 1c 01 0f 00 c2 30 01 10 00 c2 4d 01 17 00 c2 60 01 19 00 c2 7a 01",
            "1b 00 c2 98 01 1f 00 c2 b1 01 23 00 c2 c1 01 2c 00 c2 dd 01 2d 00 c2 f4 01 30 00 c2 08 02 3a 00",
            "c2 1f 02 3e 00 c2 3d 02 43 00 c2 4b 02 47 00 c2 67 02 4c 00 c2 78 02 52 00 c2 96 02 5b 00 c2 a6",
            "02 61 00 c2 b8 02 6a 00 c2 ce 02 70 00 c2 ea 02 78 00 c2 fa 02 7c 00 c2 09 03 87 00 c2 25 03 8d",
            "00 c2 2f 03 9a 00 c2 4a 03 a0 00 c2 59 03 a5 00 c2 68 03 ad 00 c2 7b 03 ba 00 c2 88 03 c3 00 c2",
            "9f 03 ca 00 c2 ab 03 d5 00 c2 c0 03 dd 00 c2 c6 03 e8 00 c2 d8 03 f3 00 c2 e5 03 fa 00 c2 f3 03",
            "04 01 c2 04 04 0c 01 c2 12 04 17 01 c2 1e 04 21 01 c2 27 04 30 01 c2 30 04 3a 01 c2 3c 04 45 01",
            "c2 4c 04 4d 01 c2 50 04 59 01 c2 59 04 67 01 c2 60 04 71 01 c2 69 04 7d 01 c2 77 04 84 01 c2 7e",
            "04 90 01 c2 81 04 a0 01 c2 82 04 a6 01 c2 8b 04 b3 01 c2 95 04 c1 01 c2 91 04 cb 01 c2 95 04 d8",
            "01 c2 9c 04 e1 01 c2 9a 04 f0 01 c2 a3 04 fb 01 c2 a1 04 08 02 c2 a0 04 15 02 c2 a6 04 20 02 c2",
            "a3 04 2d 02 c2 9e 04 34 02 c2 9e 04 42 02 c2 9c 04 4f 02 c2 9b 04 5b 02 c2 97 04 62 02 c2 97 04",
            "71 02 c2 90 04 7c 02 c2 92 04 88 02 c2 8d 04 94 02 c2 88 04 9d 02 c2 7d 04 ae 02 c2 77 04 b7 02",
            "c2 6b 04 c5 02 c2 67 04 ce 02 c2 61 04 d7 02 c2 52 04 e5 02 c2 4c 04 f0 02 c2 44 04 f9 02 c2 39",
            "04 01 03 c2 30 04 0e 03 c2 24 04 18 03 c2 16 04 26 03 c2 04 04 31 03 c2 fd 03 39 03 c2 ed 03 44",
            "03 c2 dd 03 4a 03 c2 cf 03 57 03 c2 c2 03 5e 03 c2 b4 03 6a 03 c2 a7 03 70 03 c2 96 03 7c 03 c2",
            "87 03 82 03 c2 77 03 8f 03 c2 64 03 9a 03 c2 4d 03 9d 03 c2 3f 03 a6 03 c2 27 03 ae 03 c2 13 03",
            "b6 03 c2 08 03 c3 03 c2 f2 02 c7 03 c2 db 02 cf 03 c2 c8 02 d5 03 c2 af 02 dc 03 c2 9a 02 e4 03",
            "c2 8b 02 ea 03 c2 6d 02 ee 03 c2 57 02 f9 03 c2 48 02 fb 03 c2 2b 02 03 04 c2 15 02 05 04 c2 03",
            "02 0c 04 c2 eb 01 16 04 c2 d5 01 1a 04 c2 bd 01 1e 04 c2 9d 01 23 04 c2 86 01 23 04 c2 70 01 29",
            "04 c2 5b 01 2a 04 c2 3c 01 2e 04 c2 25 01 30 04 c2 0d 01 35 04 c2 f1 00 37 04 c2 d9 00 39 04 c2",
            "c1 00 39 04 c2 a9 00 3b 04 c2 8a 00 40 04 c2 72 00 41 04 c2 5b 00 41 04 c2 44 00 44 04 c2 24 00",
            "44 04 c2 0b 00 43 04 82 0c 00 40 04 82 23 00 42 04 82 3d 00 41 04 82 5e 00 41 04 82 76 00 42 04",
            "82 92 00 3f 04 82 a3 00 3a 04 82 c4 00 39 04 82 de 00 37 04 82 ef 00 39 04 82 0e 01 36 04 82 26",
            "01 34 04 82 3d 01 2c 04 82 5a 01 2a 04 82 71 01 27 04 82 88 01 22 04 82 a0 01 22 04 82 b7 01 19",
            "04 82 d1 01 14 04 82 e7 01 15 04 82 fe 01 10 04 82 1b 02 07 04 82 2c 02 02 04 82 46 02 fb 03 82",
            "5d 02 f9 03 82 71 02 f2 03 82 8b 02 ed 03 82 9a 02 e2 03 82 b5 02 de 03 82 c9 02 d4 03 82 d7 02",
            "cf 03 82 f2 02 c6 03 82 04 03 c1 03 82 12 03 bb 03 82 28 03 b3 03 82 40 03 a8 03 82 50 03 a2 03",
            "82 5f 03 97 03 82 71 03 92 03 82 7f 03 88 03 82 95 03 7a 03 82 a1 03 76 03 82 b7 03 6d 03 82 bf",
            "03 61 03 82 d0 03 57 03 82 e3 03 50 03 82 eb 03 40 03 82 ff 03 39 03 82 0b 04 31 03 82 17 04 22",
            "03 82 22 04 17 03 82 2d 04 11 03 82 3c 04 07 03 82 46 04 f7 02 82 4f 04 ef 02 82 55 04 e5 02 82",
            "5b 04 d9 02 82 63 04 cf 02 82 70 04 c0 02 82 77 04 ba 02 82 7d 04 aa 02 82 80 04 9e 02 82 8d 04",
            "95 02 82 8e 04 8b 02 82 92 04 7b 02 82 98 04 74 02 82 9d 04 62 02 82 9d 04 57 02 82 9c 04 4d 02",
            "82 a6 04 40 02 82 a6 04 36 02 82 a6 04 29 02 82 a2 04 1c 02 82 a4 04 15 02 82 a4 04 08 02 82 a0",
            "04 fe 01 82 9c 04 ec 01 82 a0 04 e1 01 82 95 04 d4 01 82 96 04 cd 01 82 8f 04 c0 01 82 8a 04 b2",
            "01 82 82 04 aa 01 82 80 04 9a 01 82 76 04 92 01 82 71 04 86 01 82 6c 04 7e 01 82 5f 04 70 01 82",
            "56 04 62 01 82 51 04 58 01 82 45 04 4d 01 82 3b 04 44 01 82 2f 04 36 01 82 25 04 30 01 82 1e 04",
            "22 01 82 13 04 19 01 82 03 04 12 01 82 f8 03 08 01 82 e5 03 fc 00 82 da 03 f2 00 82 cb 03 e4 00",
            "82 b7 03 dd 00 82 a8 03 d7 00 82 9f 03 ce 00 82 8d 03 bf 00 82 7e 03 b5 00 82 6c 03 b0 00 82 59",
            "03 a8 00 82 41 03 9d 00 82 2f 03 94 00 82 1f 03 8f 00 82 0a 03 84 00 82 fc 02 81 00 82 e4 02 77",
            "00 82 ce 02 70 00 82 be 02 6a 00 82 a5 02 63 00 82 91 02 5b 00 82 7c 02 56 00 82 67 02 4c 00 82",
            "4e 02 4a 00 82 3a 02 40 00 82 22 02 3e 00 82 0a 02 36 00 82 f4 01 34 00 82 dc 01 31 00 82 c7 01",
            "26 00 82 b1 01 26 00 82 93 01 24 00 82 80 01 1e 00 82 60 01 16 00 82 4c 01 16 00 82 30 01 13 00",
            "82 17 01 0f 00 82 fc 00 0b 00 82 e9 00 0c 00 82 ca 00 08 00 82 b2 00 05 00 82 96 00 07 00 82 7e",
            "00 02 00 82 64 00 03 00 02 4e 00 02 00 82 31 00 00 00 82 1e 00 00 00 42 03 00 02 00",
        ).joinToString(" "),
    )

    /** When the phone received the training answer (epoch milliseconds). */
    const val TRAINING_RECEIVED_AT = 1_447_610_608_000L

    /** When the phone received the GPS answer (epoch milliseconds). */
    const val GPS_RECEIVED_AT = 1_447_610_614_000L
}
