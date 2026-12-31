package sk.simondev.tabula.environment

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import sk.simondev.tabula.logic.network.TabulaConnection
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException

/** One GET over HTTPS for the holiday lookup and calendar links. Links can be private: nothing here logs or keeps a URL. */
object HttpsFetch {
    class TooLarge : IOException("too large")

    private const val timeoutSeconds = 15
    private const val totalSeconds = 30L

    /** The body of a 200 answer of at most [maxBytes]; [TooLarge] when it is larger, another [IOException] for every other failure. */
    suspend fun data(url: String, maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + totalSeconds * 1_000_000_000
        val connection = TabulaConnection.open(url, timeoutSeconds)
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
