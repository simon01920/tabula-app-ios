package sk.simondev.tabula.core.optivum

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.schoolsync.SchoolHTML

/**
 * One pass over an Optivum page's tags (no regular expressions, no search per tag): the page is decoded once, then read as UTF-8 bytes. Tag
 * and attribute names are ASCII; only text slices are turned back into strings.
 *
 * UTF-8; a page that is not valid UTF-8 is read as ISO-8859-2 or Windows-1250 when its head says so (older exports), else it is `Unreadable`:
 * never guessed into wrong letters. Throws [OptivumError].
 */
internal class OptivumHTML(answer: ByteArray) {
    class Tag(
        /** Lower-cased ("td", "span"); a closing tag has [closing] set. */
        val name: String,
        val closing: Boolean,
        /** Where the name ends; the attributes stand between it and the ">". */
        val nameEnd: Int,
        /** From "<" to after ">". */
        val start: Int,
        val end: Int,
    )

    val bytes: ByteArray

    init {
        if (answer.size > maxBytes) throw OptivumError.TooLarge
        bytes = if (isUTF8(answer)) answer else {
            val head = answer.decodeToString(0, minOf(answer.size, 2048)).lowercase()
            val table = if (SchoolHTML.find(head, "iso-8859-2") >= 0) latin2 else if (SchoolHTML.find(head, "windows-1250") >= 0) windows1250 else throw OptivumError.Unreadable
            buildString(answer.size) { for (byte in answer) append(if (byte < 0) table[byte + 128] else byte.toInt().toChar()) }.toByteArray()
        }
    }

    /** The first tag at or after [from], skipping comments; null when there is none or it never closes. */
    fun tag(from: Int, to: Int = bytes.size): Tag? {
        var index = from
        while (index < to) {
            val open = find(OPEN, index, to)
            if (open < 0) return null
            if (open + 4 <= to && bytes[open + 1] == '!'.code.toByte() && bytes[open + 2] == DASH && bytes[open + 3] == DASH) { // <!-- … -->
                index = open + 4
                while (true) {
                    index = find(DASH, index, to)
                    if (index < 0 || index + 3 > to) return null
                    if (bytes[index + 1] == DASH && bytes[index + 2] == CLOSE) break
                    index += 1
                }
                index += 3
                continue
            }
            var cursor = open + 1
            val closing = cursor < to && bytes[cursor] == SLASH
            if (closing) cursor += 1
            val nameStart = cursor
            while (cursor < to && (isLetter(bytes[cursor]) || bytes[cursor] in '0'.code..'9'.code)) cursor += 1
            if (cursor == nameStart || !isLetter(bytes[nameStart])) {
                index = open + 1
                continue
            }
            val close = find(CLOSE, cursor, to)
            if (close < 0) return null
            return Tag(string(nameStart, cursor).lowercase(), closing, cursor, open, close + 1)
        }
        return null
    }

    /** The value of attribute [name] (ASCII lower case, any case on the page) in double, single or no quotes. */
    fun attribute(name: String, of: Tag): String? {
        var index = of.nameEnd
        var end = of.end - 1
        if (end > index && bytes[end - 1] == SLASH) end -= 1 // "<br/>"
        fun spaces() { while (index < end && isSpace(bytes[index])) index += 1 }
        while (index < end) {
            spaces()
            val nameStart = index
            while (index < end && !isSpace(bytes[index]) && bytes[index] != EQUALS) index += 1
            val found = index - nameStart == name.length && name.indices.all { lower(bytes[nameStart + it]) == name[it].code }
            spaces()
            if (index >= end || bytes[index] != EQUALS) {
                if (found) return ""
                if (index == nameStart) index += 1
                continue
            }
            index += 1
            spaces()
            var valueStart = index
            val valueEnd: Int
            if (index < end && (bytes[index] == '"'.code.toByte() || bytes[index] == '\''.code.toByte())) {
                valueStart = index + 1
                valueEnd = find(bytes[index], valueStart, end).let { if (it < 0) end else it }
                index = minOf(valueEnd + 1, end)
            } else {
                while (index < end && !isSpace(bytes[index])) index += 1
                valueEnd = index
            }
            if (found) return SchoolHTML.text(string(valueStart, valueEnd))
        }
        return null
    }

    /** The text between [start] and [end] with tags removed, character references read and whitespace folded. */
    fun text(start: Int, end: Int): String = ICSExpansion.cleanAsWritten(SchoolHTML.text(string(start, end)))

    fun string(start: Int, end: Int): String = bytes.decodeToString(start, end)

    /**
     * True when a `<meta name="description">` or `<meta name="generator">` of the page names Optivum, as every page the program writes does
     * ("… utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN").
     */
    val isOptivum: Boolean
        get() {
            var tag = tag(0)
            while (tag != null && tag.name != "body") {
                if (tag.name == "meta" && !tag.closing && attribute("name", tag)?.lowercase() in setOf("description", "generator") &&
                    SchoolHTML.find(attribute("content", tag).orEmpty().lowercase(), "optivum") >= 0
                ) return true
                tag = tag(tag.end)
            }
            return false
        }

    private fun find(byte: Byte, from: Int, to: Int): Int {
        for (index in from until to) if (bytes[index] == byte) return index
        return -1
    }

    companion object {
        /** A real page is 5–15 kB. */
        const val maxBytes = 2 * 1024 * 1024

        private const val OPEN = '<'.code.toByte()
        private const val CLOSE = '>'.code.toByte()
        private const val DASH = '-'.code.toByte()
        private const val SLASH = '/'.code.toByte()
        private const val EQUALS = '='.code.toByte()

        private fun lower(byte: Byte): Int = if (byte in 'A'.code..'Z'.code) byte + 32 else byte.toInt()
        private fun isLetter(byte: Byte) = lower(byte) in 'a'.code..'z'.code
        private fun isSpace(byte: Byte) = byte in 9..13 && byte != 11.toByte() || byte == 32.toByte()

        private fun isUTF8(bytes: ByteArray): Boolean = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: CharacterCodingException) {
            false
        }

        // Bytes 0x80…0xFF. Android guarantees only the UTF charsets, ASCII and ISO-8859-1, so the two tables are our own.
        internal val latin2 = String(CharArray(32) { (0x80 + it).toChar() }) +
            "\u00A0Ą˘Ł¤ĽŚ§¨ŠŞŤŹ\u00ADŽŻ°ą˛ł´ľśˇ¸šşťź˝žżŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙"
        internal val windows1250 = "€\u0081‚\u0083„…†‡\u0088‰Š‹ŚŤŽŹ\u0090‘’“”•–—\u0098™š›śťžź\u00A0ˇ˘Ł¤Ą¦§¨©Ş«¬\u00AD®Ż°±˛ł´µ¶·¸ąş»Ľ˝ľż" +
            "ŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙"
    }
}
