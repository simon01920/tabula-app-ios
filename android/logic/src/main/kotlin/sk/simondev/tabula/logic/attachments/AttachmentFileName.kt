package sk.simondev.tabula.logic.attachments

import sk.simondev.tabula.core.support.characters
import sk.simondev.tabula.core.support.isSpaceOrNewline
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.trimBlank
import java.net.IDN
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sanitises file names into a single safe path component. Files are stored as `Attachments/<attachment UUID>/<sanitized name>`; a name may
 * arrive from another device through sync, so every name read back is re-checked with [isSafeStoredName] before it is joined to a path.
 */
object AttachmentFileName {
    /** Maximum length of a stored name in UTF-8 bytes (file systems allow 255). */
    const val maxUTF8Length = 120
    /** Longest extension kept (ASCII letters and digits only). */
    const val maxExtensionLength = 10
    /** Base name used when nothing usable is left. */
    const val fallbackBase = "attachment"

    private const val forbidden = "/\\:*?\"<>|"

    /**
     * A single safe path component derived from [raw]:
     * - Unicode NFC (a name typed on another device compares equal);
     * - only the last path component (`../../x` → `x`, `a\b` → `b`);
     * - control, format (bidi override) and `/ \ : * ? " < > |` characters become `_`;
     * - leading/trailing whitespace and dots removed (no hidden files, never `.` or `..`);
     * - the extension is kept; the base is shortened on character boundaries so the whole name fits [maxUTF8Length] bytes;
     * - empty → `attachment` (+ [fallbackExtension] when the raw name had none).
     */
    fun sanitize(raw: String, fallbackExtension: String? = null): String {
        val component = Normalizer.normalize(raw, Normalizer.Form.NFC).split('/', '\\').lastOrNull { it.isNotEmpty() }.orEmpty()
        val cleaned = trimmed(
            buildString { component.codePoints().forEach { appendCodePoint(if (isUnsafe(it)) '_'.code else it) } },
        )
        val own = cleaned.substringAfterLast('.', "").takeIf(::isValidExtension)
        val extension = own ?: fallbackExtension?.takeIf(::isValidExtension)
        val suffix = extension?.let { ".$it" }.orEmpty()
        val base = trimmed(if (own == null) cleaned else cleaned.substringBeforeLast('.')).ifEmpty { fallbackBase }
        // Truncation can expose trailing spaces and dots again.
        return trimmed(truncated(base, maxUTF8Length - suffix.length)).ifEmpty { fallbackBase } + suffix
    }

    /**
     * A language-neutral generated name, `<prefix>-<yyyyMMdd>-<HHmmss>.<ext>` in [timeZone], for photos and voice notes that have no name of
     * their own. The display title is localised separately.
     */
    fun generated(prefix: String, fileExtension: String, date: Instant, timeZone: ZoneId): String =
        sanitize("$prefix-${stamp.format(date.atZone(timeZone))}", fallbackExtension = fileExtension)

    private val stamp = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT)

    /** True when [name] is exactly what [sanitize] would produce for it (one safe component, within limits). */
    fun isSafeStoredName(name: String): Boolean = name.isNotEmpty() && sanitize(name) == name

    /** The kept extension of a sanitised name, lowercased (`"Board.JPG"` → `"jpg"`), or null. */
    fun pathExtension(of: String): String? = of.substringAfterLast('.', "").takeIf(::isValidExtension)?.lowercase(Locale.ROOT)

    private fun isValidExtension(candidate: String): Boolean =
        candidate.length in 1..maxExtensionLength && candidate.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    private fun trimmed(text: String): String = text.trim { it == '.' || isSpaceOrNewline(it) }

    private fun isUnsafe(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        // Keep the joiners and tag characters that emoji sequences need; replace bidi overrides, BOM etc.
        Character.FORMAT -> codePoint != 0x200C && codePoint != 0x200D && codePoint !in 0xE0020..0xE007F
        Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE, Character.UNASSIGNED,
        Character.PRIVATE_USE -> true
        else -> codePoint < 128 && codePoint.toChar() in forbidden
    }

    private fun truncated(text: String, maxUTF8: Int): String {
        if (text.toByteArray().size <= maxUTF8) return text
        var used = 0
        return text.characters().takeWhile { used += it.toByteArray().size; used <= maxUTF8 }.joinToString("")
    }
}

/**
 * Apple's uniform type identifiers for common extensions: `AttachmentRef.contentType` holds one on every device, so backups and sync agree.
 */
object AttachmentContentType {
    /** Generic data. */
    const val generic = "public.data"

