package app.fit100companion.protocol.sync

import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.frame.V3Frame
import app.fit100companion.protocol.frame.WatchMessage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A human-readable diagnostic log of one sync, for the user to view and send back.
 *
 * It records, with timestamps, every step of the sync: the connect sequence, which data type is
 * being fetched, every request written and every notification received (as hex, cut short when
 * long), every decoded frame and packet, and every timeout, failure and recovery, with the
 * reason. Nothing in it leaves the phone unless the user shares it.
 *
 * The log stays bounded: it keeps the first [headCapacity] entries and the last [tailCapacity],
 * and notes how many in between were left out, so both the start of a sync and where it ended
 * are always there.
 */
class SyncLog(
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val headCapacity: Int = 2_000,
    private val tailCapacity: Int = 3_000,
) {
    class Entry(val atMillis: Long, val text: String)

    private val head = ArrayList<Entry>()
    private val tail = ArrayDeque<Entry>()
    private var dropped = 0

    /** Records one line. */
    @Synchronized
    fun note(text: String) {
        val entry = Entry(nowMillis(), text)
        if (head.size < headCapacity) {
            head += entry
            return
        }
        tail.addLast(entry)
        if (tail.size > tailCapacity) {
            tail.removeFirst()
            dropped++
        }
    }

    /** Raw bytes the phone wrote. */
    fun written(bytes: ByteArray) = note("  -> write ${bytes.size} B: ${hex(bytes)}")

    /** Raw bytes the watch notified. */
    fun notified(bytes: ByteArray) = note("  <- notify ${bytes.size} B: ${hex(bytes)}")

    /** What a received message decoded to, and what the running exchange did with it. */
    fun decoded(message: WatchMessage, verdict: String) = note("     ${describe(message)} [$verdict]")

    /** All entries kept, in order, with a marker entry where some were left out. */
    @Synchronized
    fun entries(): List<Entry> {
        if (dropped == 0) return head + tail
        val gap = Entry(tail.firstOrNull()?.atMillis ?: head.last().atMillis, "... $dropped entries left out to keep the log short ...")
        return head + gap + tail
    }

    /**
     * The log as text: [header] lines, then one line per entry with its local time and the time
     * since the line before, which shows the pacing at a glance.
     */
    fun render(zone: ZoneId, header: List<String> = emptyList()): String {
        val lines = entries()
        val out = StringBuilder()
        header.forEach { out.append(it).append('\n') }
        if (header.isNotEmpty()) out.append('\n')
        var previous: Long? = null
        for (entry in lines) {
            val time = TIME.format(Instant.ofEpochMilli(entry.atMillis).atZone(zone))
            val delta = previous?.let { "+%6d ms".format(entry.atMillis - it) } ?: "         "
            out.append(time).append("  ").append(delta).append("  ").append(entry.text).append('\n')
            previous = entry.atMillis
        }
        return out.toString()
    }

    companion object {
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

        /** Bytes as hex, cut after [max] bytes with the rest counted. */
        fun hex(bytes: ByteArray, max: Int = 40): String {
            val shown = bytes.take(max).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
            return if (bytes.size > max) "$shown ... (+${bytes.size - max} B)" else shown
        }

        fun describe(frame: V3Frame): String =
            "frame id 0x%04x seq %d, payload %d B: %s".format(frame.frameId, frame.sequence, frame.payload.size, hex(frame.payload, 24))

        fun describe(packet: ShortPacket): String =
            "packet %02x %02x: %s".format(packet.command, packet.key, hex(packet.payload, 24)) +
                if (IdoCommands.isWatchEvent(packet)) " (watch event)" else ""

        fun describe(message: WatchMessage): String = when (message) {
            is WatchMessage.Frame -> describe(message.frame)
            is WatchMessage.Packet -> describe(message.packet)
            is WatchMessage.Corrupt -> "corrupt: ${message.reason}"
        }
    }
}
