package sk.simondev.tabula.core.edupage

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.support.*

// EduPage has no public official API (docs/specs/SCHOOL_SYNC.md §3, §4): everything about it lives in this folder, so it can be
// repaired or removed alone. Request values only: the app's transport sends them, follows no redirect to another host and caps time
// and size. Facts come from public answers of real schools and from open-source clients; no code is copied from GPL ones.

/** Why talking to EduPage did not work. [l10nKey] is the catalog key of the message. */
sealed class EduPageError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The school field is not an EduPage school name or address. */
    data object InvalidSchool : EduPageError("invalidSchool") { private fun readResolve(): Any = InvalidSchool }
    /** No EduPage school answers at that name. */
    data object SchoolNotFound : EduPageError("schoolNotFound") { private fun readResolve(): Any = SchoolNotFound }
    /** The answer is not what EduPage sends (changed format, a login page, cut off). */
    data object Unreadable : EduPageError("unreadable") { private fun readResolve(): Any = Unreadable }
    /** The answer is larger than allowed. */
    data object TooLarge : EduPageError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** The class is not in this timetable any more. */
    data object ClassNotFound : EduPageError("classNotFound") { private fun readResolve(): Any = ClassNotFound }
    /** A group the user chose is not in this timetable any more: choose the groups again. */
    data object GroupsChanged : EduPageError("groupsChanged") { private fun readResolve(): Any = GroupsChanged }
    /** Sign-in: no account with this name at this school. */
    data object WrongName : EduPageError("wrongName") { private fun readResolve(): Any = WrongName }
    /** Sign-in: the password is wrong. */
    data object WrongPassword : EduPageError("wrongPassword") { private fun readResolve(): Any = WrongPassword }
    /** Sign-in: EduPage asks for a picture check that only its own page can show. */
    data object Captcha : EduPageError("captcha") { private fun readResolve(): Any = Captcha }
    /** Sign-in: the second factor was not confirmed in time. */
    data object SecondFactorExpired : EduPageError("secondFactorExpired") { private fun readResolve(): Any = SecondFactorExpired }
    /** The sign-in is no longer valid. */
    data object SessionExpired : EduPageError("sessionExpired") { private fun readResolve(): Any = SessionExpired }
    /** The answer belongs to another pupil than the one asked for. */
    data object WrongChild : EduPageError("wrongChild") { private fun readResolve(): Any = WrongChild }
    /** The school did not answer: offline, a timeout or a server error. Try again later. */
    data object Unreachable : EduPageError("unreachable") { private fun readResolve(): Any = Unreachable }

    val l10nKey: String get() = "edupage.error.$rawValue"

    companion object {
        val allCases: List<EduPageError>
            get() = listOf(
                InvalidSchool, SchoolNotFound, Unreadable, TooLarge, ClassNotFound, GroupsChanged, WrongName, WrongPassword, Captcha,
                SecondFactorExpired, SessionExpired, WrongChild, Unreachable,
            )
    }
}

/** An EduPage school: its subdomain of edupage.org. */
@ConsistentCopyVisibility
data class EduPageSchool private constructor(val subdomain: String) : JSONEncodable {
    /** The only host the app talks to for this school. */
    val host: String get() = "$subdomain.edupage.org"
    val baseURL: String get() = "https://$host"

    /**
     * True only for an https address on exactly this host, without user, password, port or fragment: the check before every request,
     * and for the target of a redirect (S2, S3).
     */
    fun owns(url: String): Boolean {
        val parts = try { URI(url) } catch (_: URISyntaxException) { return false }
        return parts.scheme.equals("https", ignoreCase = true) && parts.rawAuthority.equals(host, ignoreCase = true) && parts.rawFragment == null
    }

    override fun toJSON() = jsonObject("subdomain" to subdomain)

    companion object : JSONDecodable<EduPageSchool> {
        /** Names that are EduPage's own pages or services, not schools. */
        private val reserved = setOf(
            "www", "portal", "help", "login", "login1", "static", "cdn", "img", "m", "api", "mail", "support", "blog", "forum", "edupage", "cloud", "demo", "test",
        )

        /**
         * True for one of EduPage's own names (also `cloud-…`, `login…`, `static…`), which a school page may link to without being a school:
         * the lookup from a school's own website skips them.
         */
        fun isServiceName(name: String): Boolean =
            name.lowercase(Locale.ROOT).let { it in reserved || it.startsWith("cloud-") || it.startsWith("login") || it.startsWith("static") }

        /**
         * Reads what the user typed: "school", "school.edupage.org" or any address on that host. Anything else is refused before a request
         * is made: throws [EduPageError.InvalidSchool].
         */
        fun of(input: String): EduPageSchool {
            val text = input.trimBlank().lowercase(Locale.ROOT).substringAfter("://").takeWhile { it !in "/?#" }.substringAfterLast('@')
                .substringBefore(':').removeSuffix(".").removeSuffix(".edupage.org")
            if (text.length !in 1..63 || !text.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } || isServiceName(text)) throw EduPageError.InvalidSchool
            return EduPageSchool(text)
        }

        fun ofOrNull(input: String): EduPageSchool? = try { of(input) } catch (_: EduPageError) { null }

        override fun fromJSON(json: JSONValue): EduPageSchool = ofOrNull(json.need("subdomain", Decode.string)) ?: throw DecodingError("Invalid EduPageSchool")
    }
}

/**
 * One HTTP request, without any networking. [path] starts with "/" and may carry a query. Only the builders below make one, so the
 * transport can send nothing else (SECURITY_REQUIREMENTS S4). It prints without its body, which may hold a password.
 */
