package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.TabulaConnection
import sk.simondev.tabula.logic.network.readAtMost
import java.io.IOException
import java.net.InetAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The network of Bakaláři: the GET of one [BakalariRequest] with its own headers, 15 s to connect and to read, 30 s in all, no redirect followed, no
 * cookies, no cache, the system's certificate checks, receiving stopped at the request's `maxBytes`. Never logs.
 *
 * Before sending, the host is resolved (at most [lookUpLimit]): a lookup that fails, finds nothing or takes longer sends nothing, and one private or
 * local address among the found ones refuses the request ([BakalariLocalAddress]).
 * Not covered: the connection resolves the name again itself, so a name that answers differently a moment later (DNS rebinding) is not caught; the
 * server would still need a valid certificate for that public name. A proxy or VPN of the phone resolves on its own side.
 *
 * [total], [lookUpLimit], [resolve] and [testServer] (a server on this computer that stands in for the school; release builds refuse clear text): for the tests.
 */
class BakalariHttpsWire internal constructor(
    private val total: Duration, private val lookUpLimit: Duration, private val testServer: String?, private val resolve: (String) -> List<ByteArray>,
) : BakalariWire {
    constructor() : this(30.seconds, 5.seconds, null, { host -> InetAddress.getAllByName(host).map { it.address } })

    override suspend fun send(request: BakalariRequest): BakalariAnswer {
        val resolved = lookUp(request.host)
        if (resolved.isNullOrEmpty()) throw IOException("no address")
        if (!BakalariClient.mayConnect(resolved)) throw BakalariLocalAddress()
        val address = if (testServer == null) request.url else testServer + request.url.removePrefix("https://${request.host}")
        return TabulaConnection.use(address, 15, total, allowsThisDevice = testServer != null) { connection ->
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            for ((name, value) in request.headers) connection.setRequestProperty(name, value)
            val status = connection.responseCode
            var body = ByteArray(0)
            if (status in 200..299) {
                if (connection.contentLengthLong > request.maxBytes) throw HttpsFetch.TooLarge()
                body = connection.inputStream.use { it.readAtMost(request.maxBytes + 1) { ensureActive() } }
                if (body.size > request.maxBytes) throw HttpsFetch.TooLarge()
            }
            BakalariAnswer(status, connection.getHeaderField("Location"), body)
        }
    }

    /** Null when the lookup failed or took too long. Android cannot stop a lookup, so it runs on its own; the limit and a cancelled caller end only the wait. */
    private suspend fun lookUp(host: String): List<ByteArray>? {
        val found = CompletableDeferred<List<ByteArray>?>()
        lookUps.launch { found.complete(try { resolve(host) } catch (_: IOException) { null } catch (_: RuntimeException) { null }) }
        return withTimeoutOrNull(lookUpLimit) { found.await() }
    }

    private companion object {
        val lookUps = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
