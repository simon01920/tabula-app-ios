package sk.simondev.tabula.core.ais

import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.time.Instant
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.support.*

// Request values for the fixed read-only list (SCHOOL_SYNC_AIS.md §3), the check that refuses every other address, the answer as the
// transport hands it back, and pacing as pure state. No networking here. Both products have plain GET addresses that change state
// (ais-euba guard.js: `slavnosti/odhlasit`, `termin/{id}/student/{zl}` with DELETE in ais2-exam-watcher; UIS: `posta/slozka.pl?fid=` in
// ais-mobile, `email.pl` marks mail read), so the list names exact addresses and never refuses by method alone.

/** One HTTP request to the university's host, without any networking. It prints no cookie, header or query (UIS: the student number). */
class AISRequest internal constructor(
    /** Which read of the fixed list this is (also the pacing class). */
    val kind: Kind,
    val method: Method,
    university: AISUniversity,
    pathAndQuery: String,
    /** Complete header set, cookie included (the transport adds nothing and stores no cookie). */
    val headers: Map<String, String>,
) {
    enum class Method { GET, POST }

    enum class Kind {
        /** AiS2 `/ais/apps/student/sk/main.js`: public, holds the fixed header of the token hand-over. */
        mainScript,
        /** AiS2 `POST /ais/rest/apps/get-access-token` → response header `AISAuth`. */
        accessToken,
        /** AiS2 studies and enrolment sheets. */
        studies,
        /** The weekly timetable (both products). */
        timetable,
        /** UIS dated lessons and days off for a date range. */
        datedTimetable,
        grades,
        exams,
        /** AiS2 term dates (`upozornenia`); decoded later. */
        termDates,
        /** UIS `/auth/`: proves the session and carries the student number link. */
        home,
    }

    val url: String = "https://" + university.host + pathAndQuery

    init { if (AISAllowList.check(method, url, university) != kind) throw AISError.NotAllowed }

    private val host = university.host

    override fun toString(): String = "AISRequest($kind, $method $host)"

    internal companion object {
        /** `Cookie` header for a session cookie value; refuses values that could split a header (RFC 6265 cookie-octets only). */
        fun cookieHeader(name: String, value: String): Map<String, String> {
            if (value.length !in 1..4096 || !value.all(::isCookieOctet)) throw AISError.NotAllowed
            return mapOf("Cookie" to "$name=$value")
        }

        fun isCookieOctet(c: Char): Boolean = c in '!'..'~' && c !in "\",;\\"

        /** A header value that cannot break the request: printable ASCII, no CR/LF, bounded. */
        fun isSafeHeaderValue(value: String): Boolean = value.length in 1..1024 && value.all { it in ' '..'~' }
    }
}

/** The fixed read-only list. The app's transport checks every request against it before sending and refuses every redirect. */
object AISAllowList {
    /**
     * The kind of an allowed read, or throws `NotAllowed`. Only `https://<the university's host>/` written exactly so (no user, port, empty
     * port, escaped or look-alike host), no fragment, no percent escapes in the path (so `znamky/..%2F..%2Frozvrh-odhlasit/9` cannot pass
     * as a grades read), exact paths and queries.
     */
    fun check(method: AISRequest.Method, url: String, university: AISUniversity): AISRequest.Kind {
        val parts = try { URI(url) } catch (_: URISyntaxException) { throw AISError.NotAllowed }
        if (!url.startsWith("https://${university.host}/") || parts.rawAuthority != university.host || parts.rawFragment != null || '%' in parts.rawPath) {
            throw AISError.NotAllowed
        }
        return when (university.product) {
            AISProduct.ais2 -> ais2Kind(method, parts.rawPath, parts.rawQuery)
            AISProduct.uis -> uisKind(method, parts.rawPath, parts.rawQuery)
        } ?: throw AISError.NotAllowed
    }

    internal const val ais2Rest = "/ais/rest/"
    internal const val ais2Subjects = "/ais/rest/portal/student-predmety/"