@ConsistentCopyVisibility
data class EduPageRequest internal constructor(
    val method: Method, val path: String, val headers: Map<String, String> = emptyMap(), val body: Data? = null,
) {
    enum class Method { GET, POST }

    override fun toString(): String = "$method ${path.substringBefore('?')}"

    /** The full address on the school's host. */
    fun url(school: EduPageSchool): String = school.baseURL + path

    companion object {
        internal val jsonHeaders = mapOf("Content-Type" to "application/json; charset=utf-8", "X-Requested-With" to "XMLHttpRequest")
        internal val formHeaders = mapOf(
            "Content-Type" to "application/x-www-form-urlencoded; charset=utf-8", "X-Requested-With" to "XMLHttpRequest",
            "Accept" to "application/json, text/javascript, */*",
        )

        private fun rpc(path: String, args: String) =
            EduPageRequest(Method.POST, path, jsonHeaders, Data("{\"__args\":[null,$args],\"__gsh\":\"00000000\"}".toByteArray()))

        private fun form(path: String, vararg fields: Pair<String, String>) =
            EduPageRequest(Method.POST, path, formHeaders, Data(fields.joinToString("&") { escape(it.first) + "=" + escape(it.second) }.toByteArray()))

        // Without sign-in (§3)

        /** The public timetable page; its answer sets the `PHPSESSID` cookie the next calls need. */
        val timetablePage = EduPageRequest(Method.GET, "/timetable/")

        /** The list of published timetables of a school year (the year it starts in, e.g. 2026 for 2026/27). */
        fun timetableList(year: Int): EduPageRequest = rpc("/timetable/server/ttviewer.js?__func=getTTViewerData", "$year")

        /** One timetable with all its tables. */
        fun timetable(number: String): EduPageRequest = rpc("/timetable/server/regulartt.js?__func=regularttGetData", json(number))

        /** The dated lessons and events of a class between two dates (one week per call). */
        fun dated(year: Int, from: LocalDate, to: LocalDate, classID: String): EduPageRequest = rpc(
            "/timetable/server/currenttt.js?__func=curentttGetData",
            "{\"year\":$year,\"datefrom\":${json(from.isoString)},\"dateto\":${json(to.isoString)},\"table\":\"classes\",\"id\":${json(classID)}," +
                "\"showColors\":true,\"showIgroupsInClasses\":false,\"showOrig\":true}",
        )

        // Sign-in (§4)

        /** The login of the mobile app; the answer lists one session per school and pupil. */
        fun mobileLogin(school: EduPageSchool, name: String, password: EduPageSecret): EduPageRequest = form(
            "/login/mauth", "m" to name, "h" to password.value, "edupage" to school.subdomain, "fromEdupage" to school.subdomain,
            "plgc" to "", "ajheslo" to "1", "hasujheslo" to "1", "ajportal" to "1", "ajportallogin" to "1", "mobileLogin" to "1",
            "version" to "2020.0.18", "device_name" to "", "device_id" to "", "device_key" to "", "os" to "", "murl" to "", "edid" to "",
        )

        private fun webRPC(action: String, params: String) = form("/login/?cmd=MainLogin&akcia=$action", "rpcparams" to params)

        /** Web login, step 1 (needed for the second factor). */
        fun webLoginToken(school: EduPageSchool, name: String): EduPageRequest =
            webRPC("getToken", "{\"username\":${json(name)},\"edupage\":${json(school.subdomain)}}")

        /** Web login, step 2, with the token of step 1. */
        fun webLogin(school: EduPageSchool, name: String, password: EduPageSecret, token: EduPageSecret): EduPageRequest = webRPC(
            "login",
            "{\"username\":${json(name)},\"password\":${json(password.value)},\"userToken\":${json(token.value)}," +
                "\"edupage\":${json(school.subdomain)},\"ctxt\":\"\",\"tu\":null,\"gu\":null,\"au\":null}",
        )

        /** The second-factor page: which devices can confirm, and the masked e-mail. */
        val twoFactorPage = EduPageRequest(Method.GET, "/login/twofactor")
        /** Asked every 3 s while the user confirms in the EduPage app. */
        val twoFactorPoll = form("/login/twofactor?akcia=checkIfConfirmed", "rpcparams" to "{}")
        /** Sends the code by e-mail instead. */
        val twoFactorSendEmail = form("/login/twofactor?akcia=sendEmail")

        /** Finishes the login with the confirmed secret or the typed e-mail code. */
        fun twoFactorComplete(secret: EduPageSecret): EduPageRequest =
            webRPC("login", "{\"t2fasec\":${json(secret.value)},\"2fNoSave\":\"y\",\"2fform\":\"1\",\"tu\":null,\"gu\":null,\"au\":null}")

        /** A parent account picks the child before every read. */
        fun switchChild(studentID: String) = EduPageRequest(Method.GET, "/login/switchchild?studentid=" + escape(studentID))

        /** Grades of one half-year ("P1", "P2"). */
        fun grades(halfYear: String) = EduPageRequest(Method.GET, "/znamky/?barNoSkin=1&nadobdobie=" + escape(halfYear))

        /** Homework, tests and projects between two dates. */
        fun homework(from: LocalDate, to: LocalDate) = EduPageRequest(Method.GET, "/exam/?datefrom=${from.isoString}&dateto=${to.isoString}")

        // Encoding

        /** A JSON string literal. */
        internal fun json(text: String): String = buildString(text.length + 2) {
            append('"')
            for (c in text) when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u").append(c.code.toString(16).uppercase().padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }

        /** Percent-encoding of a form or query value: everything but RFC 3986 unreserved characters. */
        internal fun escape(text: String): String = buildString(text.length) {
            for (byte in text.toByteArray()) {
                val c = (byte.toInt() and 0xFF).toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") append(c) else append('%').append(c.code.toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}
