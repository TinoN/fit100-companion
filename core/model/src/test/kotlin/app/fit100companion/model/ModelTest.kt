package app.fit100companion.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelTest {
    @Test
    fun `sampled series lookups`() {
        val s = SampledSeries(5, listOf(10, 20, 30))
        assertEquals(20, s.exactlyAt(5))
        assertNull(s.exactlyAt(6))
        assertNull(s.exactlyAt(15))
        assertEquals(20, s.covering(9))
        assertEquals(30, s.covering(14))
        assertNull(s.covering(15))
        assertNull(s.covering(-1))
        assertFailsWith<IllegalArgumentException> { SampledSeries(0, emptyList()) }
    }

    @Test
    fun `session times derive from epoch and offset`() {
        val run = SampleSessions.outdoorRun()
        assertEquals(SampleSessions.START_LOCAL, run.startLocal)
        assertEquals("2015-11-14T06:30:00Z", run.startInstant.toString())
        assertEquals(run.startEpochSecond + SampleSessions.RUN_DURATION, run.effectiveEndEpochSecond)
        assertEquals(run.startEpochSecond + 1530, run.copy(endEpochSecond = null).effectiveEndEpochSecond)
    }

    @Test
    fun `gps point times and validation`() {
        val track = SampleSessions.outdoorRun().gpsTrack!!
        assertEquals(track.startEpochSecond + 30, track.epochSecondOf(10))
        assertFailsWith<IllegalArgumentException> { GpsPoint(91.0, 0.0) }
        assertFailsWith<IllegalArgumentException> { GpsPoint(0.0, 181.0) }
    }

    @Test
    fun `the code a yoga session carries resolves to yoga`() {
        // Head byte 37 of a session started on the watch as Yoga is 0x12.
        assertEquals(SportType(18, SportKind.YOGA), IdoSportCatalog.Default.resolve(0x12))
    }

    @Test
    fun `the catalog maps the watch's 17 sports to the codes Hub sends it, and nothing else`() {
        // Hub's Decathlon-sport-to-IDO map for the Fit100 M's sport list.
        val hub = mapOf(
            48 to SportKind.OUTDOOR_RUNNING, 49 to SportKind.TREADMILL, 52 to SportKind.OUTDOOR_WALKING, 53 to SportKind.INDOOR_WALKING,
            4 to SportKind.HIKING, 54 to SportKind.POOL_SWIMMING, 50 to SportKind.OUTDOOR_CYCLING, 51 to SportKind.INDOOR_CYCLING,
            39 to SportKind.FITNESS, 57 to SportKind.ROWING_MACHINE, 110 to SportKind.STRENGTH_TRAINING, 18 to SportKind.YOGA,
            32 to SportKind.PILATES, 29 to SportKind.DANCE, 56 to SportKind.ELLIPTICAL, 101 to SportKind.CROSS_TRAINING, 58 to SportKind.HIIT,
        )
        assertEquals(hub, IdoSportCatalog.FIT100_CODES)
        val watchSports = SportKind.entries - SportKind.MEDITATION - SportKind.UNKNOWN
        assertEquals(watchSports.toSet(), hub.values.toSet(), "each of the 17 sports once")
        hub.forEach { (code, kind) -> assertEquals(SportType(code, kind), IdoSportCatalog.Default.resolve(code)) }
        assertEquals(SportKind.UNKNOWN, IdoSportCatalog.Default.resolve(0).kind)
        assertEquals(SportKind.UNKNOWN, IdoSportCatalog.Default.resolve(8).kind, "IDO's \"other\" names no sport")
    }

    @Test
    fun `Fitness, Pilates, Cross training and Bodybuilding no longer read as an unknown workout`() {
        assertEquals(SportKind.FITNESS, IdoSportCatalog.Default.resolve(39).kind)
        assertEquals(SportKind.PILATES, IdoSportCatalog.Default.resolve(32).kind)
        assertEquals(SportKind.CROSS_TRAINING, IdoSportCatalog.Default.resolve(101).kind)
        assertEquals(SportKind.STRENGTH_TRAINING, IdoSportCatalog.Default.resolve(110).kind)
    }

    @Test
    fun `IDO's generic neighbours of the watch's sports resolve by their IDO name only`() {
        assertTrue(IdoSportCatalog.IDO_NAME_FALLBACKS.keys.none { it in IdoSportCatalog.FIT100_CODES }, "never the watch's own codes")
        assertEquals(
            listOf(SportKind.FITNESS, SportKind.INDOOR_CYCLING, SportKind.ELLIPTICAL, SportKind.TREADMILL, SportKind.CROSS_TRAINING, SportKind.STRENGTH_TRAINING),
            listOf(9, 10, 11, 12, 33, 66).map { IdoSportCatalog.Default.resolve(it).kind },
        )
    }

    @Test
    fun `sport catalog keeps unknown codes`() {
        assertEquals(SportType(77, SportKind.UNKNOWN), IdoSportCatalog.Default.resolve(77))
        assertEquals(SportKind.YOGA, IdoSportCatalog(mapOf(9 to SportKind.YOGA)).resolve(9).kind)
    }

    @Test
    fun `raw records compare by content and hash stably`() {
        val a = RawWatchRecord(RawRecordKind.GPS, 1, byteArrayOf(1, 2, 3))
        val b = RawWatchRecord(RawRecordKind.GPS, 1, byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, RawWatchRecord(RawRecordKind.GPS, 1, byteArrayOf(1, 2, 4)))
        assertEquals("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81", a.sha256)
    }

    @Test
    fun `session json round trips through the storage codec`() {
        listOf(SampleSessions.outdoorRun(), SampleSessions.treadmillRun(), SampleSessions.yoga()).forEach {
            assertEquals(it, ModelJson.decodeSession(ModelJson.encodeSession(it)))
        }
        val daily = DailyActivity("2015-11-14", 9000, 400, 6500, 3600, 15, listOf(MinuteActivity(100, 5, 80)))
        assertEquals(daily, ModelJson.decodeDaily(ModelJson.encodeDaily(daily)))
    }
}
