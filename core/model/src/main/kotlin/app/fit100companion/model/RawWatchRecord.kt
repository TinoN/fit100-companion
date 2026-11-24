package app.fit100companion.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.security.MessageDigest
import java.util.Base64

/** What a raw watch record contains. */
@Serializable
enum class RawRecordKind {
    ACTIVITY,
    GPS,
    DAILY,
    OTHER,

    /** A pool swim (`0x06`), decoded into a pool-swimming session or laid onto the workout of its start. */
    SWIM,
}

/**
 * Bytes exactly as received from the watch, kept so sessions can be re-parsed later.
 */
@Serializable
class RawWatchRecord(
    val kind: RawRecordKind,
    val receivedAtEpochMillis: Long,
    @Serializable(with = Base64ByteArraySerializer::class)
    val bytes: ByteArray,
) {
    /** Hex SHA-256 of [bytes], used to store each record only once. */
    val sha256: String
        get() = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    override fun equals(other: Any?): Boolean =
        other is RawWatchRecord && kind == other.kind &&
            receivedAtEpochMillis == other.receivedAtEpochMillis && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = (kind.hashCode() * 31 + receivedAtEpochMillis.hashCode()) * 31 + bytes.contentHashCode()

    override fun toString(): String = "RawWatchRecord(kind=$kind, receivedAt=$receivedAtEpochMillis, ${bytes.size} bytes)"
}

/** A raw record as stored on the phone, with the session decoded from it, if any. */
data class StoredRawRecord(val record: RawWatchRecord, val sessionId: String?)

/** Serializes a byte array as a standard Base64 string. */
object Base64ByteArraySerializer : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("app.fit100companion.Base64Bytes", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) =
        encoder.encodeString(Base64.getEncoder().encodeToString(value))

    override fun deserialize(decoder: Decoder): ByteArray = Base64.getDecoder().decode(decoder.decodeString())
}
