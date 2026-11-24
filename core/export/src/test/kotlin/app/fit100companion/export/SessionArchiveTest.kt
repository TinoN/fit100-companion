package app.fit100companion.export

import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SampleSessions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SessionArchiveTest {
    private val raw = listOf(
        RawWatchRecord(RawRecordKind.ACTIVITY, 1_763_100_000_000, byteArrayOf(0x33, 0xDA.toByte(), 0xAD.toByte(), 0, 1, 2)),
        RawWatchRecord(RawRecordKind.GPS, 1_763_100_000_500, ByteArray(300) { it.toByte() }),
    )

    private fun archive(session: app.fit100companion.model.TrainingSession, records: List<RawWatchRecord> = raw) =
        SessionArchive(creator = "Fit100 Companion", creatorVersion = "0.1.0", exportedAtEpochSecond = 1_763_200_000, session = session, rawRecords = records)

    @Test
    fun `every sample session round trips losslessly, raw bytes included`() {
        listOf(SampleSessions.outdoorRun(), SampleSessions.treadmillRun(), SampleSessions.yoga()).forEach { session ->
            val original = archive(session)
            val decoded = SessionArchiveCodec.decode(SessionArchiveCodec.encode(original))
            assertEquals(original, decoded)
            assertContentEquals(raw[1].bytes, decoded.rawRecords[1].bytes)
        }
    }

    @Test
    fun `archive without raw bytes also round trips`() {
        val original = archive(SampleSessions.outdoorRun(), emptyList())
        assertEquals(original, SessionArchiveCodec.decode(SessionArchiveCodec.encode(original)))
    }

    @Test
    fun `json names every field of the model`() {
        val json = Json.parseToJsonElement(SessionArchiveCodec.encode(archive(SampleSessions.outdoorRun()))).jsonObject
        assertEquals(SessionArchive.FORMAT_ID, json["format"]!!.jsonPrimitive.content)
        val session = json["session"]!!.jsonObject
        val expectedSessionKeys = setOf(
            "id", "startEpochSecond", "utcOffsetSeconds", "endEpochSecond", "sport", "startType", "connectedToApp",
            "summary", "series", "gpsTrack", "recordFormat", "title", "decodeGaps", "origin", "swim",
        )
        assertEquals(expectedSessionKeys, session.keys)
        val summary = session["summary"]!!.jsonObject
        assertEquals(
            setOf(
                "durationSeconds", "distanceMeters", "steps", "calories", "heartRate", "heartRateIntervalRaw",
                "stepFrequency", "strideLengthCm", "speedRaw", "kmPaceSeconds", "paceSpeedRaw", "zoneTimes",
                "trainingEffectRaw", "vo2Max",
            ),
            summary.keys,
        )
        val series = session["series"]!!.jsonObject
        assertEquals(
            setOf(
                "heartRate", "pace", "cadence", "speed", "minuteActivity", "minuteIntervalSeconds", "kmSplitSeconds",
                "mileSplitSeconds", "paddleStrokes", "paddleFrequency", "treadmillFrequency", "intervals", "laps",
            ),
            series.keys,
        )
        assertEquals(setOf("kind", "creator"), session["origin"]!!.jsonObject.keys)
        val track = session["gpsTrack"] as JsonObject
        assertEquals(setOf("startEpochSecond", "utcOffsetSeconds", "intervalSeconds", "points", "recordFormat", "pointOffsetsSeconds"), track.keys)
        assertEquals(setOf("latitude", "longitude", "itemType", "altitudeMeters"), (track["points"] as kotlinx.serialization.json.JsonArray)[0].jsonObject.keys)
    }

    @Test
    fun `raw bytes are stored as base64`() {
        val json = Json.parseToJsonElement(SessionArchiveCodec.encode(archive(SampleSessions.yoga()))).jsonObject
        val first = (json["rawRecords"] as kotlinx.serialization.json.JsonArray)[0].jsonObject
        assertEquals("M9qtAAEC", first["bytes"]!!.jsonPrimitive.content)
        assertEquals("ACTIVITY", first["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun `foreign files and newer versions are rejected`() {
        val text = SessionArchiveCodec.encode(archive(SampleSessions.yoga()))
        assertFailsWith<IllegalArgumentException> {
            SessionArchiveCodec.decode(text.replace(SessionArchive.FORMAT_ID, "something-else"))
        }
        assertFailsWith<IllegalArgumentException> {
            SessionArchiveCodec.decode(text.replace("\"version\": 1", "\"version\": 99"))
        }
    }

    @Test
    fun `unknown fields from newer apps are ignored`() {
        val text = SessionArchiveCodec.encode(archive(SampleSessions.yoga()))
        val extended = text.replaceFirst("{", "{\n  \"futureField\": {\"a\": 1},")
        assertEquals(archive(SampleSessions.yoga()), SessionArchiveCodec.decode(extended))
    }

    @Test
    fun `archive is pretty printed for humans`() {
        assertTrue(Regex("\n +\"session\": \\{").containsMatchIn(SessionArchiveCodec.encode(archive(SampleSessions.yoga()))))
    }
}
