package sk.simondev.tabula.core.bakalari

import java.net.IDN
import java.text.Normalizer
import java.util.Locale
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
    fun owns(url: String): Boolean {
        val parts = BakalariURL.parse(url) ?: return false
        return parts.isHttps && parts.host?.lowercase() == host && (if (parts.port == 443L) null else parts.port) == port?.toLong() && !parts.hasUser &&
            parts.fragment == null && parts.path.lowercase().startsWith(path.lowercase()) && parts.path.split('/').none { segment ->
                val lower = segment.lowercase()
                segment == ".." || segment == "." || "%2e" in lower || "%2f" in lower || "%5c" in lower || '\\' in segment
            }
    }

    override fun toJSON() = jsonObject("host" to host, "port" to port, "path" to path)

    companion object : JSONDecodable<BakalariSchool> {
        /**
         * Reads a finder `schoolUrl` or what the user typed ("skola.example/bakaweb", a copied timetable or login address). http is
         * `NotSecure`; a user, a password, a local or private address, or odd characters are `InvalidAddress`. Throws [BakalariError].
         */
        fun of(address: String): BakalariSchool {
            var text = address.trimBlank()
            if (text.length !in 1..300 || !text.all { it in '!'..'\u007F' }) throw BakalariError.InvalidAddress
            if ("://" !in text) text = "https://$text"
            val parts = BakalariURL.parse(text) ?: throw BakalariError.InvalidAddress
            if (!parts.isHttps) throw if (parts.scheme?.lowercase() == "http") BakalariError.NotSecure else BakalariError.InvalidAddress
            val host = parts.host?.lowercase()
            // A port too large to parse is never read as "no port".
            if (parts.hasUser || host == null || !isPublicHost(host) || parts.hasOddPort || parts.port != null && parts.port !in 1..65535) throw BakalariError.InvalidAddress
            var folder = parts.path
            // A copied page address keeps only the web app's folder (cut at the first page name).
            listOf("/timetable", "/login", "/next/", "/dashboard", "/api/").map { folder.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull()
                ?.let { folder = folder.substring(0, it) + "/" }
            if (!folder.startsWith("/")) folder = "/$folder"
            if (!folder.endsWith("/")) folder += "/"
            if (folder.length > 120 || !folder.all { BakalariURL.isUnreserved(it) || it == '/' } || "//" in folder || folder.split('/').any { it == "." || it == ".." }) {
                throw BakalariError.InvalidAddress
            }
            return BakalariSchool(host, parts.port?.toInt().takeIf { it != 443 }, folder)
        }

        /** A stored school is checked again like a typed one (the connection file is outside the core's control). */
        override fun fromJSON(json: JSONValue): BakalariSchool {
            val port = json.opt("port", Decode.long)
            val address = "https://" + json.need("host", Decode.string) + (port?.let { ":$it" } ?: "") + json.need("path", Decode.string)
            return try { of(address) } catch (_: BakalariError) { throw DecodingError("not a school address") }
        }

        private val localNames = listOf(".localhost", ".local", ".lan", ".internal", ".home.arpa", ".localdomain")

        /**
         * A DNS name of at least two labels, or a public IPv4 address in plain form; never "localhost", a local-network name (.local, .lan,
         * .internal, .localdomain, home.arpa and below it), a private, loopback or link-local address, or octets with a leading zero (read as
         * octal by some resolvers) or an international name ("xn--…", which not every parser reads alike). A name that *resolves* to a private address cannot be seen here: the transport refuses it (spec §5a). (A
         * finder answer must not make the phone talk to the user's own network.)
         */
        internal fun isPublicHost(host: String): Boolean {
            val labels = host.split('.')
            val isName = host.length <= 253 && labels.size >= 2 && labels.all { label ->
                label.length in 1..63 && label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && !label.startsWith('-') && !label.endsWith('-') &&
                    !label.startsWith("xn--")
            }
            if (!isName) return false
            if (!labels.last().all { it in '0'..'9' }) return host != "home.arpa" && localNames.none(host::endsWith)
            if (labels.any { it.length > 1 && it.startsWith('0') }) return false
            val octets = labels.mapNotNull { it.asciiInt() }
            if (labels.size != 4 || octets.size != 4 || octets.any { it > 255 }) return false
            val (a, b) = octets
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && b == 254 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127)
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
            val target = location?.let { BakalariURL.parse(it) }?.resolved(against = BakalariURL.parse(url)!!)
            when {
                target == null -> Outcome.Failure(BakalariError.Unreadable)
                "login" in (target.host.orEmpty() + BakalariURL.decode(target.path)).lowercase() ->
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

    override fun toString(): String = BakalariURL.parse(url)!!.let { "GET " + it.host + BakalariURL.decode(it.path).trimEnd('/') }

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
            BakalariRequest(towns.url + "/" + BakalariURL.escape(inTown.substringBefore('.')), finderHeaders, null)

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

/**
 * An address read the way Foundation's `URL(string:)` and `URLComponents` read it (characters that do not belong there are
 * percent-encoded, the host is decoded), so that both apps allow and refuse the same ones. `java.net.URI` is stricter and has no RFC 3986
 * `resolve`.
 */
internal class BakalariURL private constructor(
    val scheme: String?, private val authority: String?, val hasUser: Boolean, val host: String?, val port: Long?,
    /** Digits that are no number a port could have ([port] is null, as in Foundation). */
    val hasOddPort: Boolean,
    /** Percent-encoded. */
    val path: String, private val query: String?, val fragment: String?,
) {
    val isHttps: Boolean get() = scheme.equals("https", ignoreCase = true)

    val text: String
        get() = (scheme?.let { "$it:" } ?: "") + (authority?.let { "//$it" } ?: "") + path + (query?.let { "?$it" } ?: "") + (fragment?.let { "#$it" } ?: "")

    /** RFC 3986 §5.2.2; dot segments go only from a path without a host of its own, as in Foundation. */
    fun resolved(against: BakalariURL): BakalariURL = when {
        scheme != null -> this
        authority != null -> BakalariURL(against.scheme, authority, hasUser, host, port, hasOddPort, path, query, fragment)
        else -> BakalariURL(
            against.scheme, against.authority, against.hasUser, against.host, against.port, against.hasOddPort,
            when {
                path.isEmpty() -> against.path
                path.startsWith("/") -> withoutDotSegments(path)
                else -> withoutDotSegments(against.path.substringBeforeLast('/') + "/" + path)
            },
            if (path.isEmpty()) query ?: against.query else query, fragment,
        )
    }

    companion object {
        /** Null for a text that is no address. */
        fun parse(text: String): BakalariURL? {
            if (text.isEmpty()) return null
            val start = text.indexOfFirst { it in ":/?#" }
            var scheme: String? = null
            if (start >= 0 && text[start] == ':') {
                val name = text.substring(0, start)
                if (!name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+-." }) return null
                if (name.isEmpty() || name[0] in 'a'..'z' || name[0] in 'A'..'Z') scheme = name
            }
            val rest = if (scheme == null) text else text.substring(start + 1)
            val beforeFragment = rest.substringBefore('#')
            val hierarchy = beforeFragment.substringBefore('?')
            val query = if ('?' in beforeFragment) encoded(beforeFragment.substringAfter('?'), "/?") else null
            val fragment = if ('#' in rest) encoded(rest.substringAfter('#'), "/?") else null
            if (!hierarchy.startsWith("//")) return BakalariURL(scheme, null, false, null, null, false, encoded(hierarchy, "/"), query, fragment)

            val authority = hierarchy.drop(2).substringBefore('/')
            val path = encoded(hierarchy.substring(2 + authority.length), "/")
            val server = authority.substringAfterLast('@')
            val hostEnd = if (server.startsWith('[')) server.indexOf(']') + 1 else server.lastIndexOf(':').let { if (it < 0) server.length else it }
            if (server.startsWith('[') && hostEnd == 0) return null
            val port = server.substring(hostEnd)
            if (port.isNotEmpty() && (port[0] != ':' || !port.drop(1).all { it in '0'..'9' })) return null
            var host = server.substring(0, hostEnd)
            if (!host.startsWith('[')) {
                if (!host.all { it >= '\u0080' || isUnreserved(it) || it in "!$&'()*+,;=%" }) return null
                // Without a scheme Foundation does not know that it is a host name of the web, and only percent-encodes it.
                if (host.any { it >= '\u0080' }) host = if (scheme == null) encoded(host, "") else asciiHost(host) ?: return null
            }
            val name = decode(host).let { if (it.contains("xn--", ignoreCase = true)) IDN.toUnicode(it) else it }
            return BakalariURL(
                scheme, authority.substring(0, authority.length - server.length) + host + port, '@' in authority, name.ifEmpty { null }, port.drop(1).toLongOrNull(),
                port.length > 1 && port.drop(1).toLongOrNull() == null, path, query, fragment,
            )
        }

        private fun asciiHost(host: String): String? = try {
            IDN.toASCII(Normalizer.normalize(host, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('。', '.'))
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun withoutDotSegments(path: String): String {
            val out = ArrayList<String>()
            val segments = path.drop(1).split('/')
            segments.forEachIndexed { index, segment ->
                if (segment == "..") out.removeLastOrNull()
                if (segment != "." && segment != "..") out += segment else if (index == segments.size - 1) out += ""
            }
            return out.joinToString("/", prefix = "/")
        }

        fun isUnreserved(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~"

        private fun isHex(byte: Byte?) = byte != null && byte.toInt().toChar().let { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

        /** Everything that may not stand in a path or query percent-encoded; escapes already there stay. */
        private fun encoded(text: String, more: String): String = encode(text) { c, isEscape -> isUnreserved(c) || c in "!$&'()*+,;=:@" || c in more || isEscape }

        /** Percent-encoding of a path segment: everything but RFC 3986 unreserved characters. */
        fun escape(text: String): String = encode(text) { c, _ -> isUnreserved(c) }

        private inline fun encode(text: String, keeps: (Char, Boolean) -> Boolean): String = buildString(text.length) {
            val bytes = text.toByteArray()
            for ((index, byte) in bytes.withIndex()) {
                val c = (byte.toInt() and 0xFF).toChar()
                val isEscape = c == '%' && isHex(bytes.getOrNull(index + 1)) && isHex(bytes.getOrNull(index + 2))
                if (keeps(c, isEscape)) append(c) else append('%').append(c.code.toString(16).uppercase().padStart(2, '0'))
            }
        }

        /** [text] with its percent escapes decoded (broken UTF-8 replaced). */
        fun decode(text: String): String {
            if ('%' !in text) return text
            val bytes = text.toByteArray()
            val out = java.io.ByteArrayOutputStream(bytes.size)
            var index = 0
            while (index < bytes.size) {
                if (bytes[index] == '%'.code.toByte() && isHex(bytes.getOrNull(index + 1)) && isHex(bytes.getOrNull(index + 2))) {
                    out.write(String(bytes, index + 1, 2).toInt(16))
                    index += 3
                } else {
                    out.write(bytes[index].toInt())
                    index += 1
                }
            }
            return out.toByteArray().decodeToString()
        }
    }
}
