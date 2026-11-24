package app.fit100companion.assist

import app.fit100companion.protocol.assist.EpoContainer
import app.fit100companion.protocol.assist.IcoeAssist
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Fetching and checking the prediction files, the cadence policy, and the store on disk. */
class AssistDataTest {
    private val now = 1_795_078_000_000L

    /** A synthetic `.pgl` file generated [ageMillis] before [now], [size] bytes long. */
    private fun pgl(ageMillis: Long, size: Int = 300, fill: Int = 7): ByteArray {
        val seconds = (now - ageMillis) / 1000
        return byteArrayOf(1, 0) + ByteArray(4) { (seconds ushr (8 * (3 - it))).toByte() } + ByteArray(size - 6) { (it * fill).toByte() }
    }

    private fun md5(bytes: ByteArray) = AssistFetch.digest("MD5", bytes)

    /** A server holding [files]; each is handed out with its MD5 as the ETag unless [etags] says otherwise. */
    private class Server(val files: Map<String, ByteArray>, val etags: Map<String, String?> = emptyMap()) : AssistSource {
        val asked = mutableListOf<String>()
        override suspend fun fetch(name: String): FetchedFile {
            asked += name
            val bytes = files[name] ?: throw AssistDownloadException("$name: the server answered HTTP 404")
            val etag = if (name in etags) etags[name] else "\"${AssistFetch.digest("MD5", bytes)}\""
            return FetchedFile(name, bytes, etag)
        }
    }

    private fun server(vararg ages: Long, etags: Map<String, String?> = emptyMap()) =
        Server(IcoeAssist.FILES.zip(ages.toList()).mapIndexed { i, (name, age) -> name to pgl(age, 300 + i, fill = 3 + i) }.toMap(), etags)

    @Test
    fun `the four files are checked against the server's MD5 and merged in IDO's order`() = runTest {
        val source = server(10.minutes.inWholeMilliseconds, 12.minutes.inWholeMilliseconds, 11.minutes.inWholeMilliseconds, 10.minutes.inWholeMilliseconds)
        val notes = mutableListOf<String>()
        val bundle = AssistFetch.fetch(source, now, notes::add)

        assertEquals(IcoeAssist.FILES, source.asked)
        val entries = EpoContainer.entries(bundle.container)
        assertEquals(IcoeAssist.FILES, entries.map { it.name })
        for (entry in entries) {
            assertContentEquals(source.files[entry.name], bundle.container.copyOfRange(entry.offset, entry.offset + entry.size), "${entry.name} is carried unchanged")
        }
        assertEquals(now - 12.minutes.inWholeMilliseconds, bundle.generatedAtMillis, "validity counts from the oldest file")
        assertEquals(IcoeAssist.FILES.map { md5(source.files.getValue(it)) }, bundle.files.map { it.md5 })
        assertTrue(notes.any { it.startsWith("merged EPO.DAT") })
    }

    @Test
    fun `a file without a checksum, with a wrong one, not a pgl file, or already expired is refused`() = runTest {
        val fresh = 10.minutes.inWholeMilliseconds
        val first = IcoeAssist.FILES.first()
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(server(fresh, fresh, fresh, fresh, etags = mapOf(first to null)), now) }
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(server(fresh, fresh, fresh, fresh, etags = mapOf(first to "\"abc-12\"")), now) }
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(server(fresh, fresh, fresh, fresh, etags = mapOf(first to "\"" + "0".repeat(32) + "\"")), now) }
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(server(fresh, fresh, 3.days.inWholeMilliseconds + 1, fresh), now) }
        val notPgl = ByteArray(300) { 9 }
        val broken = Server(IcoeAssist.FILES.associateWith { notPgl })
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(broken, now) }
        assertFailsWith<AssistDownloadException> { AssistFetch.fetch(Server(emptyMap()), now) }
    }

    private fun pushed(daysAgo: Double, generatedDaysAgo: Double = daysAgo, idle: Int? = 0) = AssistSuccess(
        atMillis = now - (daysAgo * 86_400_000).toLong(),
        generatedAtMillis = now - (generatedDaysAgo * 86_400_000).toLong(),
        idleGpsState = idle,
    )

    @Test
    fun `status follows the three days from generation, due in the last day`() {
        assertEquals(AssistStatus.NEVER, AssistPolicy.status(AssistRecord(), now))
        assertEquals(AssistStatus.CURRENT, AssistPolicy.status(AssistRecord(lastSuccess = pushed(1.0)), now))
        assertEquals(AssistStatus.EXPIRING, AssistPolicy.status(AssistRecord(lastSuccess = pushed(2.5)), now))
        assertEquals(AssistStatus.EXPIRED, AssistPolicy.status(AssistRecord(lastSuccess = pushed(3.0)), now))
        assertEquals(now + 2.days.inWholeMilliseconds, AssistPolicy.validUntilMillis(AssistRecord(lastSuccess = pushed(1.0))))
    }

    @Test
    fun `by hand at most once a day after a success, any time after a failure`() {
        assertTrue(AssistPolicy.manualReady(AssistRecord(), now))
        val recent = AssistRecord(lastSuccess = pushed(0.5))
        assertFalse(AssistPolicy.manualReady(recent, now))
        assertEquals(recent.lastSuccess!!.atMillis + 1.days.inWholeMilliseconds, AssistPolicy.nextManualMillis(recent, now))
        assertTrue(AssistPolicy.manualReady(AssistRecord(lastSuccess = pushed(1.0)), now))
        val failed = AssistRecord(lastAttempt = AssistAttempt(now - 60_000, manual = true, outcome = "NO_NOTICE"))
        assertTrue(AssistPolicy.manualReady(failed, now), "a failed try never blocks the user's next one")
    }

    @Test
    fun `a cached download is used while fresh`() {
        val cached = CachedAssist(now - 1.hours.inWholeMilliseconds, now - 2.hours.inWholeMilliseconds, 100, "x", emptyList())
        assertTrue(AssistPolicy.needsDownload(AssistRecord(), now))
        assertFalse(AssistPolicy.needsDownload(AssistRecord(cached = cached), now))
        assertTrue(AssistPolicy.needsDownload(AssistRecord(cached = cached.copy(generatedAtMillis = now - 7.hours.inWholeMilliseconds)), now))
    }

    @Test
    fun `the store keeps the record, the file and the log across restarts`() {
        val dir = Files.createTempDirectory("agps").toFile()
        try {
            val store = FileAssistStore(File(dir, "agps"))
            assertEquals(AssistRecord(), store.load())
            assertNull(store.loadFile())
            val record = AssistRecord(lastSuccess = pushed(1.0), lastAttempt = AssistAttempt(now, true, "SUCCESS", 5, 5))
            store.save(record)
            store.saveFile(byteArrayOf(1, 2, 3))
            store.saveLog("log")
            val again = FileAssistStore(File(dir, "agps"))
            assertEquals(record, again.load())
            assertContentEquals(byteArrayOf(1, 2, 3), again.loadFile())
            assertEquals("log", again.loadLog())
            File(File(dir, "agps"), "assist.json").writeText("{not json")
            assertEquals(AssistRecord(), FileAssistStore(File(dir, "agps")).load(), "a damaged record starts over")
        } finally {
            dir.deleteRecursively()
        }
    }
}
