package sk.simondev.tabula.core.mais

import java.net.URI
import java.net.URISyntaxException
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendar
import sk.simondev.tabula.core.support.*

// MAIS (ITernal, version 26.1215.1): universities, request and response values, errors (docs/specs/SCHOOL_SYNC_MAIS.md). No networking
// here: the app's transport sends `MAISRequest`s one after another (never in parallel, the server keeps page state), keeps the
// JSESSIONID cookie, refuses redirects to another host and hands back `MAISResponse`s. Addresses are texts.

/** A university that runs MAIS. Addresses were seen on the universities' own pages on 2026-12-31. */
data class MAISUniversity(
    val id: String,
    val name: String,
    /** The public portal ("…/maisportal/"), null when none is known. */
    val portal: String?,
    /** The portal's timetable page offers "Export do iCal" without sign-in. */
    val hasPublicTimetable: Boolean,
    /** The student pages ("…/student/") for sign-in, null when not known. */
    val student: String?,
) : JSONEncodable {
    /** The sign-in page for the web view (the student signs in there; Tabula never sees the password). */
    val signInPage: String? get() = student?.let { page(it, "login.mais") }

    override fun toJSON() = jsonObject("id" to id, "name" to name, "portal" to portal, "hasPublicTimetable" to hasPublicTimetable, "student" to student)

    companion object : JSONDecodable<MAISUniversity> {
        override fun fromJSON(json: JSONValue) = MAISUniversity(
            json.need("id", Decode.string), json.need("name", Decode.string), json.opt("portal", Decode.string),
            json.need("hasPublicTimetable", Decode.bool), json.opt("student", Decode.string),
        )

        internal fun page(base: String, name: String) = base.removeSuffix("/") + "/" + name

        internal fun parse(url: String): URI? = try { URI(url) } catch (_: URISyntaxException) { null }

        /** Only HTTPS addresses on the host of [of] are ever requested or followed (no user, no port). */
        internal fun isOnHost(url: URI?, of: String?): Boolean {
            val host = of?.let(::parse)?.host ?: return false
            return url != null && url.scheme.equals("https", ignoreCase = true) && url.rawAuthority.equals(host, ignoreCase = true)
        }

        /** The universities on https://www.mais.sk/sk/skoly. Trnava and DTI switched the public timetable off; VŠBM's portal was not found. */
        val all: List<MAISUniversity> = listOf(
            MAISUniversity("tuke", "Technická univerzita v Košiciach", "https://maisportal.tuke.sk/portal/", true, "https://student.tuke.sk/student/"),
            MAISUniversity("unipo", "Prešovská univerzita v Prešove", "https://student.unipo.sk/maisportal/", true, "https://student.unipo.sk/student/"),
            MAISUniversity("szu", "Slovenská zdravotnícka univerzita v Bratislave", "https://www.szumais.sk/maisportal/", true, "https://www.szumais.sk/student/"),
            MAISUniversity("aos", "Akadémia ozbrojených síl generála M. R. Štefánika", "https://mais.aos.sk/maisportal/", true, null),
            MAISUniversity("apz", "Akadémia Policajného zboru v Bratislave", "https://mais.akademiapz.sk/maisportal/", true, "https://mais.akademiapz.sk/student/"),
            MAISUniversity("bisla", "Bratislavská medzinárodná škola liberálnych štúdií", "https://mais.bisla.sk/maisportal/", true, "https://mais.bisla.sk/student/"),
            MAISUniversity("truni", "Trnavská univerzita v Trnave", "https://student.truni.sk/maisportal/", false, "https://student.truni.sk/student/"),
            // shortcut: the university page links http://mais.dti.sk/student/; HTTPS there is not checked yet, check it with a DTI student.
            MAISUniversity("dti", "Vysoká škola DTI", "https://mais.dti.sk/maisportal/", false, "https://mais.dti.sk/student/"),
            MAISUniversity("vsbm", "Vysoká škola bezpečnostného manažérstva v Košiciach", null, false, null),
        )
    }
}

data class MAISFormField(val name: String, val value: String)

