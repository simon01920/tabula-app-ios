package sk.simondev.tabula.core.optivum

import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.support.*

/**
 * The classes of a plan, from `lista.html` (or an `index.html` that carries the list) in any of the three layouts Optivum writes: a plain
 * list of links (`<ul><li><a href="plany/o1.html">1a</a>`), an expandable list (the same links inside `<div>`s or a table, opened by script)
 * and a form (`<select name="oddzialy"><option value="plany/o1.html">1a</option>`; a bare number as the value is read as the same page). Only
 * the class pages (`o`) are kept; teacher (`n`) and room (`s`) pages are not read.
 */
data class OptivumClassList(
    /** In the page's order; a number or a name listed twice is kept once per (name, number). */
    val classes: List<Entry>,
) {
    data class Entry(
        /** "2A", "3A/B 3TA/TB": what the connection is known by (class numbers move between plan versions). */
        val name: String,
        /** The page `plany/o<number>.html`. */
        val number: Int,
    ) : JSONEncodable {
        override fun toJSON() = jsonObject("name" to name, "number" to number)

        companion object : JSONDecodable<Entry> {
            internal val numbers = 1..99_999

            /** A stored entry is range-checked again (the number goes into a path). */
            override fun fromJSON(json: JSONValue): Entry {
                val entry = Entry(json.need("name", Decode.string), json.need("number", Decode.int))
                if (entry.number !in numbers || entry.name.isEmpty() || entry.name.toByteArray().size > 400) throw DecodingError("not a class entry")
                return entry
            }
        }
    }

    /**
     * The class known by exactly this name. Gone, or two classes with the name: `ClassNotFound`, so the app asks which class it is: never a
     * silent switch to another class. Throws [OptivumError].
     */
    fun entry(named: String): Entry {
        val name = ICSExpansion.cleanAsWritten(named) // names on pages are read with whitespace collapsed
        val numbers = classes.filter { nfc(it.name) == nfc(name) }.mapTo(HashSet()) { it.number }
        return Entry(name, numbers.singleOrNull() ?: throw OptivumError.ClassNotFound)
    }

    companion object {
        internal const val maxClasses = 2_000

        /**
         * A page that is not Optivum's is `NotOptivum`; an Optivum page without classes (a frameset, a list of teachers only) is `NotPublished`.
         * Throws [OptivumError].
         */
        fun read(answer: ByteArray): OptivumClassList {
            val html = OptivumHTML(answer)
            if (!html.isOptivum) throw OptivumError.NotOptivum
            val classes = ArrayList<Entry>()
            val seen = HashSet<Entry>()
            var number: Int? = null // of the open link or option
            var start = 0
            var inSelect = false
            fun close(end: Int) {
                val entry = Entry(html.text(start, end), number ?: return)
                number = null
                if (entry.name.isEmpty() || !seen.add(entry.copy(name = nfc(entry.name)))) return
                if (classes.size >= maxClasses) throw OptivumError.TooLarge
                classes += entry
            }
            fun open(tag: OptivumHTML.Tag, page: Int?) {
                number = page
                start = tag.end
            }
            fun classNumber(page: Page?) = page?.takeIf { it.kind == 'o' }?.number
            var tag = html.tag(0)
            while (tag != null) {
                if (tag.name in ends) close(tag.start)
                if (!tag.closing) when (tag.name) {
                    "a" -> open(tag, html.attribute("href", tag)?.let { classNumber(page(it)) })
                    "select" -> inSelect = html.attribute("name", tag)?.let(ImportText::fold) == "oddzialy"
                    "option" -> if (inSelect) open(tag, html.attribute("value", tag)?.let { classNumber(page(it)) ?: number(it) })
                } else if (tag.name == "select") {
                    inSelect = false
                }
                tag = html.tag(tag.end)
            }
            close(html.bytes.size)
            if (classes.isEmpty()) throw OptivumError.NotPublished
            return OptivumClassList(classes)
        }

        private val ends = setOf("a", "select", "option", "li", "ul", "br", "div", "td", "tr", "table")

        internal data class Page(val kind: Char, val number: Int)

        /**
         * `plany/[ons][0-9]{1,5}.html` exactly (no leading zero, no query, no other folder or host): the only page addresses a list may give.
         * Anything else is refused, so no page can steer a request.
         */
        internal fun page(href: String): Page? {
            if (!href.startsWith("plany/") || !href.endsWith(".html") || href.length < "plany/o1.html".length) return null
            val kind = href[6].takeIf { it in "ons" } ?: return null
            return Page(kind, number(href.substring(7, href.length - 5)) ?: return null)
        }

        /** 1…99999 written in 1–5 ASCII digits without a leading zero. */
        private fun number(text: String): Int? = if (text.length in 1..5 && !text.startsWith('0')) text.asciiInt() else null
    }
}
