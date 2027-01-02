package sk.simondev.tabula.logic.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Duration

/** The only place that opens a network connection; the build's privacy check refuses any other. */
object TabulaConnection {
    /** The system did not accept the server's certificate, or no secure connection came about. Names nothing. */
    class NotTrusted : IOException("not trusted")

    /**
     * An https connection without cache and device details. No cookies: they need a `CookieHandler`, and nothing installs one.
     * Redirects stay on https, because `HttpURLConnection` never follows one to another protocol.
     * [allowsThisDevice]: also plain http to 127.0.0.1, for the fake Drive of the tests and of debug builds (release builds refuse clear text).
     */
    fun open(url: String, connectSeconds: Int, readSeconds: Int = connectSeconds, allowsThisDevice: Boolean = false): HttpURLConnection {
        val address = URL(url)
        if (address.protocol != "https" && !(allowsThisDevice && address.protocol == "http" && address.host == "127.0.0.1")) throw IOException("not https")
        return (address.openConnection() as HttpURLConnection).apply {
            connectTimeout = connectSeconds * 1000
            readTimeout = readSeconds * 1000
            useCaches = false
            setRequestProperty("User-Agent", "Tabula") // the system's names the device
        }
    }

    /**
     * [exchange] on a new connection, off the caller's thread. [total] and a cancelled caller cut the connection, whatever it waits for. Besides the
     * cancellation only an [IOException] comes out, and none of ours names the address.
     */
    suspend fun <T> use(url: String, seconds: Int, total: Duration, allowsThisDevice: Boolean = false, exchange: CoroutineScope.(HttpURLConnection) -> T): T =
        withContext(Dispatchers.IO) {
            val connection = open(url, seconds, allowsThisDevice = allowsThisDevice)
            val isCut = AtomicBoolean()
            val limit = launch(Dispatchers.Default) { try { delay(total) } finally { isCut.set(true); connection.disconnect() } }
            try {
                val answer = exchange(connection)
                if (isCut.get()) throw IOException("timeout")   // a cut connection can look like the end of the answer
                answer
            } catch (error: IOException) {
                // A connection cut by [total] may fail in any way, also in the middle of the handshake.
                throw if (isCut.get()) IOException("timeout") else if (error is SSLHandshakeException || error is SSLPeerUnverifiedException) NotTrusted() else error
            } catch (error: RuntimeException) {   // Android throws some for strange servers; no message, it could name the address
                throw if (error is CancellationException) error else IOException(error.javaClass.simpleName)
            } finally {
                limit.cancel()
            }
        }
}
