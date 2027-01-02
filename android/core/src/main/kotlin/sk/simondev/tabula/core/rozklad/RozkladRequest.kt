package sk.simondev.tabula.core.rozklad

import java.time.Instant
import java.time.ZoneId
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.schoolsync.SchoolAddress
import sk.simondev.tabula.core.schoolsync.SchoolURL
import sk.simondev.tabula.core.support.*

// ПС-Розклад (Політек-СОФТ) without sign-in (docs/specs/SCHOOL_SYNC_ROZKLAD.md): the public export of a Ukrainian university's timetable
// server, `/cgi-bin/timetable_export.cgi`. Everything about it lives in this folder, so it can be repaired or removed alone. Request values
// only: the app's transport sends them, follows no redirect by itself (`RozkladRequest.outcome` says which one it may follow), never weakens
// TLS and caps time and size. Facts come from public answers saved on 2026-12-31; fixtures are invented.

/** Why reading a university timetable did not work. [l10nKey] is the catalog key of the message; none of them means "delete". */
sealed class RozkladError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The text is not a server address (or points to a local network). */
    data object InvalidAddress : RozkladError("invalidAddress") { private fun readResolve(): Any = InvalidAddress }
    /** The address is not https; Tabula does not read it. */
    data object NotSecure : RozkladError("notSecure") { private fun readResolve(): Any = NotSecure }
    /** The server's certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened). */
    data object Certificate : RozkladError("certificate") { private fun readResolve(): Any = Certificate }
    /** Offline, a timeout or a server error. Try again later. */
    data object Unreachable : RozkladError("unreachable") { private fun readResolve(): Any = Unreachable }
    /** The address sends the app to another server or page: check the address. */
    data object Moved : RozkladError("moved") { private fun readResolve(): Any = Moved }
    /** No public export at this address, or the server refuses apps (404, 401/403, no group list). */
    data object NotPublished : RozkladError("notPublished") { private fun readResolve(): Any = NotPublished }
    /** The university has not released this timetable yet (codes -1, -2, -3: "being prepared"). Try again later. */
    data object NotReady : RozkladError("notReady") { private fun readResolve(): Any = NotReady }
    /** Maintenance or an overloaded server (codes -5, -7, -8, -100, -200). Try again later. */
    data object Busy : RozkladError("busy") { private fun readResolve(): Any = Busy }
    /** The answer is not what ПС-Розклад sends (a web page, a changed format, cut off, an unknown code). */
    data object Unreadable : RozkladError("unreadable") { private fun readResolve(): Any = Unreadable }
    /** The answer is larger than allowed. */
    data object TooLarge : RozkladError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** The group is not on the server any more (code -90, or a stored ID that is not an ID): choose it again. */
    data object GroupNotFound : RozkladError("groupNotFound") { private fun readResolve(): Any = GroupNotFound }
    /** The server now gives the group another name: nothing was changed; the user confirms the new name or chooses again. */
    data object GroupRenamed : RozkladError("groupRenamed") { private fun readResolve(): Any = GroupRenamed }

    val l10nKey: String get() = "rozklad.error.$rawValue"

    companion object {
        val allCases: List<RozkladError>
            get() = listOf(
                InvalidAddress, NotSecure, Certificate, Unreachable, Moved, NotPublished, NotReady, Busy, Unreadable, TooLarge, GroupNotFound,
                GroupRenamed,
            )
    }
}

/**
 * A university's ПС-Розклад server: https, its host and a port when it is not 443. The path is always the export's own
 * (`/cgi-bin/timetable_export.cgi`) and the query is built by the core, so a typed or stored value can steer neither.
 */
@ConsistentCopyVisibility
data class RozkladUniversity private constructor(val host: String, val port: Int?) : JSONEncodable {
    /** "host[:port]": the server part of the connection's scope. */
    val key: String get() = host + (port?.let { ":$it" } ?: "")

