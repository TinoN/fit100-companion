package app.fit100companion.export

import app.fit100companion.model.ModelJson
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.TrainingSession
import kotlinx.serialization.Serializable

/**
 * Our own lossless archive of one session: every parsed field, plus (optionally) the watch's
 * raw bytes so the session can be re-parsed with a future, better parser.
 */
@Serializable
data class SessionArchive(
    val format: String = FORMAT_ID,
    val version: Int = CURRENT_VERSION,
    val creator: String,
    val creatorVersion: String,
    val exportedAtEpochSecond: Long,
    val session: TrainingSession,
    val rawRecords: List<RawWatchRecord> = emptyList(),
) {
    companion object {
        const val FORMAT_ID = "fit100-companion-session-archive"
        const val CURRENT_VERSION = 1
    }
}

/** Reads and writes [SessionArchive] JSON. */
object SessionArchiveCodec {
    fun encode(archive: SessionArchive): String = ModelJson.pretty.encodeToString(SessionArchive.serializer(), archive)

    fun decode(json: String): SessionArchive {
        val archive = ModelJson.compact.decodeFromString(SessionArchive.serializer(), json)
        require(archive.format == SessionArchive.FORMAT_ID) { "not a session archive: format '${archive.format}'" }
        require(archive.version in 1..SessionArchive.CURRENT_VERSION) {
            "archive version ${archive.version} is newer than this app supports (${SessionArchive.CURRENT_VERSION})"
        }
        return archive
    }
}
