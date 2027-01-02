package sk.simondev.tabula.core.bakalari

import sk.simondev.tabula.core.schoolsync.SchoolAddress
import sk.simondev.tabula.core.schoolsync.SchoolURL
import sk.simondev.tabula.core.support.*

// Bakaláři without sign-in (docs/specs/SCHOOL_SYNC_BAKALARI.md): the vendor's public school finder and a school's public timetable
// pages. Everything about it lives in this folder, so it can be repaired or removed alone. Request values only: the app's transport
// sends them, follows no redirect by itself (`BakalariRequest.outcome` says which one it may follow), never weakens TLS and caps time
// and size. Facts come from public pages of real schools saved on 2026-12-31; fixtures are invented.

/** Why reading Bakaláři did not work. [l10nKey] is the catalog key of the message. */
sealed class BakalariError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The text is not a school address (or points to a local network). */
    data object InvalidAddress : BakalariError("invalidAddress") { private fun readResolve(): Any = InvalidAddress }
    /** The school's address is not https; Tabula does not read it. */
    data object NotSecure : BakalariError("notSecure") { private fun readResolve(): Any = NotSecure }
    /** The school's server certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened). */
    data object Certificate : BakalariError("certificate") { private fun readResolve(): Any = Certificate }
    /** Offline, a timeout or a server error. Try again later. */
    data object Unreachable : BakalariError("unreachable") { private fun readResolve(): Any = Unreachable }
    /** The school's address sends the app to another server: pick the school again. */
    data object Moved : BakalariError("moved") { private fun readResolve(): Any = Moved }
    /** The school shows its timetable only after sign-in, which Tabula does not support for Bakaláři yet. */
    data object SignInRequired : BakalariError("signInRequired") { private fun readResolve(): Any = SignInRequired }
    /** The school publishes no public class timetable. */
    data object NotPublished : BakalariError("notPublished") { private fun readResolve(): Any = NotPublished }
    /** The timetable is empty right now (often in the holidays): try again later. Never a reason to delete lessons. */
    data object Empty : BakalariError("empty") { private fun readResolve(): Any = Empty }
    /** The answer is not what Bakaláři sends (changed format, cut off). */
    data object Unreadable : BakalariError("unreadable") { private fun readResolve(): Any = Unreadable }
    /** The answer is larger than allowed. */
    data object TooLarge : BakalariError("tooLarge") { private fun readResolve(): Any = TooLarge }
    /** The class is not in the school's list any more. */
    data object ClassNotFound : BakalariError("classNotFound") { private fun readResolve(): Any = ClassNotFound }
    /** A group the user chose is not in the timetable any more: choose the groups again. */
    data object GroupsChanged : BakalariError("groupsChanged") { private fun readResolve(): Any = GroupsChanged }

    val l10nKey: String get() = "bakalari.error.$rawValue"

    companion object {
        val allCases: List<BakalariError>
            get() = listOf(
                InvalidAddress, NotSecure, Certificate, Unreachable, Moved, SignInRequired, NotPublished, Empty, Unreadable, TooLarge,
                ClassNotFound, GroupsChanged,
            )
    }
}

/**
 * A school's Bakaláři web: https, its host, a port when it is not 443, and the folder of the web app ("/" or "/bakaweb/"), kept whole
 * as the finder gives it. The only place the app reads the school's timetable from.
 */