    /**
     * True only for the export on exactly this host and port over https, without user, password or fragment (S2, S3). Send only addresses of a
     * [RozkladRequest], never a raw `Location`: a text that is no valid address is read as Foundation repairs it.
     */
    fun owns(url: String): Boolean {
        val parts = SchoolURL.parse(url) ?: return false
        return parts.isHttps && parts.host?.lowercase() == host && (if (parts.port == 443L) null else parts.port) == port?.toLong() && !parts.hasUser &&
            parts.fragment == null && parts.path == exportPath
    }

    override fun toJSON() = jsonObject("host" to host, "port" to port)

    companion object : JSONDecodable<RozkladUniversity> {
        const val exportPath = "/cgi-bin/timetable_export.cgi"

        /**
         * Reads what the user typed or copied ("dekanat.example", a link to the timetable page or to the export). Only the host and port are
         * kept. http is `NotSecure`; a user, a password, a local or private address, or odd characters are `InvalidAddress`. Throws
         * [RozkladError].
         */
        fun of(address: String): RozkladUniversity {
            var text = address.trimBlank()
            if (text.length !in 1..300 || !text.all { it in '!'..'\u007F' }) throw RozkladError.InvalidAddress
            if ("://" !in text) text = "https://$text"
            val parts = SchoolURL.parse(text) ?: throw RozkladError.InvalidAddress
            if (!parts.isHttps) throw if (parts.scheme?.lowercase() == "http") RozkladError.NotSecure else RozkladError.InvalidAddress
            val host = parts.host?.lowercase()
            if (parts.hasUser || host == null || !SchoolAddress.isPublicHost(host) || parts.port != null && parts.port !in 1..65535) throw RozkladError.InvalidAddress
            return RozkladUniversity(host, parts.port?.toInt().takeIf { it != 443 })
        }

        /** A stored server is checked again like a typed one (the connection file is outside the core's control). */
        override fun fromJSON(json: JSONValue): RozkladUniversity {
            val host = json.need("host", Decode.string)
            val port = json.opt("port", Decode.long)
            val university = try { of("https://$host" + (port?.let { ":$it" } ?: "")) } catch (_: RozkladError) { null }
            return university?.takeIf { it.host == host && it.port?.toLong() == port } ?: throw DecodingError("not a server address")
        }
    }
}

/**
 * One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4). It prints
 * without its query.
 */
