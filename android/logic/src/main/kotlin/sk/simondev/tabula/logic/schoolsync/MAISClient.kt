package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISError
import sk.simondev.tabula.core.mais.MAISRequest
import sk.simondev.tabula.core.mais.MAISResponse
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.support.Data
import sk.simondev.tabula.logic.network.HttpsFetch

// The MAIS transport rules and the sign-in page's policy (docs/specs/SCHOOL_SYNC_MAIS.md, SECURITY_REQUIREMENTS S2–S7). The bytes go through the same
// `EduPageWire` as EduPage (no cookie store, no redirect followed, a body stopped at `maxBytes`); which request follows which answer is decided by the
// core's `MAISTimetableFlow` and `MAISStudentFlow` (the student one checks every request with `MAISStudentAccess.check`). Nothing here logs.

/** Why a MAIS step or refresh did not arrive: the core's `MAISError`s, plus what only the app sees. */
enum class MAISProblem : SchoolRefreshProblem {
    noTimetable, emptyAnswer, pageChanged, nothingOffered, choiceGone, groupNeeded, emptyTimetable, notACalendar, damaged, tooLarge, unavailable, notAllowed,
    sessionExpired, maintenance, notYourData, notSupportedYet,
    /** Offline, a timeout, a dead connection. */
    unreachable,
    /** The data was read but the database refused the change. */
    refused,
    timetableDeleted,
    /** Grades of this connection are in another live timetable: keep syncing there, or sign out with Delete and connect again. */
    connectedElsewhere,
    /** The university signs in on another site, which Tabula does not open (no single sign-on host is listed). */
    otherSignInSite;

    val l10nKey: String
        get() = when (this) {
            unreachable -> "edupage.error.unreachable"
            timetableDeleted -> SchoolSyncError.TimetableDeleted.l10nKey
            connectedElsewhere -> SchoolSyncError.ConnectedElsewhere.l10nKey
            refused, otherSignInSite -> "mais.problem.$name"
            else -> "mais.error.$name"
        }

    /** Automatic refresh stops: only the user can fix these (S5: an ended session is never tried again by itself). */
    override val pausesRefresh: Boolean
        get() = this in setOf(
            sessionExpired, notYourData, choiceGone, groupNeeded, noTimetable, timetableDeleted, notSupportedYet, notAllowed, otherSignInSite, connectedElsewhere,
        )

    /** What the steps and the refresh throw. */
    data class Failed(val problem: MAISProblem) : Exception(problem.name, null, false, false)

    companion object {
        fun of(error: MAISError): MAISProblem = entries.firstOrNull { it.name == error.rawValue } ?: pageChanged

        /** Runs [body], turning the core's errors into [Failed]. */
        inline fun <T> mapping(body: () -> T): T = try { body() } catch (error: MAISError) { throw Failed(of(error)) }
    }
}

/** One university's conversation: its cookies (in memory, S6) and the rules above. [base]: the portal or the student address; only its host is ever asked (S2). */
class MAISClient(val base: String, private val wire: EduPageWire, session: EduPageSecret? = null, private val pause: Duration = 250.milliseconds) {
    private val cookies = sortedMapOf<String, EduPageSecret>()
    /** Requests sent so far. */
    var requestCount = 0
        private set

    init { if (session != null) cookies[sessionCookie] = session }

    /** The current session cookie (the server may renew it). */
    val session: EduPageSecret? get() = cookies[sessionCookie]

    /** Sends one request and hands back the answer as it came (a 3xx with its `Location`, never followed here: S3). Throws [MAISProblem.Failed]. */
    suspend fun send(request: MAISRequest): MAISResponse {
        val url = MAISUniversity.parse(request.url)
        if (!MAISUniversity.isOnHost(url, of = base) || url?.rawFragment != null) throw MAISProblem.Failed(MAISProblem.notAllowed)
        if (requestCount > 0) delay(pause)
        val cookie = if (cookies.isEmpty()) emptyMap() else mapOf("Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value.value}" })
        requestCount += 1
        val answer = try {
            wire.send(EduPageWireRequest(request.url, request.method, request.headers + cookie, request.body), maxBytes)
        } catch (_: HttpsFetch.TooLarge) {
            throw MAISProblem.Failed(MAISProblem.tooLarge)
        } catch (_: IOException) {
            throw MAISProblem.Failed(MAISProblem.unreachable)
        }
        cookies += answer.cookies
        if (answer.body.size > maxBytes) throw MAISProblem.Failed(MAISProblem.tooLarge)
        return MAISResponse(answer.status, request.url, answer.location, Data(answer.body))
    }

    companion object {
        const val maxBytes = 8 * 1024 * 1024
        const val sessionCookie = "JSESSIONID"
    }
}

