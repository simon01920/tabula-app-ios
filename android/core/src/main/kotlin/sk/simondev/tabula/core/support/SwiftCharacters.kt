package sk.simondev.tabula.core.support

import java.text.BreakIterator

// Swift counts and cuts text in user-perceived characters (grapheme clusters), Kotlin in UTF-16 units. Use these wherever
// a limit or a position from the iOS code is in characters.

/** True when every UTF-16 unit is a character of its own: nothing combining, no surrogates, no CR LF. */
private val String.isPlain: Boolean get() = all { it < '\u0300' && it != '\r' }

/** The user-perceived characters. */
fun String.characters(): List<String> {
    if (isPlain) return map(Char::toString)
    val breaks = BreakIterator.getCharacterInstance(java.util.Locale.ROOT).also { it.setText(this) }
    val result = ArrayList<String>(length)
    var start = breaks.first()
    var end = breaks.next()
    while (end != BreakIterator.DONE) {
        result.add(substring(start, end))
        start = end
        end = breaks.next()
    }
    return result
}

/** Swift `text.count`. */
val String.characterCount: Int get() = if (isPlain) length else characters().size

/** Swift `String(text.prefix(n))`. */
fun String.prefixCharacters(n: Int): String =
    if (length <= n) this else if (isPlain) take(n) else characters().take(n).joinToString("")

/** Foundation `CharacterSet.whitespaces`. */
fun isSpace(c: Char): Boolean = c == '\t' || c == '\u200B' || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()

/** Foundation `CharacterSet.whitespacesAndNewlines`. */
fun isSpaceOrNewline(c: Char): Boolean = isSpace(c) || c in '\n'..'\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'

/** Swift `trimmingCharacters(in: .whitespaces)`. */
fun String.trimSpaces(): String = trim(::isSpace)

/** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`. */
fun String.trimBlank(): String = trim(::isSpaceOrNewline)

/** Swift `split(separator:)`: no empty parts. */
fun String.parts(separator: Char): List<String> = split(separator).filter { it.isNotEmpty() }

/** Swift `Int(text)` for unsigned text: ASCII digits only (`toIntOrNull` also reads other digits). */
fun String.asciiInt(): Int? = if (all { it in '0'..'9' }) toIntOrNull() else null
