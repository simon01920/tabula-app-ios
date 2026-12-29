package sk.simondev.tabula.environment

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** One GET over HTTPS for the holiday lookup and calendar links. Links can be private: nothing here logs or keeps a URL. */
object HttpsFetch {
    class TooLarge : IOException("too large")

    private const val timeoutSeconds = 15
    private const val totalSeconds = 30L

    /** The body of a 200 answer of at most [maxBytes]; [TooLarge] when it is larger, another [IOException] for every other failure. */
    suspend fun data(url: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + totalSeconds * 1_000_000_000
        val connection = connection(url, timeoutSeconds) as? HttpsURLConnection ?: throw IOException("not https")
        try {
            // Redirects are followed only from https to https; any other arrives here as its 3xx answer.
            if (connection.responseCode != 200) throw IOException("status ${connection.responseCode}")
            if (connection.contentLengthLong > maxBytes) throw TooLarge()
            connection.inputStream.use { input ->
                input.readAtMost(maxBytes + 1) {
                    ensureActive()
                    if (System.nanoTime() > deadline) throw SocketTimeoutException()
                }
            }.also { if (it.size > maxBytes) throw TooLarge() }
        } finally {
            connection.disconnect()
        }
    }

    /** A connection without cache and device details (cookies need a handler, which the app never installs). */
    fun connection(url: String, timeoutSeconds: Int): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = timeoutSeconds * 1000
        readTimeout = timeoutSeconds * 1000
        useCaches = false
        setRequestProperty("User-Agent", "Tabula") // the system's names the device
    }
}

/** Up to [count] bytes (`readNBytes` exists only from Android 13). [onChunk] runs before each read. */
fun InputStream.readAtMost(count: Int, onChunk: () -> Unit = {}): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (result.size() < count) {
        onChunk()
        val read = read(buffer, 0, minOf(buffer.size, count - result.size()))
        if (read < 0) break
        result.write(buffer, 0, read)
    }
    return result.toByteArray()
}
