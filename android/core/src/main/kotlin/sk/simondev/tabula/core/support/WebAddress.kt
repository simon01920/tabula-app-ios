package sk.simondev.tabula.core.support

import java.net.IDN
import java.text.Normalizer
import java.util.Locale

/** Checks and normalises http(s) addresses the way Foundation's `URLComponents` does, for links the user types or pastes. */
object WebAddress {
    private val webLink = Regex("(https?)://([^/?#]*)([^?#]*)(\\?[^#]*)?(#.*)?", RegexOption.IGNORE_CASE)
    private val authority = Regex("(\\[[0-9A-Fa-f:.]+]|[^:\\[\\]@]+)(:[0-9]*)?")
    private val hostName = Regex("[A-Za-z0-9_~!$&'()*+,;=-][A-Za-z0-9._~!$&'()*+,;=-]*|\\[.*]")

    /** The address with an ASCII host and percent-encoded path, query and fragment; null when it is not one or names a user. */
    fun normalized(url: String): String? {
        val (scheme, server, path, query, fragment) = webLink.matchEntire(url)?.destructured ?: return null
        val (host, port) = authority.matchEntire(server)?.destructured ?: return null
        return "$scheme://${asciiHost(host) ?: return null}$port${encoded(path)}" +
            (if (query.isEmpty()) "" else "?" + encoded(query.drop(1))) + if (fragment.isEmpty()) "" else "#" + encoded(fragment.drop(1))
    }

    /** The host of a link (`"https://www.example.com/a"` → `"www.example.com"`), or null. */
    fun host(url: String): String? {
        val server = webLink.matchEntire(url)?.groupValues?.get(2)?.substringAfterLast('@') ?: return null
        val host = authority.matchEntire(server)?.groupValues?.get(1) ?: return null
        return if (host.contains("xn--", ignoreCase = true)) IDN.toUnicode(host) else host
    }

    /** The host as the network uses it; null for an invalid one, or one Java would silently map to another name ("ß" → "ss"). */
    private fun asciiHost(host: String): String? {
        val ascii = if (host.all { it.code < 128 }) host else {
            val normalized = Normalizer.normalize(host, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('。', '.')
            try {
                IDN.toASCII(normalized).takeIf { IDN.toUnicode(it) == normalized } ?: return null
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return ascii.takeIf(hostName::matches)
    }

    private fun encoded(text: String): String {
        val keepsPercent = Regex("%(?![0-9A-Fa-f]{2})").find(text) == null
        return buildString {
            for (byte in text.toByteArray()) {
                val c = byte.toInt().toChar()
                val isAllowed = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~!$&'()*+,;=:@/?" || c == '%' && keepsPercent
                if (isAllowed) append(c) else append("%%%02X".format(Locale.ROOT, byte))
            }
        }
    }
}
