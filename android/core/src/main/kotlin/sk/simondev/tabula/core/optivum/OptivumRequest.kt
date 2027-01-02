package sk.simondev.tabula.core.optivum

import sk.simondev.tabula.core.schoolsync.SchoolAddress
import sk.simondev.tabula.core.schoolsync.SchoolURL
import sk.simondev.tabula.core.support.*

// VULCAN "Plan lekcji Optivum" pages without sign-in (docs/specs/SCHOOL_SYNC_OPTIVUM.md): plain HTML that a Polish school exports from the
// timetable program and puts on its own website (`index.html`, `lista.html`, `plany/o1.html`). Everything about it lives in this folder, so
// it can be repaired or removed alone. Request values only: the app's transport sends them, follows no redirect by itself
// (`OptivumRequest.outcome` says which one it may follow), never weakens TLS and caps time and size. Facts come from public pages of real
// schools saved on 2026-12-31; fixtures are invented.

/** Why reading an Optivum plan did not work. [l10nKey] is the catalog key of the message. */
sealed class OptivumError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The text is not a web address (or points to a local network). */
    data object InvalidAddress : OptivumError("invalidAddress") { private fun readResolve(): Any = InvalidAddress }
    /** The plan's address is http, not https; Tabula does not read it. */
    data object NotSecure : OptivumError("notSecure") { private fun readResolve(): Any = NotSecure }
    /** The school's server certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened). */
    data object Certificate : OptivumError("certificate") { private fun readResolve(): Any = Certificate }
    /** Offline, a timeout or a server error. Try again later. */
    data object Unreachable : OptivumError("unreachable") { private fun readResolve(): Any = Unreachable }
    /** The address sends the app to another server or outside the plan's folder. */
    data object Moved : OptivumError("moved") { private fun readResolve(): Any = Moved }
    /** The website refused the request (401, 403): it may block apps or need a password. */
    data object Refused : OptivumError("refused") { private fun readResolve(): Any = Refused }
    /** The page is there but is not an Optivum plan. */
    data object NotOptivum : OptivumError("notOptivum") { private fun readResolve(): Any = NotOptivum }
    /** No plan at this address (404), or an Optivum page without any class. */
    data object NotPublished : OptivumError("notPublished") { private fun readResolve(): Any = NotPublished }
    /** The class page has no lessons at all (a plan between school years): try again later. Never a reason to delete lessons. */
    data object Empty : OptivumError("empty") { private fun readResolve(): Any = Empty }
    /** The page is not what Optivum writes (changed layout, cut off, unknown day names). */
    data object Unreadable : OptivumError("unreadable") { private fun readResolve(): Any = Unreadable }
    /** The page is larger than allowed. */
    data object TooLarge : OptivumError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** The class is not in the school's list, or two classes have its name: choose the class again. */
    data object ClassNotFound : OptivumError("classNotFound") { private fun readResolve(): Any = ClassNotFound }
    /** A group the user chose is not in the plan any more: choose the groups again. */
    data object GroupsChanged : OptivumError("groupsChanged") { private fun readResolve(): Any = GroupsChanged }

    val l10nKey: String get() = "optivum.error.$rawValue"

    companion object {
        val allCases: List<OptivumError>
            get() = listOf(
                InvalidAddress, NotSecure, Certificate, Unreachable, Moved, Refused, NotOptivum, NotPublished, Empty, Unreadable, TooLarge,
                ClassNotFound, GroupsChanged,
            )
    }
}

/**
 * The folder of a school's Optivum plan: https, its host, a port when it is not 443, and the folder that holds `index.html`, `lista.html`
 * and `plany/` ("/plan/"). The only place the app reads the plan from.
 */
@ConsistentCopyVisibility
data class OptivumSchool private constructor(
    val host: String,
    val port: Int?,
    /** Starts and ends with "/". */
    val path: String,
) : JSONEncodable {
    /** "host[:port]/path/": the school part of the connection's scope. */
    val key: String get() = host + (port?.let { ":$it" } ?: "") + path

    internal fun url(relative: String): String = "https://$key$relative"

    /**
     * True only for an https address on exactly this host and port, inside the plan's folder, without user, password, fragment or a dot or
     * encoded-separator segment: the check before every request and for a redirect target (S2, S3). A text that is no valid address is read as
     * Foundation repairs it, so send only addresses of an [OptivumRequest], never a raw `Location`.
     */
    fun owns(url: String): Boolean = SchoolAddress.owns(url, host, port, path)

    override fun toJSON() = jsonObject("host" to host, "port" to port, "path" to path)

    companion object : JSONDecodable<OptivumSchool> {
        /**
         * Reads what the user typed or copied: the plan's folder ("szkola.example/plan"), or the address of one of its pages
         * (`…/index.html`, `…/lista.html`, `…/plany/o6.html`, also with a trailing "/"), which is cut to the plan's folder. `plany/` is dropped
         * only above a class, teacher or room page: a school's own folder may be called so. http is `NotSecure`; a user, a password, a local or
         * private address, or odd characters are `InvalidAddress`. Throws [OptivumError].
         */
        fun of(address: String): OptivumSchool {
            val parts = try { SchoolAddress.parse(address) } catch (error: SchoolAddress.Failure) {
                throw if (error == SchoolAddress.Failure.NotSecure) OptivumError.NotSecure else OptivumError.InvalidAddress
            }
            var segments = parts.path.split('/')
            if (segments.size > 1 && segments.last().isEmpty()) segments = segments.dropLast(1)
            val last = segments.last().lowercase()
            if (last.endsWith(".html") || last.endsWith(".htm")) {
                segments = segments.dropLast(1)
                if (OptivumClassList.page("plany/$last") != null && segments.lastOrNull()?.lowercase() == "plany") segments = segments.dropLast(1)
            }
            return OptivumSchool(parts.host, parts.port, SchoolAddress.folder(segments.joinToString("/")) ?: throw OptivumError.InvalidAddress)
        }

        /**
         * A stored school is checked again like a typed one (the connection file is outside the core's control), but never cut again: the
         * folder read back is the folder stored.
         */
        override fun fromJSON(json: JSONValue): OptivumSchool {
            val host = json.need("host", Decode.string)
            val port = json.opt("port", Decode.long)
            val path = json.need("path", Decode.string)
            val parts = try { SchoolAddress.parse("https://$host" + (port?.let { ":$it" } ?: "")) } catch (_: SchoolAddress.Failure) { null }
            if (parts == null || parts.path.isNotEmpty() || parts.host != host || parts.port?.toLong() != port || SchoolAddress.folder(path) != path) {
                throw DecodingError("not a plan address")
            }
            return OptivumSchool(host, parts.port, path)
        }
    }
}

