package sk.simondev.tabula.logic.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One GET over HTTPS for the holiday lookup and calendar links. Links can be private: nothing here logs or keeps a URL. */
object HttpsFetch {
    class TooLarge : IOException("too large")

    /** A conditional answer: [status] 200 with [data], or another status with no body read. */
    class Answer(val status: Int, val data: ByteArray, val etag: String?, val lastModified: String?)

    private const val timeoutSeconds = 15
    private val total = 30.seconds

    /** The body of a 200 answer of at most [maxBytes]; [TooLarge] when it is larger, another [IOException] for every other failure. */
    suspend fun data(url: String, maxBytes: Int): ByteArray {
        val answer = get(url, maxBytes = maxBytes)
        if (answer.status != 200) throw IOException("status ${answer.status}")
        return answer.data
    }

    /**
     * A GET with `If-None-Match` / `If-Modified-Since` when given. Only a 200 body is read. Redirects are followed from https to https, also to
     * another host (CALENDAR_LINKS §3: the request carries no password, cookie or token); any other arrives as its 3xx answer. [total] and a
     * cancelled caller cut the connection, redirects included. [allowsThisDevice] and [total]: for the tests.
     */
    suspend fun get(
        url: String, etag: String? = null, lastModified: String? = null, maxBytes: Int, allowsThisDevice: Boolean = false, total: Duration = this.total,
    ): Answer = withContext(Dispatchers.IO) {
        val connection = TabulaConnection.open(url, timeoutSeconds, allowsThisDevice = allowsThisDevice)
        val isCut = AtomicBoolean()
        val limit = launch(Dispatchers.Default) { try { delay(total) } finally { isCut.set(true); connection.disconnect() } }
        try {
            if (etag != null) connection.setRequestProperty("If-None-Match", etag)
            if (lastModified != null) connection.setRequestProperty("If-Modified-Since", lastModified)
            val status = connection.responseCode
            if (status != 200) return@withContext Answer(status, ByteArray(0), null, null)
            if (connection.contentLengthLong > maxBytes) throw TooLarge()
            val data = connection.inputStream.use { it.readAtMost(maxBytes + 1) { ensureActive() } }
            if (data.size > maxBytes) throw TooLarge()
            if (isCut.get()) throw IOException("timeout")   // a cut connection can look like the end of the answer
            Answer(status, data, validator(connection.getHeaderField("ETag")), validator(connection.getHeaderField("Last-Modified")))
        } catch (error: RuntimeException) {   // Android throws some for strange servers; no message, it could name the address
            throw if (error is CancellationException) error else IOException(error.javaClass.simpleName)
        } finally {
            limit.cancel()
        }
    }

    /** A validator is sent back in a header, where other characters are refused. */
    private fun validator(value: String?): String? = value?.takeIf { it.length <= 1024 && it.all { character -> character in ' '..'~' } }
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