    private fun ais2Kind(method: AISRequest.Method, path: String, query: String?): AISRequest.Kind? {
        if (query == null) return when {
            method == AISRequest.Method.GET && path == "/ais/apps/student/sk/main.js" -> AISRequest.Kind.mainScript
            method == AISRequest.Method.POST && path == "/ais/rest/apps/get-access-token" -> AISRequest.Kind.accessToken
            else -> null
        }
        if (method != AISRequest.Method.GET || query != "lng=SK") return null
        if (path == ais2Subjects + "studia") return AISRequest.Kind.studies
        if (path == ais2Rest + "apps/rozvrh/data") return AISRequest.Kind.timetable
        if (!path.startsWith(ais2Subjects)) return null
        val rest = path.removePrefix(ais2Subjects).split('/')
        return when {
            rest.size == 2 && rest[0] == "znamky" && isSheetID(rest[1]) -> AISRequest.Kind.grades
            rest.size == 2 && rest[0] == "upozornenia" && isSheetID(rest[1]) -> AISRequest.Kind.termDates
            rest.size == 3 && rest[0] == "skusky" && isSheetID(rest[1]) && rest[2] == "v2" -> AISRequest.Kind.exams
            else -> null
        }
    }

    private fun uisKind(method: AISRequest.Method, path: String, query: String?): AISRequest.Kind? {
        if (method != AISRequest.Method.GET) return null
        if (path == "/auth/") return AISRequest.Kind.home.takeIf { query == null || query.startsWith("lang=") && isLanguage(query.drop(5)) }
        if (path != "/auth/katalog/rozvrhy_view.pl" || query == null) return null
        // UIS separates parameters with ';'. Every name once, and only these.
        val values = HashMap<String, String>()
        for (pair in query.split(';')) {
            if ('=' !in pair || values.put(pair.substringBefore('='), pair.substringAfter('=')) != null) return null
        }
        if (!isStudentNumber(values["rozvrh_student"].orEmpty()) || values["zobraz"] != "1" || values["format"] != "json" || !isLanguage(values["lang"].orEmpty())) return null
        if (values.size == 4) return AISRequest.Kind.timetable
        val isDated = values.size == 7 && values["typ_vypisu"] == "konani" && listOf("konani_od", "konani_do").all { UISDate.parse(values[it].orEmpty()) != null }
        return if (isDated) AISRequest.Kind.datedTimetable else null
    }

    /** An AiS2 enrolment sheet ID as a path part. */
    internal fun isSheetID(text: String): Boolean =
        text.length in 1..40 && text.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '_' || it == '-' }

    /** A UIS student number (`rozvrh_student`). */
    internal fun isStudentNumber(text: String): Boolean = text.length in 1..12 && text.all { it in '0'..'9' }

    private fun isLanguage(text: String): Boolean = text.length == 2 && text.all { it in 'a'..'z' }
}

/** UIS dates in addresses: `D.M.YYYY` (bohous04/mendelu-is-extension `toIsDate`). */
internal object UISDate {
    private val form = Regex("([0-9]{1,4})\\.([0-9]{1,4})\\.([0-9]{4})")

    fun format(date: LocalDate): String = "${date.day}.${date.month}.${date.year}"

    fun parse(text: String): LocalDate? {
        val (day, month, year) = form.matchEntire(text)?.destructured ?: return null
        return LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    }
}

