package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.support.characters

object ShareText {
    enum class Kind { singleLine, multiLine }

    data class Sanitized(val text: String, val removedCharacters: Boolean, val shortened: Boolean)

    fun isForbidden(scalar: Int, kind: Kind): Boolean = when (scalar) {
        0x09, 0x0A -> kind == Kind.singleLine
        in 0x00..0x1F, in 0x7F..0x9F -> true
        0x2028, 0x2029 -> true
        in 0x202A..0x202E, in 0x2066..0x2069 -> true
        in 0xD800..0xDFFF -> true // lone surrogates, which a Swift string cannot hold
        in 0xFFF9..0xFFFB -> true
        in 0xFDD0..0xFDEF -> true
        else -> scalar and 0xFFFE == 0xFFFE
    }

    /** Length in Unicode scalars. */
    fun length(text: String): Int = text.codePointCount(0, text.length)

    inline fun check(text: String, limit: Int, kind: Kind = Kind.singleLine, path: () -> String) {
        var count = 0
        var index = 0
        while (index < text.length) {
            val scalar = text.codePointAt(index)
            index += Character.charCount(scalar)
            count += 1
            if (isForbidden(scalar, kind)) throw ShareError.InvalidCharacters(path())
        }
        if (count > limit) throw ShareError.StringTooLong(path(), count)
    }

    /** An open vocabulary's raw value: 1…40 ASCII letters, digits, `_`, `.`, `-`. */
    fun isValidVocabulary(raw: String): Boolean = raw.length in 1..ShareLimits.maxVocabularyLength && raw.all(::isKeyCharacter)

    internal fun isKeyCharacter(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.' || c == '-'

    fun isValidSystemImage(name: String): Boolean =
        name.length in 1..ShareLimits.maxSystemImageLength && name.all { it in 'a'..'z' || it in '0'..'9' || it == '.' }

    fun isValidEmoji(text: String): Boolean =
        length(text) in 1..ShareLimits.maxEmojiLength && text.codePoints().noneMatch { isForbidden(it, Kind.singleLine) }

    fun sanitize(text: String, limit: Int, kind: Kind = Kind.singleLine): Sanitized {
        var removed = false
        val cleaned = StringBuilder(text.length)
        var previousWasCR = false
        for (scalar in text.codePoints()) {
            val isLineBreak = scalar == 0x0D || scalar == 0x2028 || scalar == 0x2029
            when {
                // CR LF: the CR already became a LF.
                kind == Kind.multiLine && scalar == 0x0A && previousWasCR -> {}
                kind == Kind.multiLine && isLineBreak -> { cleaned.append('\n'); removed = true }
                kind == Kind.singleLine && (isLineBreak || scalar == 0x09 || scalar == 0x0A) -> { cleaned.append(' '); removed = true }
                isForbidden(scalar, kind) -> removed = true
                else -> cleaned.appendCodePoint(scalar)
            }
            previousWasCR = scalar == 0x0D
        }
        val result = cleaned.toString()
        if (length(result) <= limit) return Sanitized(result, removed, false)
        val shortened = StringBuilder()
        var count = 0
        for (character in result.characters()) {
            count += length(character)
            if (count > limit) break
            shortened.append(character)
        }
        return Sanitized(shortened.toString(), removed, true)
    }
}
