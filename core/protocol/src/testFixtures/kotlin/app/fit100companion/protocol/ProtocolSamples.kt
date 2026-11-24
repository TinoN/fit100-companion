package app.fit100companion.protocol

import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.SportKind
import app.fit100companion.model.TrainingSession
import java.time.ZoneOffset

/** Sample sessions adjusted to what the watch can represent exactly. */
object ProtocolSamples {
    val ZONE: ZoneOffset = ZoneOffset.ofTotalSeconds(SampleSessions.UTC_OFFSET_SECONDS)
    val CATALOG = IdoSportCatalog(mapOf(1 to SportKind.OUTDOOR_RUNNING, 2 to SportKind.TREADMILL, 30 to SportKind.YOGA))

    /** The sample run with GPS points snapped to the watch's ten-thousandth-minute grid. */
    fun run(): TrainingSession {
        val run = SampleSessions.outdoorRun()
        val track = run.gpsTrack!!
        return run.copy(
            gpsTrack = track.copy(
                points = track.points.mapIndexed { i, it ->
                    it.copy(latitude = Math.round(it.latitude * 600_000) / 600_000.0, longitude = Math.round(it.longitude * 600_000) / 600_000.0, itemType = if (i == 0) 1 else 2)
                },
            ),
        )
    }
}
