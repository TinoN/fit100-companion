package app.fit100companion.assist

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * The download address of the GPS assist files. The app never ships it: the user's settings hold
 * it, read on one tap from the watch maker IDO's own public SDK on GitHub ([GitHubSdkLookup]) or
 * entered by hand.
 */
object AssistSourceUrl {
    /** IDO's public SDK file that names the ICOE download path in its `getIcoeEPOUrl()`. */
    const val SDK_FILE_URL =
        "https://raw.githubusercontent.com/idoosmart/Flutter_Demo/master/ido_sdk_flutter/ido_sdk/protocol_sdk/protocol_lib/lib/src/sub_modules/epo/private/epo_enum.dart"

    /** `getIcoeEPOUrl() => "<base>$fileName";`, also with `${fileName}`, single quotes, or the value on the next line. */
    private val ICOE_LINE = Regex("""getIcoeEPOUrl\s*\(\s*\)\s*=>\s*(["'])([^"'\r\n]*)\1""")
    private val FILE_NAME_PLACEHOLDER = Regex("""\$(\{fileName\}|fileName)$""")

    /** Longer than any download path could plausibly be. */
    private const val MAX_LENGTH = 512

    /**
     * The ICOE base address in the text of IDO's SDK file, with its file-name placeholder removed,
     * as [normalize] makes it; null when the line is missing or its value is not such an address.
     */
    fun extract(sdkFile: String): String? {
        val value = ICOE_LINE.find(sdkFile)?.groupValues?.get(2) ?: return null
        if (!FILE_NAME_PLACEHOLDER.containsMatchIn(value)) return null
        return normalize(value.replace(FILE_NAME_PLACEHOLDER, ""))
    }

    /**
     * [text] as a usable base address: an absolute http or https address with a host, ending in
     * `/`, without user name, query or fragment. The app always downloads over HTTPS, so `http://`
     * becomes `https://` (IDO's SDK writes it with `http://`; the server answers on both).
     * Null when [text] is not such an address.
     */
    fun normalize(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH || !trimmed.endsWith("/")) return null
        if (trimmed.any { it.isWhitespace() || it == '$' || it == '\\' || it.code < 0x21 || it.code > 0x7E }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrEmpty() || !uri.host.contains('.') || uri.rawUserInfo != null) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        // An http address with its own port would mean another port under https.
        if (scheme == "http" && uri.port != -1) return null
        return "https" + trimmed.substring(scheme.length)
    }
}

/** What reading the address from IDO's SDK came to. */
sealed interface SdkLookup {
    data class Found(val baseUrl: String) : SdkLookup

    /** No network, or GitHub could not be reached. */
    data object Unreachable : SdkLookup

    /** GitHub answered, but with [code] instead of the file. */
    data class HttpStatus(val code: Int) : SdkLookup

    /** The file came, but holds no usable `getIcoeEPOUrl()` address. */
    data object UnexpectedContent : SdkLookup
}

/** Reads the address from IDO's SDK: [GitHubSdkLookup] in the app, a fake in tests. */
fun interface AssistSourceLookup {
    /** Never throws, apart from cancellation. */
    suspend fun lookup(): SdkLookup
}

/**
 * Downloads IDO's SDK file from [fileUrl] and extracts the address. The request sends nothing
 * about the app, the user or the watch: the system's default User-Agent, no cookies, no caches.
 */
class GitHubSdkLookup(private val fileUrl: String = AssistSourceUrl.SDK_FILE_URL) : AssistSourceLookup {
    override suspend fun lookup(): SdkLookup = withContext(Dispatchers.IO) {
        val connection = try {
            URL(fileUrl).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return@withContext SdkLookup.Unreachable
        }
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.useCaches = false
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return@withContext SdkLookup.HttpStatus(code)
            val bytes = connection.inputStream.use { readAtMost(it) } ?: return@withContext SdkLookup.UnexpectedContent
            AssistSourceUrl.extract(String(bytes, Charsets.UTF_8))?.let { SdkLookup.Found(it) } ?: SdkLookup.UnexpectedContent
        } catch (e: IOException) {
            SdkLookup.Unreachable
        } catch (e: RuntimeException) {
            // A malformed answer the HTTP stack itself refuses (no status line, a bad header).
            SdkLookup.Unreachable
        } finally {
            connection.disconnect()
        }
    }

    /** The whole body, or null when it is larger than any SDK source file. */
    private fun readAtMost(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
            if (out.size() > MAX_FILE_SIZE) return null
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 20_000
        const val MAX_FILE_SIZE = 512 * 1024
    }
}