    private val byExtension = mapOf(
        "jpg" to "public.jpeg", "jpeg" to "public.jpeg", "png" to "public.png", "heic" to "public.heic", "heif" to "public.heif",
        "gif" to "com.compuserve.gif", "tif" to "public.tiff", "tiff" to "public.tiff", "webp" to "org.webmproject.webp",
        "pdf" to "com.adobe.pdf", "txt" to "public.plain-text", "rtf" to "public.rtf", "csv" to "public.comma-separated-values-text",
        "m4a" to "com.apple.m4a-audio", "mp3" to "public.mp3", "wav" to "com.microsoft.waveform-audio", "mov" to "com.apple.quicktime-movie",
        "mp4" to "public.mpeg-4", "zip" to "public.zip-archive", "doc" to "com.microsoft.word.doc",
        "docx" to "org.openxmlformats.wordprocessingml.document", "xls" to "com.microsoft.excel.xls",
        "xlsx" to "org.openxmlformats.spreadsheetml.sheet", "ppt" to "com.microsoft.powerpoint.ppt",
        "pptx" to "org.openxmlformats.presentationml.presentation", "pages" to "com.apple.iwork.pages.sffpages",
        "numbers" to "com.apple.iwork.numbers.sffnumbers", "key" to "com.apple.iwork.keynote.sffkey", "ics" to "com.apple.ical.ics",
        "md" to "net.daringfireball.markdown",
    )

    /** [provided] when it is a plausible identifier (a MIME type is not), else the type for the name's extension, else `public.data`. */
    fun resolve(provided: String?, fileName: String): String {
        val type = provided?.trimBlank().orEmpty()
        if (type.isNotEmpty() && type.length <= 200 && type.none { it == '/' || isSpaceOrNewline(it) }) return type
        return byExtension[AttachmentFileName.pathExtension(fileName)] ?: generic
    }
}

/** Link attachments: only http(s), validated, never opened without the user's confirmation. */
object AttachmentLink {
    /** Longest accepted URL (characters). */
    const val maxLength = 2_048

    private val webLink = Regex("(https?)://([^/?#]*)([^?#]*)(\\?[^#]*)?(#.*)?", RegexOption.IGNORE_CASE)
    private val authority = Regex("(\\[[0-9A-Fa-f:.]+]|[^:\\[\\]@]+)(:[0-9]*)?")
    private val hostName = Regex("[A-Za-z0-9_~!$&'()*+,;=-][A-Za-z0-9._~!$&'()*+,;=-]*|\\[.*]")
    private val foreignScheme = Regex("([\\p{L}\\p{M}+.-]+):(.*)")
    private val port = Regex("[0-9]+(/.*)?")

    /**
     * The normalised URL for [input], or null when it is not an acceptable web link: trimmed; no whitespace/control characters inside; a
     * missing scheme becomes `https://` (only when the text has no other scheme, so `javascript:…`, `file:…`, `tel:…` stay rejected); a host is
     * required; user info (`https://bank.com@evil.example`) is rejected because it disguises the real host in the confirmation dialog.
     */
    fun validated(input: String): String? {
        val text = input.trimBlank()
        if (text.isEmpty() || text.characterCount > maxLength) return null
        if (text.any { isSpaceOrNewline(it) || Character.getType(it).toByte().let { type -> type == Character.CONTROL || type == Character.FORMAT } }) return null
        val candidate = if ("://" in text) text else if (hasForeignScheme(text)) return null else "https://$text"
        val (scheme, server, path, query, fragment) = webLink.matchEntire(candidate)?.destructured ?: return null
        val (host, port) = authority.matchEntire(server)?.destructured ?: return null
        return "$scheme://${asciiHost(host) ?: return null}$port${encoded(path)}" +
            (if (query.isEmpty()) "" else "?" + encoded(query.drop(1))) + if (fragment.isEmpty()) "" else "#" + encoded(fragment.drop(1))
    }

    /** The host of a stored link (`"https://www.example.com/a"` → `"www.example.com"`), or null. */
    fun host(of: String?): String? {
        val server = of?.let { webLink.matchEntire(it) }?.groupValues?.get(2)?.substringAfterLast('@') ?: return null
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

    /** True when [text] starts with `<scheme>:` that is not `<host>:<port>` (e.g. `mailto:x`). */
    private fun hasForeignScheme(text: String): Boolean {
        val (prefix, rest) = foreignScheme.matchEntire(text)?.destructured ?: return false
        return !(port.matches(rest) && ('.' in prefix || prefix.equals("localhost", ignoreCase = true)))
    }
}