/** One request for the app's transport. It prints method, host and path only (no query, headers or form). */
data class MAISRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** Sent as `application/x-www-form-urlencoded` (POST only). */
    val form: List<MAISFormField> = emptyList(),
) {
    override fun toString(): String = "MAISRequest($method ${place(url)}, ${form.size} fields)"

    /** The body of a POST (UTF-8, "+" for spaces), null for GET. */
    val body: ByteArray? get() = if (method == "POST") form.joinToString("&") { encoded(it.name) + "=" + encoded(it.value) }.toByteArray() else null

    companion object {
        /** Host and path without a ";jsessionid=…" part. */
        internal fun place(url: String): String = MAISUniversity.parse(url)?.let { (it.host ?: "-") + it.rawPath.orEmpty().substringBefore(';') } ?: "-"

        private fun encoded(text: String): String = buildString(text.length) {
            for (byte in text.toByteArray()) {
                val c = (byte.toInt() and 0xFF).toChar()
                when {
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._*" -> append(c)
                    c == ' ' -> append('+')
                    else -> append('%').append(c.code.toString(16).uppercase().padStart(2, '0'))
                }
            }
        }

        internal fun get(url: String, referer: String? = null) = MAISRequest("GET", url, headers(referer))

        internal fun post(url: String, form: List<MAISFormField>, referer: String?) =
            MAISRequest("POST", url, headers(referer) + ("Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"), form)

        private fun headers(referer: String?): Map<String, String> =
            mapOf("Accept" to "text/html,text/calendar,*/*;q=0.8", "Accept-Language" to "sk,en;q=0.8") + if (referer == null) emptyMap() else mapOf("Referer" to referer)
    }
}

/**
 * What the transport got back: the final address (after redirects it followed), the status, a `Location` it did not follow. It prints
 * status, host, path and size only: pages hold names, student numbers and session IDs.
 */
data class MAISResponse(val status: Int, val url: String, val location: String? = null, val body: Data) {
    override fun toString(): String = "MAISResponse($status ${MAISRequest.place(url)}, ${body.count} bytes)"
}

/** Why a MAIS step stopped. */
sealed class MAISError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The university does not publish its timetable (the page is missing or leads home). */
    data object NoTimetable : MAISError("noTimetable") { private fun readResolve(): Any = NoTimetable }
    /** The server answered with nothing. */
    data object EmptyAnswer : MAISError("emptyAnswer") { private fun readResolve(): Any = EmptyAnswer }
    /** The page is not the one MAIS used to send; an update may have changed it. */
    data object PageChanged : MAISError("pageChanged") { private fun readResolve(): Any = PageChanged }
    /** A picker has nothing to choose from. */
    data object NothingOffered : MAISError("nothingOffered") { private fun readResolve(): Any = NothingOffered }
    /** A saved choice (faculty, term, programme, year or group) is no longer offered. */
    data object ChoiceGone : MAISError("choiceGone") { private fun readResolve(): Any = ChoiceGone }
    /** The export has groups: choose one first (per level). */
    data object GroupNeeded : MAISError("groupNeeded") { private fun readResolve(): Any = GroupNeeded }
    /** The export has no lessons. */
    data object EmptyTimetable : MAISError("emptyTimetable") { private fun readResolve(): Any = EmptyTimetable }
    /** The export is a web page or something else, not a calendar. */
    data object NotACalendar : MAISError("notACalendar") { private fun readResolve(): Any = NotACalendar }
    /** The calendar is cut off or wrongly nested. */
    data object Damaged : MAISError("damaged") { private fun readResolve(): Any = Damaged }
    /** Over a size limit. */
    data object TooLarge : MAISError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** The server answered with an error; try later. */
    data object Unavailable : MAISError("unavailable") { private fun readResolve(): Any = Unavailable }
    /** An address outside the allowed ones; nothing was requested. */
    data object NotAllowed : MAISError("notAllowed") { private fun readResolve(): Any = NotAllowed }
    /** The sign-in has ended; sign in again. */
    data object SessionExpired : MAISError("sessionExpired") { private fun readResolve(): Any = SessionExpired }
    /** MAIS shows a maintenance page (or 503); try later. */
    data object Maintenance : MAISError("maintenance") { private fun readResolve(): Any = Maintenance }
    /** The page does not show that it is the connected student's, or shows somebody else's: nothing is read from it. */
    data object NotYourData : MAISError("notYourData") { private fun readResolve(): Any = NotYourData }
    /** This page cannot be read yet. */
    data object NotSupportedYet : MAISError("notSupportedYet") { private fun readResolve(): Any = NotSupportedYet }

    val l10nKey: String get() = "mais.error.$rawValue"

    companion object {
        val allCases: List<MAISError>
            get() = listOf(
                NoTimetable, EmptyAnswer, PageChanged, NothingOffered, ChoiceGone, GroupNeeded, EmptyTimetable, NotACalendar, Damaged, TooLarge,
                Unavailable, NotAllowed, SessionExpired, Maintenance, NotYourData, NotSupportedYet,
            )
    }
}

object MAISL10n {
    /** Every catalog key MAIS code can emit. */
    val allKeys: List<String>
        get() = MAISError.allCases.map { it.l10nKey } + MAISStep.entries.map { it.l10nKey } +
            listOf(MAISStudentReader.leftOutKey, MAISStudentReader.withoutLetterKey, MAISStudentReader.waitingKey) + ICSSchoolCalendar.allL10nKeys
}