/** What the transport got back. Redirects are never followed: a 3xx arrives here with its `Location`. It prints only counts. */
data class AISAnswer(
    val status: Int,
    /** Response headers; names in any case. */
    val headers: Map<String, String> = emptyMap(),
    val body: Data = Data(ByteArray(0)),
) {
    override fun toString(): String = "AISAnswer(status: $status, ${headers.size} headers, ${body.count} bytes)"

    /** A header by name, ignoring case; null when missing or empty. */
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.ifEmpty { null }

    /** The parsed JSON body, after the dead-session and availability checks of [product]. */
    internal fun json(product: AISProduct): JSONValue = when (val content = content(product)) {
        is Content.JSON -> content.value
        is Content.Page -> throw AISError.UnexpectedAnswer(listOf("(page)"))
    }

    internal sealed interface Content {
        class JSON(val value: JSONValue) : Content
        class Page(val text: String) : Content
    }

    /** JSON, or a page that is not a sign-in form for the caller to recognise (UIS's "no lessons" page). */
    internal fun content(product: AISProduct): Content {
        checkStatus()
        val bytes = body.bytes
        val first = bytes.firstOrNull { (it.toInt() and 0xFF) !in skipped }?.toInt()
        if (first == '{'.code || first == '['.code) {
            val hasMark = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            try {
                return Content.JSON(TabulaJSON.parse(if (hasMark) bytes.copyOfRange(3, bytes.size) else bytes, strict = true, keepsNumberForm = true))
            } catch (_: DecodingError) {
                throw AISError.UnexpectedAnswer(listOf("(json)"))
            }
        }
        val text = String(bytes, 0, minOf(bytes.size, 2_000_000))
        // A sign-in form instead of data (mendelu-is-extension: `action="/system/login.pl"`, `name="credential_1"`; AiS2's form posts to
        // /ais/login.do, Comenius hands over to SAML). A signed-in UIS page links only to /system/logout.pl.
        val markers = when (product) {
            AISProduct.uis -> listOf("action=\"/system/login.pl\"", "name=\"credential_1\"")
            AISProduct.ais2 -> listOf("/ais/login.do", "SAMLRequest")
        }
        if (markers.any { it in text }) throw AISError.SessionExpired
        return Content.Page(text)
    }

    /** Dead session, unavailable system or an unknown status. */
    internal fun checkStatus() {
        when (status) {
            in 200..299 -> {}
            // ais-euba, votr, ais2-exam-watcher: AiS2 says 401. mendelu-is-extension: UIS says 403 with the login form.
            401, 403 -> throw AISError.SessionExpired
            in 300..399 -> {
                // Kpyruy/Takt: UIS sends a dead session to /system/login.pl; AiS2 to its login, start page or SAML (votr).
                val location = header("Location").orEmpty().lowercase()
                throw if (signInPlaces.any { it in location }) AISError.SessionExpired else AISError.UnexpectedAnswer(listOf("Location"))
            }
            429, in 500..599 -> throw AISError.Unavailable
            else -> throw AISError.UnexpectedAnswer(listOf("(status)"))
        }
    }

    private companion object {
        val skipped = setOf(0x20, 0x09, 0x0A, 0x0D, 0xEF, 0xBB, 0xBF)
        val signInPlaces = listOf("/system/login.pl", "/ais/login.do", "/ais/start.do", "/ais/sso/", "saml", "idp.")
    }
}

/**
 * Pacing of one connection as pure state (SCHOOL_SYNC_AIS.md §3, after ais-euba guard.js): one request at a time, at least 350 ms apart,
 * at most 40 a minute, the timetable at most every 15 minutes.
 */
@ConsistentCopyVisibility
data class AISPacing private constructor(
    /** Start times of the requests of the last minute, oldest first. */
    val sent: List<Instant>,
    /** Last start of each timetable read (`timetable`, `datedTimetable`). */
    val lastTimetable: Map<AISRequest.Kind, Instant>,
    val isBusy: Boolean,
) {
    constructor() : this(emptyList(), emptyMap(), false)

    /**
     * When [kind] may be sent; null while a request is running (wait for [didFinish]). A time after [now] (the clock was set back) counts
     * as no limit, so a wrong clock never blocks reads until it comes round again.
     */
    fun nextAllowed(kind: AISRequest.Kind, now: Instant): Instant? {
        if (isBusy) return null
        val recent = lastMinute(now)
        var next = now
        recent.lastOrNull()?.let { next = maxOf(next, it + minimumGap) }
        if (recent.size >= perMinute) next = maxOf(next, recent[recent.size - perMinute].plusSeconds(60))
        lastTimetable[kind]?.let { if (it <= now) next = maxOf(next, it + timetableInterval) }
        return next
    }

    /** Records a request that starts now. Call only when [nextAllowed] is `≤ now`. */
    fun didStart(kind: AISRequest.Kind, at: Instant): AISPacing {
        val isTimetable = kind == AISRequest.Kind.timetable || kind == AISRequest.Kind.datedTimetable
        return AISPacing(lastMinute(at) + at, if (isTimetable) lastTimetable + (kind to at) else lastTimetable, true)
    }

    fun didFinish(): AISPacing = copy(isBusy = false)

    /** Starts of the last 60 seconds; later ones (a clock set back) are dropped. */
    private fun lastMinute(now: Instant): List<Instant> = sent.filter { it <= now && Duration.between(it, now) < Duration.ofSeconds(60) }

    companion object {
        const val perMinute = 40
        val minimumGap: Duration = Duration.ofMillis(350)
        val timetableInterval: Duration = Duration.ofMinutes(15)
    }
}
