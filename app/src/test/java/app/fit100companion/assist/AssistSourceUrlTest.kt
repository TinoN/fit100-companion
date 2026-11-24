package app.fit100companion.assist

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The GPS assist download address: read from IDO's SDK file, checked, and the anonymous requests
 * for it and for the files. No real address appears here: the project never ships one.
 */
class AssistSourceUrlTest {
    /** A file shaped like IDO's `epo_enum.dart`, with a made-up address. */
    private fun sdkFile(icoeLine: String?) = buildString {
        appendLine("enum EpoType { airoha, icoe }")
        appendLine("class EpoUrl {")
        appendLine("  final String fileName;")
        appendLine("  String getAirohaEPOUrl() =>")
        appendLine("      \"https://airoha.example.com/\$fileName?vendor=X&device_id=\$num\";")
        appendLine()
        if (icoeLine != null) appendLine("  $icoeLine")
        appendLine("}")
    }

    @Test
    fun `the ICOE address is read from its line, without the file name, always over https`() {
        assertEquals("https://assist.example.org/AbC123/", AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"http://assist.example.org/AbC123/\$fileName\";")))
        assertEquals("https://assist.example.org/AbC123/", AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"https://assist.example.org/AbC123/\${fileName}\";")))
        assertEquals("https://assist.example.org/x/", AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() =>\n      'https://assist.example.org/x/\$fileName';")))
    }

    @Test
    fun `a missing, empty or malformed ICOE line gives no address`() {
        assertNull(AssistSourceUrl.extract(sdkFile(null)), "no line at all")
        assertNull(AssistSourceUrl.extract(""), "an empty file")
        assertNull(AssistSourceUrl.extract("<html><body>404: Not Found</body></html>"), "not the SDK file")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"\";")), "an empty value")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"\$fileName\";")), "only the file name")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"https://assist.example.org/x/f1e1G3.pgl\";")), "no file-name placeholder")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"https://assist.example.org/x\$fileName\";")), "no slash before the file name")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"ftp://assist.example.org/x/\$fileName\";")), "not http")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => \"https://assist.example.org/\$base/\$fileName\";")), "another placeholder")
        assertNull(AssistSourceUrl.extract(sdkFile("String getIcoeEPOUrl() => getBase() + fileName;")), "not a quoted value")
    }

    @Test
    fun `an address entered by hand must be an absolute http or https address ending in a slash`() {
        assertEquals("https://assist.example.org/a/", AssistSourceUrl.normalize("  https://assist.example.org/a/ "))
        assertEquals("https://assist.example.org/a/", AssistSourceUrl.normalize("http://assist.example.org/a/"))
        assertEquals("https://assist.example.org:8443/", AssistSourceUrl.normalize("https://assist.example.org:8443/"))
        for (bad in listOf(
            "", "   ", "assist.example.org/a/", "https://assist.example.org/a", "https:///a/", "https://localhost/",
            "file:///sdcard/a/", "javascript:alert(1)/", "https://user:pw@assist.example.org/a/",
            "https://assist.example.org/a/?x=1/", "https://assist.example.org/a b/", "http://assist.example.org:80/a/",
            "https://assist.example.org/" + "a".repeat(600) + "/",
        )) assertNull(AssistSourceUrl.normalize(bad), bad)
    }

    /** A tiny HTTP server on the loopback that answers every request with [status] and [body] and keeps the requests' headers. */
    private class LoopbackServer(private val status: Int, private val body: ByteArray, private val etag: String? = null) {
        private val socket = ServerSocket(0)
        val port = socket.localPort
        val requests = CopyOnWriteArrayList<List<String>>()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    client.use {
                        val reader = BufferedReader(InputStreamReader(it.getInputStream(), Charsets.ISO_8859_1))
                        requests += generateSequence { reader.readLine()?.takeIf { line -> line.isNotEmpty() } }.toList()
                        val head = "HTTP/1.1 $status X\r\nContent-Length: ${body.size}\r\n" + (etag?.let { e -> "ETag: \"$e\"\r\n" } ?: "") + "Connection: close\r\n\r\n"
                        it.getOutputStream().apply {
                            write(head.toByteArray(Charsets.ISO_8859_1))
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }

        val url get() = "http://127.0.0.1:$port/"

        fun userAgents() = requests.map { lines -> lines.firstOrNull { it.startsWith("User-Agent:", ignoreCase = true) } }

        fun close() = socket.close()
    }

    private val servers = mutableListOf<LoopbackServer>()

    private fun serve(status: Int, body: String, etag: String? = null) = LoopbackServer(status, body.toByteArray(), etag).also { servers += it }

    @After
    fun stop() = servers.forEach { it.close() }

    @Test
    fun `reading IDO's SDK finds the address, and sends nothing that names the app`() = runTest {
        val server = serve(200, sdkFile("String getIcoeEPOUrl() => \"http://assist.example.org/AbC123/\$fileName\";"))
        assertEquals(SdkLookup.Found("https://assist.example.org/AbC123/"), GitHubSdkLookup(server.url + "epo_enum.dart").lookup())
        assertEquals(1, server.requests.size)
        assertTrue(server.requests.single().first().startsWith("GET /epo_enum.dart "))
        assertFalse(server.requests.single().any { it.contains("Fit100", ignoreCase = true) }, server.requests.single().toString())
    }

    @Test
    fun `an unreachable host, another HTTP status and a file without the address are told apart`() = runTest {
        val closed = ServerSocket(0).let { val port = it.localPort; it.close(); port }
        assertEquals(SdkLookup.Unreachable, GitHubSdkLookup("http://127.0.0.1:$closed/epo_enum.dart").lookup())
        assertEquals(SdkLookup.Unreachable, GitHubSdkLookup("http://unreachable.invalid/epo_enum.dart").lookup())
        assertEquals(SdkLookup.HttpStatus(404), GitHubSdkLookup(serve(404, "404: Not Found").url).lookup())
        assertEquals(SdkLookup.HttpStatus(503), GitHubSdkLookup(serve(503, "").url).lookup())
        assertEquals(SdkLookup.UnexpectedContent, GitHubSdkLookup(serve(200, sdkFile(null)).url).lookup())
        assertEquals(SdkLookup.UnexpectedContent, GitHubSdkLookup(serve(200, sdkFile("String getIcoeEPOUrl() => \"\";")).url).lookup())
        assertEquals(SdkLookup.UnexpectedContent, GitHubSdkLookup(serve(200, "x".repeat(600 * 1024)).url).lookup(), "far larger than any source file")
    }

    @Test
    fun `the assist files are requested from the set address with no app-naming User-Agent`() = runTest {
        val body = "pgl bytes"
        val server = serve(200, body, etag = AssistFetch.digest("MD5", body.toByteArray()))
        val source = HttpsAssistSource { server.url }
        val fetched = source.fetch("f1e1G3.pgl")
        assertEquals(body, String(fetched.bytes))
        assertEquals("127.0.0.1", source.origin)
        assertTrue(server.requests.single().first().startsWith("GET /f1e1G3.pgl "))
        val agent = server.userAgents().single()
        assertNotNull(agent, "the system's default User-Agent")
        assertFalse(agent.contains("Fit100", ignoreCase = true), agent)
        assertFalse(server.requests.single().any { it.contains("Fit100Companion") })
    }

    @Test
    fun `without a set address no download is attempted`() = runTest {
        assertFailsWith<AssistDownloadException> { HttpsAssistSource { null }.fetch("f1e1G3.pgl") }
        assertFailsWith<AssistDownloadException> { HttpsAssistSource { "" }.fetch("f1e1G3.pgl") }
        assertNull(HttpsAssistSource { null }.origin)
    }
}
