package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageRequest
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.TabulaConnection
import sk.simondev.tabula.logic.network.readAtMost
import java.io.IOException
import java.net.HttpCookie
import java.net.URI
import java.net.URISyntaxException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// The EduPage transport rules (docs/specs/SCHOOL_SYNC.md §5, SECURITY_REQUIREMENTS S2–S6). The wire only sends bytes: no cookie store or cache, no
// redirect followed, a body stopped at `maxBytes`. Everything else is decided in `EduPageClient`:
// - only `EduPageRequest`s go out (S4), and only to an address the school `owns` (S2);
// - a redirect is followed only to an address the school owns, as a GET without body, at most twice; another host is never asked (S3), so no
//   password, cookie or token can leave the school's host;
// - cookies are kept per client (one per connection or sign-in), in memory, as `EduPageSecret` (S6, S12);
// - a dead session (a redirect to the login page, `notlogged`) is `SessionExpired`: the caller asks to sign in again (S5);
// - one request at a time: callers await each request, and a short pause keeps the school's server calm (S5).
// Nothing here logs.

/** What the wire sends: a request the client or the website lookup built. Prints without query, headers and body. */
class EduPageWireRequest internal constructor(
    val url: String, val method: String = "GET", val headers: Map<String, String> = emptyMap(), val body: ByteArray? = null,
) {
    override fun toString(): String = "$method ${url.substringAfter("://").substringBefore('?').let { "/" + it.substringAfter('/', "") }}"
}

/** What the wire got back. [cookies]: the `Set-Cookie` values for the requested host, by name. [headers]: the other response headers. Prints nothing of them. */
class EduPageAnswer(
    val status: Int, val location: String? = null, val cookies: Map<String, EduPageSecret> = emptyMap(), val body: ByteArray = ByteArray(0),
    val headers: Map<String, String> = emptyMap(),
)

/** Sends bytes and nothing else. Throws [HttpsFetch.TooLarge] for a body over `maxBytes`, another [IOException] for every other failure. */
fun interface EduPageWire {
    suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer
}

/** The network: 15 s to connect and to read, 30 s in all. [allowsThisDevice] and [total]: for the tests. */
class EduPageHttpsWire(private val allowsThisDevice: Boolean = false, private val total: Duration = 30.seconds) : EduPageWire {
    override suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer = TabulaConnection.use(request.url, 15, total, allowsThisDevice) { connection ->
        connection.instanceFollowRedirects = false
        connection.requestMethod = request.method
        for ((name, value) in request.headers) connection.setRequestProperty(name, value)
        if (request.body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(request.body.size)   // also: the system cannot send a password a second time by itself
            connection.outputStream.use { it.write(request.body) }
        }
        val status = connection.responseCode
        var body = ByteArray(0)
        if (status in 200..299) {
            if (connection.contentLengthLong > maxBytes) throw HttpsFetch.TooLarge()
            body = connection.inputStream.use { it.readAtMost(maxBytes + 1) { ensureActive() } }
            if (body.size > maxBytes) throw HttpsFetch.TooLarge()
        }
        val cookies = connection.headerFields.filterKeys { it.equals("Set-Cookie", ignoreCase = true) }.values.flatten().flatMap(::cookies)
        val host = connection.url.host
        EduPageAnswer(
            status, connection.getHeaderField("Location"),
            cookies.filter { it.isFor(host) }.associate { it.name to EduPageSecret(it.value) }, body,
            connection.headerFields.filterKeys { it != null && !it.equals("Set-Cookie", ignoreCase = true) }.mapValues { it.value.last() },
        )
    }

    private fun cookies(header: String): List<HttpCookie> = try { HttpCookie.parse(header) } catch (_: IllegalArgumentException) { emptyList() }

    /** The client sends its cookies only to the host that set them; one meant for another host is dropped. */
    private fun HttpCookie.isFor(host: String): Boolean =
        domain?.removePrefix(".").let { it.isNullOrEmpty() || host.equals(it, ignoreCase = true) || host.endsWith(".$it", ignoreCase = true) }
}

