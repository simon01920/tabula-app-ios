package sk.simondev.tabula.core.schoolsync

import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.support.isExtending

/** HTML helpers shared by the connectors that read a school's public web pages (Bakaláři, Optivum). */
internal object SchoolHTML {
    /**
     * Where [needle] (ASCII) starts in [text] between [from] and [until], or -1. As in Swift, a last character that carries a combining
     * mark is another character, so `">" + "´"` closes no tag. A single character (`firstIndex(of:)` there) is another
     * one also when a sign before it takes it to itself; longer texts (`range(of:)`) do not look at that.
     */
    fun find(text: String, needle: String, from: Int = 0, until: Int = text.length): Int {
        var index = text.indexOf(needle, from)
        while (index >= 0) {
            val end = index + needle.length
            if (end > until) return -1
            if ((index == from || needle.length > 1 || !extends(text, index)) && (end == until || !extends(text, end))) return index
            index = text.indexOf(needle, index + 1)
        }
        return -1
    }

    /**
     * The scalar at [index] belongs to the character before it, as Swift's `Character` joins them. shortcut: the pairs that can meet a tag,
     * a reference or a comma (accents, joiners, emoji, signs that take the next one to themselves), not the whole Unicode table.
     */
    fun extends(text: String, index: Int): Boolean {
        if (index >= text.length) return false
        if (index > 0 && text[index - 1] >= '\u0600' && !text[index].isISOControl() && text.codePointBefore(index) in prepended) return true
        if (text[index] < '\u0300') return false
        val scalar = text.codePointAt(index)
        return isExtending(scalar) || scalar == 0x200C || scalar in 0xFF9E..0xFF9F ||
            scalar in 0x1F3FB..0x1F3FF || scalar in 0xE0020..0xE007F
    }

    /** Grapheme_Cluster_Break=Prepend: Arabic number signs and the like. */
    private val prepended = (0x0600..0x0605) + (0x11A84..0x11A89) + setOf(
        0x06DD, 0x070F, 0x0890, 0x0891, 0x08E2, 0x0D4E, 0x110BD, 0x110CD, 0x111C2, 0x111C3, 0x113D1, 0x1193F, 0x11941, 0x11A3A, 0x11D46, 0x11F02,
    )

    private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
    private val hexadecimal = Regex("[+-]?[0-9A-Fa-f]+")

    /** Text with its tags removed and character references ("&#225;", "&amp;") turned into characters. */
    fun text(html: String): String {
        val out = StringBuilder(html.length)
        var index = 0
        while (index < html.length) {
            val c = html[index]
            if ((c == '<' || c == '&') && !extends(html, index) && !extends(html, index + 1)) {
                if (c == '<') {
                    // A "<" that never closes ends the text: one pass, never a search per "<".
                    val end = find(html, ">", index)
                    if (end < 0) break
                    out.append(' ')
                    index = end + 1
                    continue
                }
                val end = referenceEnd(html, index)
                val text = if (end < 0) null else reference(html.substring(index + 1, end))
                if (text != null) {
                    out.append(text)
                    index = end + 1
                    continue
                }
            }
            out.append(c)
            index += 1
        }
        return out.toString()
    }

    /** The ";" (or the Greek question mark, its canonical equal) among the 12 characters from [start] on, or -1. */
    private fun referenceEnd(html: String, start: Int): Int {
        var count = 0
        var index = start
        while (index < html.length) {
            if (!extends(html, index) && !(html[index] == '\n' && html[index - 1] == '\r')) count += 1
            if (count > 12) return -1
            if ((html[index] == ';' || html[index] == '\u037E') && !extends(html, index) && !extends(html, index + 1)) return index
            index += Character.charCount(html.codePointAt(index))
        }
        return -1
    }

    private fun reference(name: String): String? {
        if (!name.startsWith("#")) return named[name]
        val digits = name.drop(1)
        val value = if (digits.startsWith("x", ignoreCase = true)) digits.drop(1).takeIf(hexadecimal::matches)?.toLong(16) else digits.swiftInt()
        if (value == null || value !in 0..0x10FFFF || value in 0xD800..0xDFFF) return null
        return String(Character.toChars(value.toInt()))
    }
}
