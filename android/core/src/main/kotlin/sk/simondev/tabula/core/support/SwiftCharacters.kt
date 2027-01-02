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

/** Swift `Character.isLetter`, `isNumber`, `isWhitespace` of the character starting with [scalar]. (`isNumber` leaves out the Chinese numerals.) */
fun isLetter(scalar: Int): Boolean = Character.isAlphabetic(scalar)
fun isNumber(scalar: Int): Boolean = when (Character.getType(scalar).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
    else -> false
}
fun isWhitespace(scalar: Int): Boolean = Character.isSpaceChar(scalar) || scalar in 9..13 || scalar == 0x85

/** Swift `split(whereSeparator:)` by character, in one pass: a combining mark belongs to the character before it. */
inline fun String.partsWhere(isSeparator: (Int) -> Boolean): List<String> {
    val result = ArrayList<String>()
    var start = 0
    var index = 0
    var wasSeparator = true
    while (index <= length) {
        val scalar = if (index < length) codePointAt(index) else -1
        val separates = scalar < 0 || if (index > 0 && isExtending(scalar)) wasSeparator else isSeparator(scalar)
        if (separates) {
            if (!wasSeparator) result.add(substring(start, index))
        } else if (wasSeparator) {
            start = index
        }
        wasSeparator = separates
        index += if (scalar < 0) 1 else Character.charCount(scalar)
    }
    return result
}

@PublishedApi
internal fun isExtending(scalar: Int): Boolean = scalar >= 0x300 && when (Character.getType(scalar).toByte()) {
    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK -> true
    Character.COMBINING_SPACING_MARK -> scalar !in standingAlone
    else -> scalar == 0x200D || scalar == 0x0E33 || scalar == 0x0EB3
}

/** Spacing marks that join nothing (Burmese and others). */
private val standingAlone = setOf(
    0x102B, 0x102C, 0x1038, 0x1062, 0x1063, 0x1064, 0x1083, 0x108F, 0x1A61, 0x1A63, 0x1A64, 0xAA7B, 0xAA7D, 0x11720, 0x11721,
) + (0x1067..0x106D) + (0x1087..0x108C) + (0x109A..0x109C)

/** White space runs (also no-break spaces and line breaks) as one space, trimmed. */
fun String.collapsed(): String = partsWhere(::isWhitespace).joinToString(" ")
