package sk.simondev.tabula.core.optivum

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.schoolsync.SchoolHTML
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.*

/**
 * A class page (`plany/o<n>.html`): the class name, a table of days × periods (`td.nr` number, `td.g` "8:00- 8:45", `td.l` lessons),
 * "Obowiązuje od: …" and "wygenerowano …". A cell holds no lesson (`&nbsp;`), one, or several split by `<br>`; a lesson is
 * `<span class="p">subject[-1/2]</span>`, the teacher `.n` and the room `.s` as `<a>` or `<span>`, a group mark after the subject ("-2/4",
 * "-r"), a code of a group across classes (`<span class="p">#w07</span>`), or plain text ("koło matematyczne").
 */
data class OptivumClassPage(
    /** The name on the page ("2A"). */
    val className: String,
    val days: List<Weekday>,
    val rows: List<Row>,
    /** Only cells with lessons. */
    val cells: List<Cell>,
    /**
     * "Obowiązuje od" as a date, and as written ("3 lutego 2027 zaktualizowany"). Can be years wrong: show it, never date lessons by it.
     */
    val validFrom: LocalDate?,
    val validityText: String?,
    /** "wygenerowano 29.01.2027". */
    val generated: LocalDate?,
    /** Lesson parts without a subject, left out. */
    val unreadable: Int,
) {
    data class Row(
        /** What the school calls the period ("0", "1"). */
        val label: String,
        /** Null when the row's times cannot be read. */
        val start: LocalTime?,
        val end: LocalTime?,
    )

    data class Lesson(
        /** The subject as written ("j.niemiecki", "wf dz."), or a plain-text cell as it is. */
        val subject: String,
        /** The group mark ("1/2", "r"); else the code of a group across classes ("#w07"); null = the whole class. */
        val group: String? = null,
        /** The code of a group across classes ("#e01"), also when the lesson has a group mark. */
        val code: String? = null,
        /** Usually the teacher's code ("Qa"). */
        val teacher: String? = null,
        val room: String? = null,
    ) {
        /** Without names. */
        override fun toString(): String = "Lesson"
    }

    data class Cell(
        val weekday: Weekday,
        /** Index into [rows]. */
        val row: Int,
        /** Rows covered (a merged cell). */
        val span: Int,
        val lessons: List<Lesson>,
    )

    /** Without the names on the page. */
    override fun toString(): String = "OptivumClassPage(${cells.sumOf { it.lessons.size }} lessons)"

    private class RawCell(val isHeader: Boolean, val kind: String, val columns: Int, val rows: Int, val start: Int) {
        var end = start
    }

    /** Text of one span or link ([element], -1 = of none), of class [kind]. */
    private class Piece(val kind: Char?, val element: Int, val text: StringBuilder)

    internal class CellLessons(val lessons: List<Lesson>, val unreadable: Int)

    companion object {
        internal const val maxRows = 60
        internal const val maxCells = 1_000
        internal const val maxLessonsPerCell = 16

        /** Polish day names (folded), as the header writes them. */
        private val weekdays = mapOf(
            "poniedzialek" to Weekday.monday, "wtorek" to Weekday.tuesday, "sroda" to Weekday.wednesday, "czwartek" to Weekday.thursday,
            "piatek" to Weekday.friday, "sobota" to Weekday.saturday, "niedziela" to Weekday.sunday,
        )

        /**
         * Not Optivum's: `NotOptivum`. No table, no class name, unknown headers, a day twice or more lesson cells than days: `Unreadable` (a
         * changed page never becomes a guessed timetable). Over a cap: `TooLarge`. Throws [OptivumError].
         */
        fun read(answer: ByteArray): OptivumClassPage {
            val html = OptivumHTML(answer)
            if (!html.isOptivum) throw OptivumError.NotOptivum
            var title: String? = null
            var heading: String? = null
            var tableStart = -1
            var tag = html.tag(0)
            while (tag != null && tableStart < 0) {
                if (!tag.closing) {
                    val kind = html.attribute("class", tag)?.lowercase()
                    fun textAfter(tag: OptivumHTML.Tag) = html.tag(tag.end)?.let { html.text(tag.end, it.start) }
                    if (tag.name == "title") title = textAfter(tag) ?: title
                    else if (tag.name == "span" && kind == "tytulnapis") heading = textAfter(tag) ?: heading
                    else if (tag.name == "table" && "tabela" in kind.orEmpty().parts(' ')) tableStart = tag.end
                }
                tag = html.tag(tag.end)
            }
            // "Plan lekcji oddziału - 2A" when the heading is missing.
            val fromTitle = title?.let { text -> SchoolHTML.find(text, " - ").takeIf { it >= 0 }?.let { text.substring(it + 3) } }
            val className = (heading ?: fromTitle)?.let(ICSExpansion::cleanAsWritten).orEmpty()
            if (className.isEmpty() || tableStart < 0) throw OptivumError.Unreadable
            val (rawRows, tableEnd) = table(html, tableStart)

            // Header: "Nr", "Godz", then the days. Every cell of it must be a known heading, so a lesson cell in it is `Unreadable`, never dropped.
            val header = rawRows.firstOrNull { row -> row.any { it.isHeader } } ?: throw OptivumError.Unreadable
            val days = ArrayList<Weekday>()
            for (cell in header) {
                val text = ImportText.fold(html.text(cell.start, cell.end))
                if (text == "nr" || text == "godz" || text == "godz.") continue
                days += weekdays[text]?.takeIf { it !in days } ?: throw OptivumError.Unreadable
            }
            if (days.isEmpty()) throw OptivumError.Unreadable

            val rows = ArrayList<Row>()
            val cells = ArrayList<Cell>()
            var unreadable = 0
            var lessonCount = 0
            val busy = IntArray(days.size) // rows still covered by a merged cell above, per day
            // Every row but the header is read, also one with a `th` in it (a period label written as `th`): its lessons count.
            for (row in rawRows) {
                if (row === header) continue
                fun text(kind: String) = row.firstOrNull { it.kind == kind }?.let { html.text(it.start, it.end) }
                val (start, end) = times(text("g").orEmpty())
                // A later row with a `th` is read only when its times give the period; else its lessons make the page `Unreadable`.
                val isKnown = row.none { it.isHeader } || start != null && end != null && start < end
                rows += Row(text("nr").orEmpty(), start, end)
                var column = 0
                for (cell in row) {
                    if (cell.kind != "l") continue
                    while (column < days.size && busy[column] > 0) column += 1
                    if (column >= days.size) throw OptivumError.Unreadable
                    val found = lessons(html, cell.start, cell.end)
                    unreadable += found.unreadable
                    if (found.lessons.isNotEmpty() && !isKnown) throw OptivumError.Unreadable
                    for (covered in column until minOf(column + cell.columns, days.size)) {
                        busy[covered] = cell.rows
                        if (found.lessons.isEmpty()) continue
                        lessonCount += found.lessons.size
                        if (lessonCount > ShareLimits.maxLessons) throw OptivumError.TooLarge
                        cells += Cell(days[covered], rows.size - 1, cell.rows, found.lessons)
                    }
                    column += cell.columns
                }
                for (index in busy.indices) busy[index] = maxOf(busy[index] - 1, 0)
            }

            // Footer dates, after the table: the text up to the next tag.
            val footer = html.string(tableEnd, minOf(html.bytes.size, tableEnd + 64 * 1024))
            val validityText = text(footer, after = validity)
            return OptivumClassPage(
                className, days, rows, cells, validityText?.let(::date), validityText, text(footer, after = generation)?.let(::date), unreadable,
            )
        }

        /** The table, row by row, and where it ends. A cell ends at the next cell, row or table tag: a missing "</td>" changes nothing. */
        private fun table(html: OptivumHTML, start: Int): Pair<List<List<RawCell>>, Int> {
            val rows = ArrayList<List<RawCell>>()
            var row: ArrayList<RawCell>? = null
            var cell: RawCell? = null
            var depth = 1
            var cellCount = 0
            fun endCell(position: Int) {
                val open = cell ?: return
                open.end = maxOf(open.start, position)
                row = (row ?: ArrayList()).apply { add(open) }
                cell = null
            }
            fun endRow(position: Int) {
                endCell(position)
                row?.let {
                    if (rows.size >= maxRows) throw OptivumError.TooLarge
                    rows += it
                }
                row = null
            }
            var end = html.bytes.size
            var tag = html.tag(start)
            while (tag != null) {
                if (tag.name == "table") {
                    depth += if (tag.closing) -1 else 1
                    if (depth == 0) {
                        end = tag.start
                        break
                    }
                } else if (depth == 1) {
                    when (tag.name) {
                        "tr" -> {
                            endRow(tag.start)
                            if (!tag.closing) row = ArrayList()
                        }
                        "td", "th" -> {
                            endCell(tag.start)
                            if (!tag.closing) {
                                cellCount += 1
                                if (cellCount > maxCells) throw OptivumError.TooLarge
                                // A merged cell covers at most a week of days and the rows allowed.
                                fun span(name: String, limit: Int) =
                                    html.attribute(name, tag!!)?.trimSpaces()?.swiftInt()?.coerceIn(1, limit.toLong())?.toInt() ?: 1
                                cell = RawCell(tag.name == "th", html.attribute("class", tag)?.lowercase().orEmpty(), span("colspan", 7), span("rowspan", maxRows), tag.end)
                            }
                        }
                    }
                }
                tag = html.tag(tag.end)
            }
            endRow(end)
            return rows to end
        }

        /**
         * The lessons of one cell: parts split by `<br>`; in a part, spans and links of class p (subject, or a "#" code), n (teacher) and s
         * (room) in order, and the text between them (a group mark right after the subject). A part without any of them is a plain-text
         * lesson; a part with a teacher, room or code but no subject before it is counted in `unreadable`.
         */
        private fun lessons(html: OptivumHTML, start: Int, end: Int): CellLessons {
            val parts = arrayListOf(ArrayList<Piece>())
            // Open spans and links; deeper than 64 only counted (`overflow`), so every close still matches its open.
            val stack = ArrayList<Pair<Char?, Int>>()
            var overflow = 0
            var elements = 0
            fun add(from: Int, to: Int) {
                if (from >= to) return
                val (kind, element) = stack.lastOrNull { it.first != null } ?: (null to -1)
                val last = parts.last().lastOrNull()?.takeIf { it.element == element } ?: Piece(kind, element, StringBuilder()).also { parts.last() += it }
                last.text.append(html.string(from, to))
            }
            var index = start
            var tag = html.tag(start, end)
            while (tag != null) {
                add(index, tag.start)
                index = tag.end
                when (tag.name) {
                    "br" -> {
                        parts += ArrayList<Piece>()
                        if (parts.size > maxLessonsPerCell) throw OptivumError.TooLarge
                    }
                    "span", "a" -> if (!tag.closing) {
                        elements += 1
                        val kind = html.attribute("class", tag)?.lowercase()?.takeIf { it == "p" || it == "n" || it == "s" }?.first()
                        if (stack.size < 64) stack += kind to elements else overflow += 1
                    } else if (overflow > 0) overflow -= 1 else stack.removeLastOrNull()
                }
                tag = html.tag(index, end)
            }
            add(index, end)

            val lessons = ArrayList<Lesson>()
            var unreadable = 0
            for (part in parts) {
                var pieces = part.map { it.kind to ICSExpansion.cleanAsWritten(SchoolHTML.text(it.text.toString())) }.filter { it.second.isNotEmpty() }
                if (pieces.isEmpty()) continue
                if (pieces.all { it.first == null }) pieces = listOf('p' to pieces.joinToString(" ") { it.second })
                var current: Lesson? = null
                var isOrphan = false
                var found = 0
                for ((kind, text) in pieces) {
                    val open = current
                    if (kind == 'p' && !begins(text, '#')) {
                        open?.let { lessons += it }
                        found += 1
                        val (subject, group) = splitGroup(text)
                        current = Lesson(subject, group)
                    } else if (kind != null) {
                        if (open == null) isOrphan = true
                        else current = when (kind) {
                            'p' -> open.copy(code = text, group = open.group ?: text)
                            'n' -> open.copy(teacher = text)
                            else -> open.copy(room = text)
                        }
                    } else if (open != null && begins(text, '-') && open.copy(subject = "") == Lesson("")) {
                        // "-2/4" right after the subject, outside its span.
                        text.drop(1).parts(' ').firstOrNull()?.let { current = open.copy(group = it) }
                    }
                }
                current?.let { lessons += it }
                if (isOrphan || found == 0) unreadable += 1
                if (lessons.size > maxLessonsPerCell) throw OptivumError.TooLarge
            }
            return CellLessons(lessons, unreadable)
        }

        /** Swift `hasPrefix` of one character: a sign that carries a combining mark is another one. */
        internal fun begins(text: String, sign: Char): Boolean = text.startsWith(sign) && !SchoolHTML.extends(text, 1)

        private val groupMark = Regex("[0-9]{1,3}/[0-9]{1,3}")

        /** "j.niemiecki-1/2" → ("j.niemiecki", "1/2"); only a mark of two numbers is split off (subject names have hyphens). */
        internal fun splitGroup(text: String): Pair<String, String?> {
            val dash = text.lastIndexOf('-')
            if (dash < 0 || SchoolHTML.extends(text, dash)) return text to null
            val subject = text.substring(0, dash).trimSpaces()
            val mark = text.substring(dash + 1)
            return if (mark.matches(groupMark) && subject.isNotEmpty()) subject to mark else text to null
        }

        /** "8:00- 8:45", split at its only "-"; one that carries a mark or follows a prepend sign is another character (Swift's `split`). */
        private fun times(text: String): Pair<LocalTime?, LocalTime?> {
            val dash = SchoolHTML.find(text, "-")
            if (dash < 0 || SchoolHTML.find(text, "-", dash + 1) >= 0) return null to null
            return time(text.substring(0, dash)) to time(text.substring(dash + 1))
        }

        private val clock = Regex("([0-9]{1,2}):([0-9]{1,2})")

        /** " 7:10", "8:00". */
        private fun time(text: String): LocalTime? = clock.matchEntire(text.trimSpaces())?.destructured?.let { (hour, minute) -> LocalTime.of(hour.toInt(), minute.toInt()) }

        // As Foundation finds them: any case, and "ą" also as "a" with an ogonek.
        private val validity = Regex("obowi(?:[ąĄ]|a\u0328)zuje od", RegexOption.IGNORE_CASE)
        private val generation = Regex("wygenerowano", RegexOption.IGNORE_CASE)

        private fun text(footer: String, after: Regex): String? {
            val start = after.findAll(footer).map { it.range.last + 1 }.firstOrNull { !SchoolHTML.extends(footer, it) } ?: return null
            val rest = footer.substring(start).prefixCharacters(200)
            val text = rest.substring(0, SchoolHTML.find(rest, "<").let { if (it < 0) rest.length else it })
            return ICSExpansion.cleanAsWritten(SchoolHTML.text(text)).dropWhile { it == ':' || it == ' ' }.ifEmpty { null }
        }

        private val months = listOf(
            "stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca", "lipca", "sierpnia", "wrzesnia", "pazdziernika", "listopada", "grudnia",
        )

        /** "1.02.2027 r.", "3 lutego 2027 zaktualizowany": the first date in the text. */
        internal fun date(text: String): LocalDate? {
            val words = ImportText.fold(text).partsWhere { it == ' '.code || it == ','.code }
            fun year(text: String) = if (text.length == 4) text.swiftInt() else null
            fun date(year: Long, month: Long, day: Long) =
                if (listOf(year, month, day).all { it in 0..9999 }) LocalDate.of(year.toInt(), month.toInt(), day.toInt()) else null
            for ((position, word) in words.withIndex()) {
                val numbers = word.parts('.')
                if (numbers.size == 3) {
                    val day = numbers[0].swiftInt()
                    val month = numbers[1].swiftInt()
                    val year = year(numbers[2])
                    if (day != null && month != null && year != null) return date(year, month, day)
                }
                if (position + 2 < words.size) {
                    val day = word.swiftInt()
                    val month = months.indexOf(words[position + 1])
                    val year = year(words[position + 2])
                    if (day != null && month >= 0 && year != null) return date(year, month + 1L, day)
                }
            }
            return null
        }
    }
}
