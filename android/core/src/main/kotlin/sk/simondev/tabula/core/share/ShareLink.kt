package sk.simondev.tabula.core.share

@ConsistentCopyVisibility
data class ShareConfiguration private constructor(val domain: String) {
    companion object {
        const val defaultDomain = "tabula.simondev.app"
        val default = ShareConfiguration(defaultDomain)

        /** Null unless [domain] is a plain host name with at least two labels. */
        fun of(domain: String): ShareConfiguration? {
            val lowered = ShareLink.asciiLowercase(domain)
            return if (isValidHost(lowered)) ShareConfiguration(lowered) else null
        }

        fun isValidHost(host: String): Boolean {
            if (host.length !in 1..253) return false
            val labels = host.split('.')
            return labels.size >= 2 && labels.all { label ->
                label.length in 1..63 && label.first() != '-' && label.last() != '-' &&
                    label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
            }
        }
    }
}

sealed interface ShareLink {
    data class Inline(val envelope: String) : ShareLink
    data class Short(val code: ShortCode) : ShareLink

    fun urlString(configuration: ShareConfiguration = ShareConfiguration.default): String = when (this) {
        is Inline -> "https://${configuration.domain}/t#$envelope"
        is Short -> "https://${configuration.domain}/c/${code.rawValue}"
    }

    companion object {
        fun parse(text: String, configuration: ShareConfiguration = ShareConfiguration.default): ShareLink {
            // Bound the work before looking at the text (whitespace around a maximal link is still accepted).
            if (text.length > 2 * ShareLimits.maxLinkBytes || text.toByteArray().size > 2 * ShareLimits.maxLinkBytes) throw ShareError.InvalidLink
            val link = text.trim(::isWhitespace)
            if (link.length > ShareLimits.maxLinkBytes || !link.all { it in '\u0021'..'\u007E' }) throw ShareError.InvalidLink
            val scheme = "https://"
            if (link.length <= scheme.length || asciiLowercase(link.take(scheme.length)) != scheme) throw ShareError.InvalidLink
            val rest = link.drop(scheme.length)
            val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
            if (asciiLowercase(authority) != configuration.domain) throw ShareError.InvalidLink
            val afterAuthority = rest.drop(authority.length)
            val path = afterAuthority.substringBefore('#').substringBefore('?')
            val fragment = if ('#' in afterAuthority) afterAuthority.substringAfter('#') else null
            if (path == "/t") {
                if (fragment.isNullOrEmpty() || !fragment.all { it == '.' || Base64URL.value(it.code.toByte()) != null }) throw ShareError.InvalidLink
                return Inline(fragment)
            }
            if (path.startsWith("/c/") && fragment == null) ShortCode.of(path.drop(3))?.let { return Short(it) }
            throw ShareError.InvalidLink
        }

        /** Only A–Z change: a host with other letters must not turn into ours. */
        internal fun asciiLowercase(text: String): String = text.map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")
    }
}