/** One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4). */
@ConsistentCopyVisibility
data class OptivumRequest private constructor(val url: String, val headers: Map<String, String>, val school: OptivumSchool) {
    sealed interface Outcome {
        /** Read the body. */
        data object Answer : Outcome
        /** A redirect inside the same plan folder: the app may follow it as a GET, at most twice. */
        data class Redirect(val url: String) : Outcome
        data class Failure(val error: OptivumError) : Outcome
    }

    /**
     * What an HTTP status means for this request. The core follows nothing: a redirect the plan may give ([allows]) is `Redirect` (the app
     * decides), any other is `Moved`.
     */
    fun outcome(status: Int, location: String?): Outcome = when (status) {
        in 200..299 -> Outcome.Answer
        in 300..399 -> {
            val target = location?.let { SchoolURL.parse(it) }?.resolved(against = SchoolURL.parse(url)!!)?.text
            if (target == null) Outcome.Failure(OptivumError.Unreadable) else if (allows(target)) Outcome.Redirect(target) else Outcome.Failure(OptivumError.Moved)
        }
        401, 403 -> Outcome.Failure(OptivumError.Refused)
        404, 410 -> Outcome.Failure(OptivumError.NotPublished)
        408, 429, in 500..599 -> Outcome.Failure(OptivumError.Unreachable)
        else -> Outcome.Failure(OptivumError.Unreadable)
    }

    /**
     * A redirect target inside the plan's folder; for a plan at the host root only one of its pages (`index.html`, `lista.html`,
     * `plany/[ons]N.html`), not anywhere on the school's website.
     */
    private fun allows(target: String): Boolean {
        if (!school.owns(target)) return false
        if (school.path != "/") return true
        val page = SchoolURL.parse(target)?.path.orEmpty().drop(1)
        return page.lowercase() in setOf("index.html", "lista.html") || OptivumClassList.page(page) != null
    }

    /** The largest answer this request may have (the transport stops receiving there). */
    val maxBytes: Int get() = OptivumHTML.maxBytes

    /**
     * The GET to a redirect that [outcome] allowed: the same headers, else null. The only way a transport gets a second request from an answer
     * (S3, S4).
     */
    fun following(redirect: Outcome.Redirect): OptivumRequest? = if (allows(redirect.url)) OptivumRequest(redirect.url, headers, school) else null

    override fun toString(): String = SchoolURL.parse(url)!!.let { "GET " + it.host + SchoolURL.decode(it.path).trimEnd('/') }

    companion object {
        private val pageHeaders = mapOf("Accept" to "text/html")

        /** The plan's start page: a frameset whose list frame is `lista.html` (some exports put the list on it). */
        fun index(school: OptivumSchool): OptivumRequest = OptivumRequest(school.url("index.html"), pageHeaders, school)

        /** The list of classes, teachers and rooms. */
        fun list(school: OptivumSchool): OptivumRequest = OptivumRequest(school.url("lista.html"), pageHeaders, school)

        /**
         * The page of a class taken from the list (`plany/o<number>.html`). A number outside 1…99999 is refused (`ClassNotFound`): no page or
         * stored value can steer the path. Throws [OptivumError].
         */
        fun classPage(school: OptivumSchool, entry: OptivumClassList.Entry): OptivumRequest {
            if (entry.number !in OptivumClassList.Entry.numbers) throw OptivumError.ClassNotFound
            return OptivumRequest(school.url("plany/o${entry.number}.html"), pageHeaders, school)
        }
    }
}

/**
 * The other texts the app shows around an Optivum connection (catalog keys; `leftOut` and `sharedPeriod` are plurals on the count,
 * `validFrom` and `generated` take the date as the app formats it).
 */
enum class OptivumNotice(val l10nKey: String) {
    /** "Tabula is not connected with VULCAN": shown once where the connection is made. */
    notAffiliated("optivum.notAffiliated"),
    /** `OptivumTimetable.LeftOut.unplaced`. */
    leftOut("optivum.preview.leftOut"),
    /** `OptivumTimetable.LeftOut.sharedPeriod`: the school may alternate weeks; ask the user to check those periods. */
    sharedPeriod("optivum.preview.sharedPeriod"),
    /** `OptivumClassPage.validFrom`: shown, never used to date lessons. */
    validFrom("optivum.preview.validFrom"),
    /** `OptivumClassPage.generated`. */
    generated("optivum.preview.generated"),
}