@ConsistentCopyVisibility
data class BakalariSchool private constructor(
    val host: String,
    val port: Int?,
    /** Starts and ends with "/". */
    val path: String,
) : JSONEncodable {
    /** "host[:port]/path/": the school part of the connection's scope. */
    val key: String get() = host + (port?.let { ":$it" } ?: "") + path

    /** The address of a page of the web app, [relative] without a leading "/". */
    fun url(relative: String): String = "https://$key$relative"

    /**
     * True only for an https address on exactly this host and port, inside the web app's folder, without user, password or fragment: the
     * check before every request and for a redirect target (S2, S3). A text that is no valid address is read as Foundation repairs it
     * ("a b" = "a%20b"), so send only addresses of a [BakalariRequest] or of [BakalariRequest.Outcome.Redirect], never a raw `Location`.
     */
    fun owns(url: String): Boolean = SchoolAddress.owns(url, host, port, path)

    override fun toJSON() = jsonObject("host" to host, "port" to port, "path" to path)

    companion object : JSONDecodable<BakalariSchool> {
        /**
         * Reads a finder `schoolUrl` or what the user typed ("skola.example/bakaweb", a copied timetable or login address). http is
         * `NotSecure`; a user, a password, a local or private address, or odd characters are `InvalidAddress`. Throws [BakalariError].
         */
        fun of(address: String): BakalariSchool {
            val parts = try { SchoolAddress.parse(address) } catch (error: SchoolAddress.Failure) {
                throw if (error == SchoolAddress.Failure.NotSecure) BakalariError.NotSecure else BakalariError.InvalidAddress
            }
            var folder = parts.path
            // A copied page address keeps only the web app's folder (cut at the first page name).
            listOf("/timetable", "/login", "/next/", "/dashboard", "/api/").map { folder.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull()
                ?.let { folder = folder.substring(0, it) + "/" }
            return BakalariSchool(parts.host, parts.port, SchoolAddress.folder(folder) ?: throw BakalariError.InvalidAddress)
        }

        /** A stored school is checked again like a typed one (the connection file is outside the core's control). */
        override fun fromJSON(json: JSONValue): BakalariSchool {
            val port = json.opt("port", Decode.long)
            val address = "https://" + json.need("host", Decode.string) + (port?.let { ":$it" } ?: "") + json.need("path", Decode.string)
            return try { of(address) } catch (_: BakalariError) { throw DecodingError("not a school address") }
        }
    }
}

/** The three public views of a class timetable, as Bakaláři names them in the address. */
enum class BakalariWeekKind(val rawValue: String) {
    /** The permanent timetable ("Stálý"). */
    permanent("Permanent"),
    /** This week, with its changes ("Tento týden"). */
    actual("Actual"),
    /** Next week ("Příští týden"). */
    next("Next"),
}

/**
 * One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4). It prints
 * without its query.
 */
@ConsistentCopyVisibility
data class BakalariRequest private constructor(
    val url: String,
    val headers: Map<String, String>,
    /** The school it goes to; null = the finder. */
    val school: BakalariSchool?,
) {
    sealed interface Outcome {
        /** Read the body. */
        data object Answer : Outcome
        /** A redirect inside the same school (or the finder): the app may follow it as a GET, at most twice. */
        data class Redirect(val url: String) : Outcome
        data class Failure(val error: BakalariError) : Outcome
    }

    /**
     * What an HTTP status means for this request. The core follows nothing: a redirect to the sign-in page is `SignInRequired`, one inside
     * the same web app is `Redirect` (the app decides), one anywhere else is `Moved`.
     */
    fun outcome(status: Int, location: String?): Outcome = when (status) {
        in 200..299 -> Outcome.Answer
        in 300..399 -> {
            val target = location?.let { SchoolURL.parse(it) }?.resolved(against = SchoolURL.parse(url)!!)
            when {
                target == null -> Outcome.Failure(BakalariError.Unreadable)
                "login" in (target.host.orEmpty() + SchoolURL.decode(target.path)).lowercase() ->
                    Outcome.Failure(if (school == null) BakalariError.Moved else BakalariError.SignInRequired)
                isOwned(target.text) -> Outcome.Redirect(target.text)
                else -> Outcome.Failure(BakalariError.Moved)
            }
        }
        401, 403 -> Outcome.Failure(if (school == null) BakalariError.Unreachable else BakalariError.SignInRequired)
        404, 410 -> Outcome.Failure(if (school == null) BakalariError.Unreachable else BakalariError.NotPublished)
        408, 429, in 500..599 -> Outcome.Failure(BakalariError.Unreachable)
        else -> Outcome.Failure(BakalariError.Unreadable)
    }

    /** The largest answer this request may have (the transport stops receiving there): 2 MB from the finder, 4 MB a page. */
    val maxBytes: Int get() = if (school == null) BakalariFinder.maxBytes else BakalariPage.maxBytes

    /** The host it goes to. */
    val host: String get() = school?.host ?: BakalariFinder.host

    /** The request may be sent (S2): its address belongs to its school, or to the finder. */
    val isOwned: Boolean get() = isOwned(url)

    private fun isOwned(address: String) = school?.owns(address) ?: BakalariFinder.owns(address)

    /**
     * The GET to a redirect that [outcome] allowed: the same headers, only inside the same school folder or the finder, else null. The only way a
     * transport gets a second request from an answer (S3, S4).
     */
    fun following(redirect: Outcome.Redirect): BakalariRequest? = if (isOwned(redirect.url)) BakalariRequest(redirect.url, headers, school) else null

    override fun toString(): String = SchoolURL.parse(url)!!.let { "GET " + it.host + SchoolURL.decode(it.path).trimEnd('/') }

    companion object {
        /** Czech pages: the day names the decoder reads do not depend on the phone's language. */
        private val pageHeaders = mapOf("Accept" to "text/html", "Accept-Language" to "cs-CZ,cs;q=0.9")
        private val finderHeaders = mapOf("Accept" to "application/json")

        // Finder

        /** Every town with schools in the finder. */
        val towns = BakalariRequest("https://${BakalariFinder.host}/api/v1/municipality", finderHeaders, null)

        /**
         * The schools of one town, with their addresses. A town with a dot in its name is asked by the part before the dot (the finder
         * answers nothing for the whole name).
         */
        fun schools(inTown: String): BakalariRequest =
            BakalariRequest(towns.url + "/" + SchoolURL.escape(inTown.substringBefore('.')), finderHeaders, null)

        // A school

        /** The public timetable start page: the class list. */
        fun classList(school: BakalariSchool): BakalariRequest = BakalariRequest(school.url("Timetable/Public"), pageHeaders, school)

        /**
         * One view of one class. A class ID that is not [isClassID] is refused (`ClassNotFound`: choose the class again), so no page or stored
         * value can steer the path.
         */
        fun timetable(school: BakalariSchool, week: BakalariWeekKind, classID: String): BakalariRequest {
            if (!isClassID(classID)) throw BakalariError.ClassNotFound
            return BakalariRequest(school.url("Timetable/Public/${week.rawValue}/Class/$classID"), pageHeaders, school)
        }

        /** Bakaláři's class IDs ("1Q", "ZB"): 1…64 of `A-Z a-z 0-9 _ -`. */
        fun isClassID(id: String): Boolean =
            id.length in 1..64 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
    }
}