/** What the sign-in page may do (S7), pure. The web view itself (`:app`) has no script of ours and never reads the form; it only asks these questions. */
object MAISSignInPolicy {
    /** A cookie of the sign-in page. Prints nothing of it. */
    class Cookie(val name: String, val value: String, val domain: String, val path: String, val isSecure: Boolean)

    /** Without "#…" and "?…", which may hold characters `URI` refuses and never change the host or the path. */
    private fun address(url: String?): URI? = url?.substringBefore('#')?.substringBefore('?')?.let(MAISUniversity::parse)

    /**
     * Only https pages on the university's student host; a same-page "#…" part does not matter. Sign-in by another host (single sign-on) would need that host
     * in the core's university list; none is listed yet.
     */
    fun allows(url: String?, university: MAISUniversity): Boolean = MAISUniversity.isOnHost(address(url), of = university.student)

    /** What the web view does with a navigation. */
    enum class Navigation {
        allow,
        /** Not opened, without a word (a frame inside the page, `about:blank`, `mailto:`). */
        ignore,
        /** A link the student tapped to another site (footer, vendor): not opened, with a short neutral line. */
        linkElsewhere,
        /** The sign-in itself went to another host (a redirect, the form): `otherSignInSite`. */
        signInElsewhere,
    }

    fun navigation(to: String?, isMainFrame: Boolean, isLinkTap: Boolean, university: MAISUniversity): Navigation =
        navigation(to, allows(to, university), isMainFrame, isLinkTap)

    internal fun navigation(to: String?, isAllowed: Boolean, isMainFrame: Boolean, isLinkTap: Boolean): Navigation {
        if (isAllowed) return Navigation.allow
        val scheme = to?.substringBefore(':')?.lowercase()
        if (!isMainFrame || scheme != "https" && scheme != "http") return Navigation.ignore
        return if (isLinkTap) Navigation.linkElsewhere else Navigation.signInElsewhere
    }

    /**
     * A request of the page before it goes ([isAllowed]: to a listed host). From other hosts the page gets what it is made of, as in a browser (styles, scripts,
     * pictures over https); never a page of theirs, a frame, or something that is sent there.
     */
    fun blocks(url: String, isAllowed: Boolean, isMainFrame: Boolean, method: String, headers: Map<String, String>): Boolean = when {
        isAllowed -> false
        isMainFrame -> true
        else -> when (url.substringBefore(':').lowercase()) {
            "data", "blob" -> false
            "https" -> method != "GET" || headers.any { (name, value) -> name.equals("Accept", ignoreCase = true) && "text/html" in value.lowercase() }
            else -> true
        }
    }

    /** A page the web view finished loading after which the cookie is worth a try: the student pages, not the sign-in page. */
    fun mayBeSignedIn(url: String?, university: MAISUniversity): Boolean {
        if (!allows(url, university)) return false
        val path = address(url)!!.path.orEmpty().lowercase()
        return path.startsWith(studentPath(university).lowercase()) && !path.endsWith("/login.mais") && "/login/" !in path
    }

    /** The student address's path, with a "/" at the end. */
    private fun studentPath(university: MAISUniversity) = MAISUniversity.parse(university.student!!)!!.path.removeSuffix("/") + "/"

    /**
     * The session cookie of exactly the student host (no parent domain, no other host), secure, for the student path; null when there is none or two
     * different ones.
     */
    fun session(cookies: List<Cookie>, university: MAISUniversity): EduPageSecret? {
        val host = university.student?.let(MAISUniversity::parse)?.host ?: return null
        val path = studentPath(university)
        return cookies.filter {
            it.name == MAISClient.sessionCookie && it.domain.equals(host, ignoreCase = true) && it.isSecure && it.value.isNotEmpty() &&
                path.startsWith(it.path.removeSuffix("/") + "/")
        }.map { it.value }.distinct().singleOrNull()?.let(::EduPageSecret)
    }

    /** The values of the cookie [name] in "name=value; …". */
    internal fun values(name: String, cookies: String?): List<String> =
        cookies.orEmpty().split(';').map { it.trim() }.filter { it.substringBefore('=') == name }.map { it.substringAfter('=', "") }

    /**
     * The session cookies of Android's store, which only answers "name=value; …" for an address ([store]; it sends nothing). Those of the student address fit its
     * host and path. One that a subdomain would get too has a `Domain`, one that plain http would get is not `Secure`: [session] refuses both.
     */
    fun cookies(university: MAISUniversity, store: (address: String) -> String?): List<Cookie> {
        val host = university.student?.let(MAISUniversity::parse)?.host ?: return emptyList()
        val path = studentPath(university)
        fun values(address: String) = values(MAISClient.sessionCookie, store(address))
        val shared = values("https://tabula-check.$host$path")
        val plain = values("http://$host$path")
        return values("https://$host$path").map { Cookie(MAISClient.sessionCookie, it, if (it in shared) ".$host" else host, path, isSecure = it !in plain) }
    }
}
