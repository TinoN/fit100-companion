package app.fit100companion.protocol.parse

import app.fit100companion.model.GpsTrack
import app.fit100companion.model.TrainingSession
import kotlin.math.abs

/**
 * Joins GPS tracks to the sessions they belong to. The watch syncs them with separate
 * commands, linked only by time: a track belongs to the session whose time span contains
 * its start (with a small tolerance), the nearest start winning.
 */
object SessionAssembler {
    const val TOLERANCE_SECONDS = 120L

    class Result(val sessions: List<TrainingSession>, val unmatchedTracks: List<GpsTrack>)

    fun attach(sessions: List<TrainingSession>, tracks: List<GpsTrack>): Result {
        val bySession = mutableMapOf<String, GpsTrack>()
        val unmatched = mutableListOf<GpsTrack>()
        for (track in tracks.filter { it.points.isNotEmpty() }) {
            val candidates = sessions.filter {
                track.startEpochSecond in (it.startEpochSecond - TOLERANCE_SECONDS)..(it.effectiveEndEpochSecond + TOLERANCE_SECONDS)
            }
            val best = candidates.minByOrNull { abs(it.startEpochSecond - track.startEpochSecond) }
            if (best == null || best.id in bySession) unmatched += track else bySession[best.id] = track
        }
        return Result(sessions.map { s -> bySession[s.id]?.let { s.copy(gpsTrack = it) } ?: s }, unmatched)
    }
}
