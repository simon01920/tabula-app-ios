package sk.simondev.tabula.core.edupage

import java.util.Base64
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.share.ShareText
import sk.simondev.tabula.core.support.*

/**
 * Lenient reading of EduPage answers: every value may be missing, of another type, or a number written as text. What cannot be read
 * becomes null or an empty list and is left out by the callers. A JSON `true` counts as 1, as in Foundation.
 */
internal object EduPageJSON {
    /** Largest answer accepted, in bytes (the transport caps downloads the same way). */
    const val maxBytes = 8 * 1024 * 1024

    /** The JSON object of an answer; also accepts the `eqz:` + base64 form. Throws [EduPageError]. */
    fun parse(answer: ByteArray): JSONValue.Object {
        if (answer.size > maxBytes) throw EduPageError.TooLarge
        val data = if (!startsWith(answer, "eqz:")) answer else base64(answer.copyOfRange(4, answer.size)) ?: throw EduPageError.Unreadable
        return try {
            TabulaJSON.parse(data, strict = false, lastKeyWins = true) as? JSONValue.Object
        } catch (_: DecodingError) {
            null
        } ?: throw EduPageError.Unreadable
    }

    private fun startsWith(data: ByteArray, text: String) = data.size >= text.length && text.indices.all { data[it].toInt() == text[it].code }

    /** Other characters are skipped; the padding must be there. */
    private fun base64(data: ByteArray): ByteArray? {
        val text = data.filter { val c = it.toInt().toChar(); c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "+/=" }.toByteArray()
        return if (text.size % 4 != 0) null else try { Base64.getDecoder().decode(text) } catch (_: IllegalArgumentException) { null }
    }

    fun obj(value: JSONValue?): JSONValue.Object? = value as? JSONValue.Object
    fun array(value: JSONValue?): List<JSONValue> = (value as? JSONValue.Array)?.items.orEmpty()
    fun objects(value: JSONValue?): List<JSONValue.Object> = array(value).filterIsInstance<JSONValue.Object>()

    /** Text, or an integer written as a number. */
    fun string(value: JSONValue?): String? = when (value) {
        is JSONValue.Text -> value.value
        is JSONValue.Integer -> value.value.toString()
        is JSONValue.Bool -> if (value.value) "1" else "0"
        else -> null // the parser already made every whole number an `Integer`
    }

    /** Text that is not empty after trimming. */
    fun text(value: JSONValue?): String? = string(value)?.trimBlank()?.ifEmpty { null }

    fun int(value: JSONValue?): Long? = when (value) {
        is JSONValue.Integer -> value.value
        is JSONValue.Real -> if (kotlin.math.abs(value.value) < 1e9) value.value.toLong() else null
        is JSONValue.Bool -> if (value.value) 1 else 0
        is JSONValue.Text -> value.value.trimSpaces().swiftInt()
        else -> null
    }

    fun double(value: JSONValue?): Double? = when (value) {
        is JSONValue.Integer -> value.value.toDouble()
        is JSONValue.Real -> value.value
        is JSONValue.Bool -> if (value.value) 1.0 else 0.0
        is JSONValue.Text -> value.value.trimSpaces().replace(',', '.').swiftDouble()
        else -> null
    }

    /** `true`, 1, "1" and "true" are true. */
    fun bool(value: JSONValue?): Boolean = int(value)?.let { it != 0L } ?: (value?.stringValue?.lowercase() == "true")

    /** A list of IDs (texts or numbers); a single value counts as a list of one. */
    fun strings(value: JSONValue?): List<String> =
        if (value is JSONValue.Array) value.items.mapNotNull(::string) else listOfNotNull(string(value))

    fun date(value: JSONValue?): LocalDate? = string(value)?.let { LocalDate.parse(it.prefixCharacters(10)) }

    /** "7:50" as well as "07:50". */
    fun time(value: JSONValue?): LocalTime? = text(value)?.let { LocalTime.parse(if (it.length == 4) "0$it" else it) }

    /** Periods a lesson takes. */
    fun span(value: JSONValue?): Int = (int(value) ?: 1).coerceIn(1, ShareLimits.maxSpan.toLong()).toInt()

    // JSON inside pages

    /**
     * The JSON argument of the first call of `function(` in a page (e.g. `znamkyStudentViewer(` or `homeworklist(`), or the value after
     * `var props =`. Cut by balanced brackets outside strings, never by searching for `);`, which may be in a value.
     */
    fun embedded(page: ByteArray, after: String): ByteArray? {
        if (page.size > maxBytes) return null
        val needle = after.toByteArray()
        fun skipSpaces(from: Int): Int {
            var index = from
            while (index < page.size && page[index].toInt().toChar() in " \t\n\r") index += 1
            return index
        }
        var from = 0
        // A page that names the call many times (in strings, scripts) costs a few cuts, never one per occurrence.
        repeat(64) {
            val found = find(needle, page, from) ?: return null
            from = found + needle.size
            var start = skipSpaces(from)
            if (start < page.size && page[start] == '('.code.toByte()) start = skipSpaces(start + 1) // "call (" as well as "call("
            if (start < page.size && page[start].toInt().toChar() in "{[") balancedEnd(page, start)?.let { return page.copyOfRange(start, it + 1) }
        }
        return null
    }

    fun find(needle: ByteArray, bytes: ByteArray, from: Int): Int? {
        if (needle.isEmpty()) return null
        for (index in from..bytes.size - needle.size) {
            if (needle.indices.all { bytes[index + it] == needle[it] }) return index
        }
        return null
    }

    /**
     * Index of the bracket that closes the one at [start], skipping strings (with escapes); null when it never closes or nests deeper
     * than `TabulaJSON.maxNestingDepth`.
     */
    fun balancedEnd(bytes: ByteArray, start: Int): Int? {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (index in start until bytes.size) {
            val char = bytes[index].toInt().toChar()
            if (inString) {
                if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') inString = false
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> stack += '}'
                '[' -> stack += ']'
                '}', ']' -> {
                    if (stack.removeLastOrNull() != char) return null
                    if (stack.isEmpty()) return index
                }
                else -> {}
            }
            if (stack.size > TabulaJSON.maxNestingDepth) return null
        }
        return null
    }

    /** The object of a page call, e.g. `embeddedObject(page, call = "homeworklist")`. Throws [EduPageError]. */
    fun embeddedObject(page: ByteArray, call: String): JSONValue.Object = parse(embedded(page, call) ?: throw EduPageError.Unreadable)

    /** A clean single-line name (share text rules, spaces joined, 100 scalars). */
    fun name(value: JSONValue?): String? = text(value)?.let(ICSExpansion::cleanAsWritten)?.ifEmpty { null }

    /** Clean multi-line notes (share text rules, 4000 scalars). */
    fun notes(value: JSONValue?): String? =
        text(value)?.let { ShareText.sanitize(it, ShareLimits.maxNotesLength, ShareText.Kind.multiLine).text.trimBlank() }?.ifEmpty { null }
}
