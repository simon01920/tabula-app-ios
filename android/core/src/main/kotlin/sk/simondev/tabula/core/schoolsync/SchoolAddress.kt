package sk.simondev.tabula.core.schoolsync

import java.net.IDN
import java.text.Normalizer
import java.util.Locale
import sk.simondev.tabula.core.support.*

/**
 * Address rules shared by the connectors that read a school's own web server without sign-in (Bakaláři, Optivum; ПС-Розклад shares the host rules): https only, a public
 * host, a folder that no page or stored value can steer out of (SCHOOL_SYNC §5a S2, S3).
 */
internal object SchoolAddress {
    sealed class Failure : Exception(null, null, false, false) {
        data object Invalid : Failure() { private fun readResolve(): Any = Invalid }
        data object NotSecure : Failure() { private fun readResolve(): Any = NotSecure }
    }

    /** [path] is the percent-encoded path as given (may be empty). */
    class Parts(val host: String, val port: Int?, val path: String)

    /**
     * What the user typed or a list gave ("skola.example/plan", a copied page address): `https://` is added when no scheme is given. http is
     * `NotSecure`; a user, a password, a local or private host, a bad port or odd characters are `Invalid`. The connector cuts the path to
     * its folder and checks it with [folder]. Throws [Failure].
     */
    fun parse(address: String): Parts {
        var text = address.trimBlank()
        if (text.length !in 1..300 || !text.all { it in '!'..'\u007F' }) throw Failure.Invalid
        if ("://" !in text) text = "https://$text"
        val parts = SchoolURL.parse(text) ?: throw Failure.Invalid
        if (!parts.isHttps) throw if (parts.scheme?.lowercase() == "http") Failure.NotSecure else Failure.Invalid
        val host = parts.host?.lowercase()
        // A port too large to parse is never read as "no port".
        if (parts.hasUser || host == null || !isPublicHost(host) || parts.hasOddPort || parts.port != null && parts.port !in 1..65535) throw Failure.Invalid
        return Parts(host, parts.port?.toInt().takeIf { it != 443 }, parts.path)
    }

    /**
     * [path] as a folder starting and ending with "/", or null when it is too long, has characters other than unreserved ones and "/", an
     * empty segment or a "." or ".." segment.
     */
    fun folder(path: String): String? {
        var folder = path
        if (!folder.startsWith("/")) folder = "/$folder"
        if (!folder.endsWith("/")) folder += "/"
        val isBad = folder.length > 120 || !folder.all { SchoolURL.isUnreserved(it) || it == '/' } || "//" in folder || folder.split('/').any { it == "." || it == ".." }
        return if (isBad) null else folder
    }

    /**
     * True only for an https address on exactly this host and port, inside [folder], without user, password or fragment, and without a
     * `.`/`..` segment or a segment with `%2e`, `%2f`, `%5c` or a backslash: the check before every request and for a redirect target.
     */
    fun owns(url: String, host: String, port: Int?, folder: String): Boolean {
        val parts = SchoolURL.parse(url) ?: return false
        return parts.isHttps && parts.host?.lowercase() == host && (if (parts.port == 443L) null else parts.port) == port?.toLong() && !parts.hasUser &&
            parts.fragment == null && parts.path.lowercase().startsWith(folder.lowercase()) && parts.path.split('/').none { segment ->
                val lower = segment.lowercase()
                segment == ".." || segment == "." || "%2e" in lower || "%2f" in lower || "%5c" in lower || '\\' in segment
            }
    }

    private val localNames = listOf(".localhost", ".local", ".lan", ".internal", ".home.arpa", ".localdomain")

    /**
     * A DNS name of at least two labels, or a public IPv4 address in plain form; never "localhost", a local-network name (.local, .lan,
     * .internal, .localdomain, home.arpa and below it), a private, loopback or link-local address, or octets with a leading zero (read as
     * octal by some resolvers) or an international name ("xn--…", which not every parser reads alike). A name that *resolves* to a private address cannot be seen here: the transport refuses it (SCHOOL_SYNC §5a). (A
     * finder answer must not make the phone talk to the user's own network.)
     */
    fun isPublicHost(host: String): Boolean {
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

/**
 * An address read the way Foundation's `URL(string:)` and `URLComponents` read it (characters that do not belong there are
 * percent-encoded, the host is decoded), so that both apps allow and refuse the same ones. `java.net.URI` is stricter and has no RFC 3986
 * `resolve`.
 */
internal class SchoolURL private constructor(
    val scheme: String?, private val authority: String?, val hasUser: Boolean, val host: String?, val port: Long?,
    /** Digits that are no number a port could have ([port] is null, as in Foundation). */
    val hasOddPort: Boolean,
    /** Percent-encoded. */
    val path: String, val query: String?, val fragment: String?,
) {
    val isHttps: Boolean get() = scheme.equals("https", ignoreCase = true)

    val text: String
        get() = (scheme?.let { "$it:" } ?: "") + (authority?.let { "//$it" } ?: "") + path + (query?.let { "?$it" } ?: "") + (fragment?.let { "#$it" } ?: "")

    /** RFC 3986 §5.2.2; dot segments go only from a path without a host of its own, as in Foundation. */
    fun resolved(against: SchoolURL): SchoolURL = when {
        scheme != null -> this
        authority != null -> SchoolURL(against.scheme, authority, hasUser, host, port, hasOddPort, path, query, fragment)
        else -> SchoolURL(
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
        fun parse(text: String): SchoolURL? {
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
            if (!hierarchy.startsWith("//")) return SchoolURL(scheme, null, false, null, null, false, encoded(hierarchy, "/"), query, fragment)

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
            return SchoolURL(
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