/** Where a redirect from [url] to [location] leads; null when that is no address. */
internal fun redirectTarget(location: String?, url: String): URI? = try { location?.let { URI(url).resolve(URI(it)) } } catch (_: URISyntaxException) { null }

/**
 * One school's conversation: its cookies and the rules above. [session]: a signed-in session (from the secret store or a sign-in); null reads only
 * what the school publishes. One caller at a time.
 */
class EduPageClient(val school: EduPageSchool, private val wire: EduPageWire, session: EduPageSecret? = null, private val pause: Duration = 250.milliseconds) {
    private val cookies = sortedMapOf<String, EduPageSecret>()
    /** Signed in: a redirect to the login page means the session ended. */
    private var isSignedIn = session != null
    /** Requests sent so far. */
    var requestCount = 0
        private set

    init { if (session != null) cookies[sessionCookie] = session }

    /** The current session cookie (for the secret store after a sign-in). */
    val session: EduPageSecret? get() = cookies[sessionCookie]

    /**
     * A sign-in step answered: its session (when the answer names one; else the cookie it set stays) and, from now on, a dead session is
     * reported as `SessionExpired`.
     */
    fun signedIn(session: EduPageSecret?) {
        if (session != null) cookies[sessionCookie] = session
        isSignedIn = true
    }

    /** Sends [request] and returns the body of the 200 answer. Throws [EduPageError]. */
    suspend fun send(request: EduPageRequest): ByteArray {
        val isFirstContact = request == EduPageRequest.timetablePage
        var url = request.url(school)
        var method = request.method.name
        var headers = request.headers
        var body = request.body?.bytes
        for (hop in 0..2) {
            // S2: also for the first address (a path can never move the host, but the check costs nothing).
            if (!school.owns(url)) throw EduPageError.Unreadable
            if (requestCount > 0) delay(pause)
            val cookie = if (cookies.isEmpty()) emptyMap() else mapOf("Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value.value}" })
            requestCount += 1
            val answer = try {
                wire.send(EduPageWireRequest(url, method, headers + cookie, body), maxBytes)
            } catch (_: HttpsFetch.TooLarge) {
                throw EduPageError.TooLarge
            } catch (_: IOException) {
                // Also a name that does not resolve: EduPage answers 404 for unknown schools, so that is the phone's network.
                throw EduPageError.Unreachable
            }
            cookies += answer.cookies
            if (answer.body.size > maxBytes) throw EduPageError.TooLarge
            // Without a session a login page is just a page (a private school's timetable list says `asklogin` itself).
            if (isSignedIn && EduPageSignIn.isSignedOut(answer.status, answer.location, answer.body)) throw EduPageError.SessionExpired
            if (answer.status in 300..399) {
                // S3: the target is asked only when it is on the school's own host; never with the body.
                val target = redirectTarget(answer.location, url)?.toString()
                if (hop == 2 || target == null || !school.owns(target)) throw if (isFirstContact) EduPageError.SchoolNotFound else EduPageError.Unreadable
                url = target
                method = "GET"
                headers = emptyMap()
                body = null
                continue
            }
            when (answer.status) {
                200 -> return answer.body
                404 -> throw if (isFirstContact) EduPageError.SchoolNotFound else EduPageError.Unreadable
                408, 429, in 500..599 -> throw EduPageError.Unreachable
                else -> throw EduPageError.Unreadable
            }
        }
        throw EduPageError.Unreadable
    }

    /** Sends the requests one after the other. */
    suspend fun send(requests: List<EduPageRequest>): List<ByteArray> = requests.map { send(it) }

    companion object {
        const val maxBytes = 8 * 1024 * 1024
        /** The session cookie of EduPage. */
        const val sessionCookie = "PHPSESSID"
    }
}
