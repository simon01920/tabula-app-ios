package sk.simondev.tabula.core.bakalari

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.*

/**
 * A public timetable page (`/Timetable/Public…`): the school's class list (`<select id="selectedClass">`), the views it offers
 * (`name="options"` radios) and, on a class page, the week in `const timetableData = {…};` (JSON, cut by balanced brackets).
 */
data class BakalariPage(
    val classes: List<SchoolClass>,
    /** The class the page shows (`selected` option). */
    val selectedClassID: String?,
    /** The views the school offers; null when the page shows no choice. */
    val offeredWeeks: Set<BakalariWeekKind>?,
    /** The week of a class page; null when no `kind` was asked. */
    val week: BakalariWeek?,
) {
    data class SchoolClass(
        /** Bakaláři's ID, for the address; may change between school years. */
        val id: String,
        /** "3.A": what the connection is known by. */
        val name: String,
    ) : JSONEncodable {
        override fun toJSON() = jsonObject("id" to id, "name" to name)

        companion object : JSONDecodable<SchoolClass> {
            override fun fromJSON(json: JSONValue) = SchoolClass(json.need("id", Decode.string), json.need("name", Decode.string))
        }
    }

    /** The class the page shows, by name. */
    val selectedClassName: String? get() = selectedClassID?.let { id -> classes.firstOrNull { it.id == id }?.name }

    /** The current ID of a class known by name (IDs may change between school years): ask again with it when it differs. */
    fun classID(named: String): String? = classes.firstOrNull { isSameName(it.name, named) }?.id

    /** Without the names on the page. */
    override fun toString(): String = "BakalariPage(${classes.size} classes, ${week?.kind})"

    companion object {
        /** Two spellings of an accent are one name, as in Swift. */
        fun isSameName(a: String, b: String): Boolean = nfc(a) == nfc(b)

        /** A real page is about 160 kB. */
        internal const val maxBytes = 4 * 1024 * 1024
        internal const val maxClasses = 2_000

        /**
         * [kind]: the view that was requested (null for the class list). [today] places the dates of Actual (this week) and Next. A sign-in
         * page is `SignInRequired`; a page without a class list is `NotPublished` when it is a timetable page, else `Unreadable`. Throws
         * [BakalariError].
         */
        fun read(answer: ByteArray, kind: BakalariWeekKind? = null, today: LocalDate): BakalariPage {
            if (answer.size > maxBytes) throw BakalariError.TooLarge
            // A surrogate in UTF-8 (0xED, then 0xA0 or more) is three broken bytes in Swift, one in Java.
            val bytes = answer.copyOf()
            for (index in 0 until bytes.size - 1) if (bytes[index] == 0xED.toByte() && bytes[index + 1] in -0x60..-0x41) bytes[index] = -1
            val page = bytes.decodeToString()
            if (hasPasswordField(page)) throw BakalariError.SignInRequired
            val json = embeddedJSON(page, after = "const timetableData =")
            val selectID = find(page, "id=\"selectedClass\"")
            if (selectID < 0) throw if (json == null) BakalariError.Unreadable else BakalariError.NotPublished
            val start = selectID + "id=\"selectedClass\"".length
            val end = find(page, "</select>", start).let { if (it < 0) page.length else it }
            val classes = ArrayList<SchoolClass>()
            var selected: String? = null
            var index = find(page, "<option", start, end)
            while (index >= 0) {
                if (classes.size >= maxClasses) throw BakalariError.TooLarge
                val tagStart = index + "<option".length
                val tagEnd = find(page, ">", tagStart, end)
                if (tagEnd < 0) throw BakalariError.Unreadable
                val textEnd = find(page, "</option>", tagEnd, end).let { if (it < 0) end else it }
                val tag = page.substring(tagStart, tagEnd)
                val name = ICSExpansion.cleanAsWritten(htmlText(page.substring(tagEnd + 1, textEnd)))
                val id = attribute(tag, "value")?.let(::htmlText)
                if (id != null && BakalariRequest.isClassID(id) && name.isNotEmpty()) {
                    classes += SchoolClass(id, name)
                    if (find(tag, "selected") >= 0) selected = id
                }
                index = find(page, "<option", textEnd, end)
            }
            val offered = HashSet<BakalariWeekKind>()
            val marker = "name=\"options\""
            index = find(page, marker)
            while (index >= 0) {
                val tagEnd = find(page, ">", index + marker.length).let { if (it < 0) page.length else it }
                val value = attribute(page.substring(index + marker.length, tagEnd), "value")
                BakalariWeekKind.entries.firstOrNull { it.rawValue == value }?.let { offered += it }
                index = find(page, marker, tagEnd)
            }
            val list = BakalariPage(classes, selected, offered.ifEmpty { null }, null)
            if (kind == null) return if (classes.isEmpty()) throw BakalariError.NotPublished else list
            // A class page that marks no class cannot be tied to the asked class: a wrong class would replace the user's lessons.
            if (selected == null || json == null) throw BakalariError.Unreadable
            return list.copy(week = BakalariWeek.read(json, kind, today))
        }

        // HTML

        /**
         * Where [needle] (ASCII) starts in [text] between [from] and [until], or -1. As in Swift, a last character that carries a combining
         * mark is another character, so `">" + "´"` closes no tag. A single character (`firstIndex(of:)` there) is another
         * one also when a sign before it takes it to itself; longer texts (`range(of:)`) do not look at that.
         */
        private fun find(text: String, needle: String, from: Int = 0, until: Int = text.length): Int {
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
        internal fun extends(text: String, index: Int): Boolean {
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

        /** `type="password"`, `type='password'` or `type=password`, any case and spacing: a sign-in page. One pass over the page. */
        internal fun hasPasswordField(page: String): Boolean {
            fun matches(word: String, at: Int) =
                at + word.length <= page.length && word.indices.all { val c = page[at + it]; (if (c in 'A'..'Z') c + 32 else c) == word[it] }
            fun spaces(from: Int): Int {
                var index = from
                while (index < page.length && page[index] in " \t\n\r") index += 1
                return index
            }
            for (index in page.indices) {
                if (!matches("type", index)) continue
                var next = spaces(index + 4)
                if (next >= page.length || page[next] != '=') continue
                next = spaces(next + 1)
                if (next < page.length && (page[next] == '"' || page[next] == '\'')) next += 1
                if (matches("password", next)) return true
            }
            return false
        }

        /** The value of `name="…"` inside a tag. */
        private fun attribute(tag: String, name: String): String? {
            val start = find(tag, "$name=\"")
            if (start < 0) return null
            val from = start + name.length + 2
            return tag.substring(from, find(tag, "\"", from).let { if (it < 0) tag.length else it })
        }

        private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
        private val hexadecimal = Regex("[+-]?[0-9A-Fa-f]+")

        /** Text with its tags removed and character references ("&#225;", "&amp;") turned into characters. */
        internal fun htmlText(html: String): String {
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

        /**
         * The JSON object after [after], cut by balanced brackets outside strings (never by searching for "};", which may be in a value); null
         * when it never closes or nests deeper than `TabulaJSON.maxNestingDepth`.
         */
        internal fun embeddedJSON(page: String, after: String): ByteArray? {
            val found = find(page, after)
            if (found < 0) return null
            var start = found + after.length
            while (start < page.length && page[start] in " \t\n\r") start += 1
            if (start >= page.length || page[start] != '{') return null
            var depth = 0
            var inString = false
            var escaped = false
            for (index in start until page.length) {
                val c = page[index]
                if (inString) {
                    if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> {
                        depth += 1
                        if (depth > TabulaJSON.maxNestingDepth) return null
                    }
                    '}', ']' -> {
                        depth -= 1
                        if (depth == 0) return page.substring(start, index + 1).toByteArray()
                    }
                }
            }
            return null
        }
    }
}

/** One week of a class as the page gives it: the bell periods and, per day, its lessons ("atoms"). */
data class BakalariWeek(
    val kind: BakalariWeekKind,
    /** Ascending, not overlapping (a period overlapping an earlier one is left out; its lessons keep their own times). */
    val periods: List<Period>,
    val days: List<Day>,
    /** Atoms without valid times or of an unknown type, left out. */
    val unreadable: Int,
) {
    data class Period(
        /** What the school calls it ("0", "1", even "-1"). */
        val caption: String,
        val start: LocalTime,
        val end: LocalTime,
    )

    data class Atom(
        /** Subject name (`SubjectText`, else the abbreviation); null when the page names none. */
        val subject: String?,
        val subjectShort: String?,
        /** Full name, else the abbreviation. */
        val teacher: String?,
        val room: String?,
        /** Group names ("A1"); empty = the whole class. */
        val groups: List<String>,
        /** Week cycles the lesson is in ("L", "S"); empty = every week. */
        val cycles: List<String>,
        val start: LocalTime,
        val end: LocalTime,
        /** Cancelled or removed this week (`Type` "removed", `InfoChangeCode` 0 or 5). */
        val cancelled: Boolean,
        val changed: Boolean,
    ) {
        /** Without names. */
        override fun toString(): String = "Atom($start-$end)"
    }

    data class Day(
        val weekday: Weekday,
        /** Null in the permanent week. */
        val date: LocalDate?,
        /** A day the school names off ("vánoční prázdniny", "ředitelské volno"). */
        val offName: String?,
        val atoms: List<Atom>,
    )

    private class RawHour(val caption: String?, val begin: String?, val end: String?)
    private class RawDay(val abbrev: String?, val date: String?, val off: Boolean?, val offName: String?, val atoms: List<RawAtom>)
    private class RawAtom(
        val type: String?, val subject: String?, val subjectAbbrev: String?, val teacher: String?, val teacherAbbrev: String?, val room: String?,
        val roomFull: String?, val groups: String?, val cycles: List<String>?, val begin: String?, val end: String?, val changed: Boolean?, val changeCode: Long?,
    )

    companion object {
        internal const val maxAtoms = ShareLimits.maxLessons

        private val rawHour = JSONDecodable { RawHour(it.opt("Caption", Decode.string), it.opt("BeginTime", Decode.string), it.opt("EndTime", Decode.string)) }
        private val rawAtom = JSONDecodable {
            RawAtom(
                it.opt("Type", Decode.string), it.opt("SubjectText", Decode.string), it.opt("SubjectAbbrev", Decode.string), it.opt("TeacherFullname", Decode.string),
                it.opt("Teacher", Decode.string), it.opt("Room", Decode.string), it.opt("RoomFullName", Decode.string), it.opt("GroupsNames", Decode.string),
                it.opt("CycleAbbreviations", Decode.list(Decode.string)), it.opt("Begin", Decode.string), it.opt("End", Decode.string),
                it.opt("HasChanged", Decode.bool), it.opt("InfoChangeCode", Decode.long),
            )
        }
        private val rawSlot = JSONDecodable { it.opt("Atoms", Decode.list(rawAtom)).orEmpty() }
        private val rawDay = JSONDecodable {
            RawDay(
                it.opt("DayAbbrev", Decode.string), it.opt("Date", Decode.string), it.opt("DayOff", Decode.bool), it.opt("DayOffName", Decode.string),
                it.opt("Hours", Decode.list(rawSlot)).orEmpty().flatten(),
            )
        }
        private val raw = JSONDecodable { it.opt("Hours", Decode.list(rawHour)).orEmpty() to it.opt("Days", Decode.list(rawDay)).orEmpty() }

        /** Czech day abbreviations (the requests ask for Czech), and English ones. */
        private val weekdays = mapOf(
            "po" to Weekday.monday, "ut" to Weekday.tuesday, "st" to Weekday.wednesday, "ct" to Weekday.thursday, "pa" to Weekday.friday,
            "so" to Weekday.saturday, "ne" to Weekday.sunday, "mo" to Weekday.monday, "tu" to Weekday.tuesday, "we" to Weekday.wednesday,
            "th" to Weekday.thursday, "fr" to Weekday.friday, "sa" to Weekday.saturday, "su" to Weekday.sunday,
        )

        /**
         * Wrong types, a missing day list, unknown day names, repeated days or dates that are not the asked week are `Unreadable`: a changed
         * page never becomes a guessed timetable. Throws [BakalariError].
         */
        internal fun read(json: ByteArray, kind: BakalariWeekKind, today: LocalDate): BakalariWeek {
            val (rawHours, rawDays) = try { TabulaJSON.decode(raw, json) } catch (_: DecodingError) { throw BakalariError.Unreadable }
            if (rawDays.size !in 1..7 || rawHours.size > 200) throw BakalariError.Unreadable
            val periods = rawHours.mapNotNull { hour ->
                val start = hour.begin?.let(::time)
                val end = hour.end?.let(::time)
                if (start == null || end == null || start >= end) null else Period(ICSExpansion.cleanAsWritten(hour.caption.orEmpty()), start, end)
            }.sortedWith(compareBy({ it.start }, { it.end }))
            val kept = ArrayList<Period>()
            val captions = HashSet<String>()
            for (period in periods) {
                if (period.caption.isNotEmpty() && (kept.isEmpty() || kept.last().end <= period.start) && captions.add(nfc(period.caption))) kept += period
            }
            val reference = if (kind == BakalariWeekKind.next) today.adding(days = 7) else today
            val days = ArrayList<Day>()
            var unreadable = 0
            var atomCount = 0
            for (rawDay in rawDays) {
                val weekday = rawDay.abbrev?.let { weekdays[ImportText.fold(it)] }
                if (weekday == null || days.any { it.weekday == weekday }) throw BakalariError.Unreadable
                val date = if (kind == BakalariWeekKind.permanent) null
                else rawDay.date?.let { date(it, near = reference) }?.takeIf { it.weekday == weekday } ?: throw BakalariError.Unreadable
                val atoms = ArrayList<Atom>()
                for (atom in rawDay.atoms) {
                    atomCount += 1
                    if (atomCount > maxAtoms) throw BakalariError.TooLarge
                    val start = atom.begin?.let(::time)
                    val end = atom.end?.let(::time)
                    if (start == null || end == null || start >= end || atom.type != "atom" && atom.type != "removed") {
                        unreadable += 1
                        continue
                    }
                    atoms += Atom(
                        text(atom.subject) ?: text(atom.subjectAbbrev), text(atom.subjectAbbrev), text(atom.teacher) ?: text(atom.teacherAbbrev),
                        text(atom.room) ?: text(atom.roomFull), groups(atom.groups.orEmpty()).distinctBy(::nfc).sortedCanonically(),
                        atom.cycles.orEmpty().mapNotNull(::text).distinctBy(::nfc).sortedCanonically(), start, end,
                        cancelled = atom.type == "removed" || atom.changeCode == 0L || atom.changeCode == 5L, changed = atom.changed ?: false,
                    )
                }
                days += Day(weekday, date, text(rawDay.offName) ?: if (rawDay.off == true) "" else null, atoms)
            }
            val dates = days.mapNotNull { it.date }
            if (dates.isNotEmpty() && dates.min().days(to = dates.max()) > 6) throw BakalariError.Unreadable
            return BakalariWeek(kind, kept.take(ShareLimits.maxPeriodsPerSchedule), days.sortedBy { it.weekday }, unreadable)
        }

        /** The names between commas and tags; a comma or "<" that carries a combining mark is no separator, as in Swift. */
        private fun groups(text: String): List<String> {
            val parts = ArrayList<String>()
            var start = 0
            for (index in text.indices) {
                if (text[index] != ',' && text[index] != '<' || BakalariPage.extends(text, index) || BakalariPage.extends(text, index + 1)) continue
                parts += text.substring(start, index)
                start = if (text[index] == ',') index + 1 else index
            }
            parts += text.substring(start)
            return parts.map { ICSExpansion.cleanAsWritten(BakalariPage.htmlText(it)) }.filter { it.isNotEmpty() }
        }

        /** Clean single-line text, null when empty. */
        private fun text(value: String?): String? = value?.let(ICSExpansion::cleanAsWritten)?.ifEmpty { null }

        private fun areDigits(parts: List<String>, lengths: IntRange) = parts.all { part -> part.length in lengths && part.all { it in '0'..'9' } }

        /** "8:00", "08:00:00". */
        internal fun time(text: String): LocalTime? {
            val parts = text.trimSpaces().split(':')
            return if (parts.size !in 2..3 || !areDigits(parts, 1..2)) null else LocalTime.of(parts[0].toInt(), parts[1].toInt())
        }

        /**
         * "4.1." (or "4.1.2027") as the date nearest to [near] (the page gives no year; a week can cross New Year). More than two weeks away is
         * not the asked week: null.
         */
        internal fun date(text: String, near: LocalDate): LocalDate? {
            val parts = text.trimSpaces().parts('.')
            if (parts.size !in 2..3 || !areDigits(parts, 1..4)) return null
            val years = if (parts.size == 3) listOf(parts[2].toInt()) else listOf(near.year - 1, near.year, near.year + 1)
            return years.mapNotNull { LocalDate.of(it, parts[1].toInt(), parts[0].toInt()) }.minByOrNull { kotlin.math.abs(near.days(to = it)) }
                ?.takeIf { kotlin.math.abs(near.days(to = it)) <= 14 }
        }
    }
}