@ConsistentCopyVisibility
data class RozkladRequest private constructor(
    val url: String,
    val headers: Map<String, String>,
    val university: RozkladUniversity,
    /** The dates asked for (lesson requests only): the snapshot's window. */
    val range: LocalDateRange?,
    /** The group asked for (lesson requests only). */
    val groupID: String?,
) {
    sealed interface Outcome {
        /** Read the body. */
        data object Answer : Outcome
        /** A redirect to the same export on the same server with the same query: the app may follow it as a GET, at most twice. */
        data class Redirect(val url: String) : Outcome
        data class Failure(val error: RozkladError) : Outcome
    }

    /**
     * What an HTTP status means for this request. The core follows nothing: a redirect to http is `NotSecure`; anywhere but the same export
     * with the same parameters and values (in any order) is `Moved`, so a redirect cannot change what is asked.
     */
    fun outcome(status: Int, location: String?): Outcome = when (status) {
        in 200..299 -> Outcome.Answer
        in 300..399 -> {
            val target = location?.let { SchoolURL.parse(it) }?.resolved(against = SchoolURL.parse(url)!!)
            when {
                target == null -> Outcome.Failure(RozkladError.Unreadable)
                target.scheme?.lowercase() == "http" -> Outcome.Failure(RozkladError.NotSecure)
                allows(target.text) -> Outcome.Redirect(target.text)
                else -> Outcome.Failure(RozkladError.Moved)
            }
        }
        401, 403, 404, 410 -> Outcome.Failure(RozkladError.NotPublished)
        408, 429, in 500..599 -> Outcome.Failure(RozkladError.Unreachable)
        else -> Outcome.Failure(RozkladError.Unreadable)
    }

    private fun allows(target: String) = university.owns(target) && query(target) == query(url)

    /**
     * The GET to a redirect that [outcome] allowed: the same export, server and parameters, else null. The only way a transport gets a second
     * request from an answer (S3, S4).
     */
    fun following(redirect: Outcome.Redirect): RozkladRequest? = if (allows(redirect.url)) copy(url = redirect.url) else null

    override fun toString(): String = "GET " + university.key + RozkladUniversity.exportPath

    companion object {
        /** Most days one request may ask for (6 weeks). */
        const val maxDays = 42

        internal val headers = mapOf("Accept" to "application/json")

        /** Every group, by department, with its ID. */
        fun groupList(university: RozkladUniversity): RozkladRequest =
            make(university, listOf("req_type" to "obj_list", "req_mode" to "group", "show_ID" to "yes"), null, null)

        /**
         * The dated lessons of one group. [range] longer than [maxDays] is cut to its first [maxDays] days; use [defaultRange] for a refresh. A
         * group ID that is not [isGroupID] is refused (`GroupNotFound`: choose the group again), so no answer or stored value can add a
         * parameter.
         */
        fun lessons(university: RozkladUniversity, groupID: String, range: LocalDateRange): RozkladRequest {
            if (!isGroupID(groupID)) throw RozkladError.GroupNotFound
            val cut = LocalDateRange(range.start, minOf(range.end, range.start.adding(days = maxDays - 1)))
            return make(
                university,
                listOf(
                    "req_type" to "rozklad", "req_mode" to "group", "OBJ_ID" to groupID, "ros_text" to "separated",
                    "begin_date" to date(cut.start), "end_date" to date(cut.end),
                ),
                cut, groupID,
            )
        }

        /** Last week and the next five: past lessons of a week ago stay readable, and six weeks fit one request. */
        fun defaultRange(today: LocalDate) = LocalDateRange(today.adding(days = -7), today.adding(days = maxDays - 8))

        /** ПС-Розклад IDs as the servers give them: an optional "-" and 1…12 digits ("-3722"). */
        fun isGroupID(id: String): Boolean = id.removePrefix("-").let { digits -> digits.length in 1..12 && digits.all { it in '0'..'9' } }

        /** The universities' clock (the feeds' own zone). Older zone data only knows the old name. */
        val timeZone: ZoneId = timeZone("Europe/Kyiv") ?: timeZone("Europe/Kiev")!!

        /** Today at the university (the default range is counted from it, whatever the phone's zone). */
        fun today(at: Instant): LocalDate = CalendarContext(timeZone, Weekday.monday).localDate(of = at)

        /** "dd.mm.yyyy". */
        private fun date(day: LocalDate): String =
            listOf(day.day to 2, day.month to 2, day.year to 4).joinToString(".") { (number, width) -> number.toString().padStart(width, '0') }

        /** The query in a fixed order from fixed names; values are digits, dates or fixed words, escaped anyway. */
        private fun make(university: RozkladUniversity, items: List<Pair<String, String>>, range: LocalDateRange?, groupID: String?): RozkladRequest {
            val query = (items + listOf("req_format" to "json", "coding_mode" to "UTF8")).joinToString("&") { it.first + "=" + SchoolURL.escape(it.second) }
            return RozkladRequest("https://" + university.key + RozkladUniversity.exportPath + "?" + query, headers, university, range, groupID)
        }

        /** The query's "name=value" pairs, decoded and sorted; null when there is none. */
        private fun query(url: String): List<String>? = SchoolURL.parse(url)?.query?.split('&')?.map { item ->
            SchoolURL.decode(item.substringBefore('=')) + "=" + SchoolURL.decode(item.substringAfter('=', ""))
        }?.sorted()
    }
}
