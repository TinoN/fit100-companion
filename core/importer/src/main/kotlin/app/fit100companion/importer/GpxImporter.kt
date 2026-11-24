package app.fit100companion.importer

import app.fit100companion.model.SessionOrigin
import app.fit100companion.model.TrainingSession
import java.io.InputStream
import java.time.ZoneId

/** What reading a GPX file for import gave. */
sealed interface GpxReadResult {
    /** One session per recorded track, in the order of the file. */
    data class Sessions(val sessions: List<TrainingSession>) : GpxReadResult

    /** The file is not GPX, or not readable as XML at all. */
    data class NotGpx(val reason: String) : GpxReadResult

    /** The file is GPX but holds no track with times: a planned route or waypoints, not a recording. */
    data object NoRecording : GpxReadResult
}

/**
 * Reads a GPX file into sessions ready to save; see [GpxParser] and [ActivitySessionBuilder].
 *
 * Each track is one activity, its segments the stretches the device split it into. A GPX file
 * states nothing about the whole activity or its laps, so everything beyond the points (duration,
 * distance, pace) is derived from them. The sport comes from the track's type or name, or the
 * file's name ([SportNames]).
 */
object GpxImporter {

    /** [zone] gives the local time for a file that writes its times in UTC, as GPX files do. */
    fun read(input: InputStream, zone: ZoneId): GpxReadResult {
        val file = try {
            GpxParser.parse(input)
        } catch (e: GpxFormatException) {
            return GpxReadResult.NotGpx(e.message ?: "not GPX")
        }
        // Two tracks starting in the same second are the same recording written twice.
        val sessions = file.tracks.mapNotNull { ActivitySessionBuilder.build(activityOf(file, it), zone) }.distinctBy { it.id }
        return if (sessions.isEmpty()) GpxReadResult.NoRecording else GpxReadResult.Sessions(sessions)
    }

    private fun activityOf(file: GpxFile, track: GpxTrack): RecordedActivity {
        val segments = track.segments.map { seg ->
            seg.mapNotNull { p ->
                p.time?.let { time ->
                    ActivitySample(
                        time = time,
                        latitude = p.latitude,
                        longitude = p.longitude,
                        altitudeMeters = p.elevationMeters,
                        heartRateBpm = p.heartRateBpm,
                        cadence = p.cadence?.toDouble(),
                    )
                }
            }
        }
        val title = track.name ?: file.name
        return RecordedActivity(
            origin = SessionOrigin.gpx(file.creator),
            title = title,
            sport = SportNames.of(track.type, title),
            segments = segments,
            utcOffsetSeconds = track.segments.flatten().filter { it.time != null }.sortedBy { it.time }.firstNotNullOfOrNull { it.utcOffsetSeconds },
        )
    }
}
