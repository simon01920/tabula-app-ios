package sk.simondev.tabula.core.mais

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.Grade
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// Readers of the signed-in MAIS pages (normal layout, Slovak; structure seen 2027-01-01, SCHOOL_SYNC_MAIS §2). Tables are found by their header
// texts, never by position alone; a page without them is `PageChanged`, never an empty answer. The page values are plain classes: they hold
// results and must not print them.

/** A subject row of "Moje predmety". */
internal class MAISGradeRow(
    /** The term's `oarksId` (or the page heading when there is no picker). */
    val term: String,
    val subject: SchoolSubject,
    /** Credits × 100. */
    val credits: Int?,
    /** "B" of "B (1.5)" in CH; null = no letter grade. */
    val letter: String?,
    val value: Int?,
    /** A result without a letter: passed ("Absolvoval úspešne" icon, CH empty) or a CH that is no letter. */
    val isWithoutLetter: Boolean,
    /** Completed without a letter ("Absolvoval úspešne" icon, "Z"): the credits are earned. */
    val isCompleted: Boolean,
    /** From `ukazHodnotenie(N)`. */
    val detailID: String?,
) {
    val prefix: String get() = subject.externalID + "|term:" + term
    val finalID: String get() = "$prefix|final"
}

internal class MAISGradesPage(
    val term: String,
    /** The other `oarksId` values of the term picker, most recent first. */
    val otherTerms: List<String>,
    val termForm: HTML.Form?, val rows: List<MAISGradeRow>,
)

/** "Priebežné hodnotenie" and "Záverečné hodnotenie" of one subject. */
internal class MAISGradeDetail(
    val finals: List<Entry>, val partials: List<Entry>,
    /** Partial results that are no letter (points). */
    val leftOut: Int,
) {
    class Entry(val number: String, val name: String, val letter: String, val value: Int, val date: LocalDate?)
}

/** The functions throw [MAISError]. */
object MAISStudentReader {
    internal const val leftOutKey = "mais.notice.leftOut"
    internal const val withoutLetterKey = "mais.notice.withoutLetter"
    internal const val waitingKey = "mais.notice.waiting"
    private const val gradeGrid = "basic_grid"

    // Owner

    private fun words(text: String): List<String> = ImportText.fold(text).partsWhere { !isLetter(it) && !isNumber(it) }

    /** The words of a name without academic titles ("Bc.", "PhD."), which change when a student graduates. */
    internal fun nameWords(text: String): List<String> = words(text).filter { it !in ImportVocabulary.teacherTitles }

    /** [shown] contains the owner's name as whole words, in either order ("Bc. Novák Ján"); at least two words. */
    internal fun isOwner(shown: String, owner: String): Boolean {
        val parts = nameWords(owner)
        val page = nameWords(shown).joinToString(" ", " ", " ")
        return parts.size >= 2 && listOf(parts, parts.asReversed()).any { it.joinToString(" ", " ", " ") in page }
    }

    /** The name in `#loggedIn strong`, for the student to confirm when connecting. */
    fun owner(fromPage: ByteArray): String? = HTML.tokens(fromPage)?.let(::loggedIn)

    private fun loggedIn(tokens: List<HTML.Token>): String? = HTML.firstText(tokens, inner = "strong") { it.attributes["id"] == "loggedIn" }

    /** The page's tokens when `#loggedIn strong` names the owner; [needs] must be in the page (e.g. the export's address). */
    internal fun ownersPage(data: ByteArray, owner: String, needs: String? = null): List<HTML.Token> {
        val tokens = HTML.tokens(data) ?: throw MAISError.TooLarge
        val shown = loggedIn(tokens)
        if (shown == null) {
            val text = ImportText.fold(tokens.filterIsInstance<HTML.Token.Text>().joinToString(" ") { it.text })
            throw if (listOf("udrzb", "odstavk", "maintenance").any { it in text }) MAISError.Maintenance else MAISError.PageChanged
        }
        if (!isOwner(shown, owner)) throw MAISError.NotYourData
        if (needs != null && needs !in String(data, Charsets.ISO_8859_1)) throw MAISError.PageChanged
        return tokens
    }

    /** The `smi` of the menu link to [page] ("mojeStudium.mais?smi=12"). */
    internal fun menuValue(tokens: List<HTML.Token>, page: MAISStudentPage): String? = HTML.links(tokens).firstNotNullOfOrNull { href ->
        val path = href.substringBefore('?').substringBefore(';')
        if (path != page.path && !path.endsWith("/" + page.path)) return@firstNotNullOfOrNull null
        href.substringAfter('?', "").split('&').firstOrNull { it.startsWith("smi=") && MAISStudentAccess.isID(it.drop(4)) }?.drop(4)
    }

    // Grades

    private fun header(row: HTML.GridRow): List<String> = row.cells.map { cell -> ImportText.fold(cell.text).trim { it in ".:* " } }

    private val completions = setOf("z", "zapocitane", "absolvoval", "absolvoval uspesne")

    private class GradeTable(val rows: List<HTML.GridRow>, val subject: Int, val credits: Int, val final: Int)

    /** "Moje predmety": the `basic_grid` with the headers Predmet, Kr. and CH. */
    internal fun gradesPage(data: ByteArray, owner: String): MAISGradesPage {
        val tokens = ownersPage(data, owner)
        val grids = HTML.grids(tokens, gradeGrid) ?: throw MAISError.TooLarge
        val table = grids.firstNotNullOfOrNull { grid ->
            grid.withIndex().firstNotNullOfOrNull { (index, row) ->
                val names = header(row)
                val columns = listOf("predmet", "kr", "ch").map(names::indexOf)
                if (-1 in columns) null else GradeTable(grid.drop(index + 1), columns[0], columns[1], columns[2])
            }
        } ?: throw MAISError.PageChanged
        val forms = HTML.forms(tokens).filter { it.select("oarksId") != null }
        val form = forms.firstOrNull { it.id == "obdobieForm" } ?: forms.firstOrNull()
        val options = form?.select("oarksId")?.options.orEmpty().filter { it.value.trimSpaces().isNotEmpty() }
        val term = (options.firstOrNull { it.isSelected } ?: options.firstOrNull())?.value
            ?: HTML.firstText(tokens) { it.name == "h2" }?.let(ImportText::fold) ?: throw MAISError.PageChanged
        val needed = maxOf(table.subject, table.credits, table.final)
        val rows = table.rows.mapNotNull { row ->
            // A row naming a group of subjects ("Povinné predmety") is one wide cell.
            if (row.isHeader || row.cells.size <= needed || row.cells[table.subject].span != 1) return@mapNotNull null
            val subject = subject(row.cells[table.subject].text) ?: return@mapNotNull null
            val final = row.cells[table.final].text
            val value = gradeValue(final)
            // "Neprospel" is also the title of an empty cell: only the letter counts, never a title.
            val isPassed = row.cells.any { cell -> cell.images.any { "icon-pr_stud_abs" in it.lowercase() } }
            MAISGradeRow(
                term, subject, row.cells[table.credits].text.replace(',', '.').swiftDouble()?.let { roundedInt(it.coerceIn(0.0, 1000.0) * 100) },
                if (value == null) null else letter(final), value, value == null && (final.isNotEmpty() || isPassed),
                value == null && (isPassed || ImportText.fold(final) in completions), row.onclicks.firstNotNullOfOrNull(::detailID),
            )
        }
        return MAISGradesPage(term, recent(options.map { it.value to it.label }, besides = term), form, rows)
    }

    /**
     * The other terms of the picker (value to label), most recent first: by "2026/2027 ZS"-like labels when every label has a year (ZS before LS of
     * the same year), else by their distance from [besides] in the picker (either order of the picker).
     */
    internal fun recent(options: List<Pair<String, String>>, besides: String): List<String> {
        val ranks = options.map { (_, label) ->
            val words = words(label)
            val year = words.firstOrNull { it.characterCount == 4 && it.characters().all { c -> isNumber(c.codePointAt(0)) } }?.swiftInt()
            year?.let { it * 2 + if (words.any { word -> word == "ls" || word.startsWith("letn") || word == "summer" }) 1 else 0 }
        }
        val others = options.indices.filter { options[it].first != besides }
        val at = maxOf(0, options.indexOfFirst { it.first == besides })
        val sorted = if (null !in ranks) others.sortedByDescending { ranks[it]!! } else others.sortedBy { Math.abs(it - at) }
        return sorted.map { options[it].first }
    }

    /** The term part of a grade ID ("code:X|term:5001|final" → "5001"). */
    internal fun term(externalID: String): String? =
        if ("|term:" in externalID) externalID.substringAfter("|term:").substringBefore('|') else null

    /** "(KX) Algebra 1 (KX/ALG1/21)" → code "KX/ALG1/21", name "Algebra 1"; the department in front is left out. */
    internal fun subject(text: String): SchoolSubject? {
        var rest = text.trimSpaces()
        if (rest.startsWith("(") && ')' in rest) rest = rest.substringAfter(')').trimSpaces()
        var name = rest
        var code: String? = null
        val open = rest.lastIndexOf('(')
        if (rest.endsWith(")") && open > 0) {
            val inner = rest.substring(open + 1, rest.length - 1).trimSpaces()
            if (inner.isNotEmpty()) {
                code = inner
                name = rest.substring(0, open).trimSpaces()
            }
        }
        if (name.isEmpty()) name = code ?: return null
        // The same ID as the calendars' (`ICSSchoolCalendar.subjectID`), so exams and grades share the subject.
        return SchoolSubject(if (code != null) "code:$code" else "name:" + ImportText.fold(name), name)
    }

    /** "ukazHodnotenie(123)" → "123". */
    internal fun detailID(onclick: String): String? {
        val rest = onclick.substringAfter("ukazHodnotenie(", "")
        val digits = rest.takeWhile { it in '0'..'9' }
        return digits.takeIf { MAISStudentAccess.isID(it) && rest.getOrNull(it.length) == ')' }
    }

    /**
     * The detail page. Null when it has no grade tables (the grade then keeps its known date). The page may be shown without the signed-in bar; when
     * it has one, it must be the owner's.
     */
    internal fun detail(data: ByteArray, owner: String): MAISGradeDetail? {
        val tokens = HTML.tokens(data) ?: throw MAISError.TooLarge
        loggedIn(tokens)?.let { if (!isOwner(it, owner)) throw MAISError.NotYourData }
        val finals = ArrayList<MAISGradeDetail.Entry>()
        val partials = ArrayList<MAISGradeDetail.Entry>()
        var leftOut = 0
        var isRead = false
        for (grid in HTML.grids(tokens, gradeGrid) ?: throw MAISError.TooLarge) {
            val index = grid.indexOfFirst { row -> header(row).let { "hodn" in it && "datum" in it } }
            if (index < 0) continue
            isRead = true
            val names = header(grid[index])
            val isFinal = "typ terminu" in names
            for (row in grid.drop(index + 1)) {
                if (row.isHeader) continue
                fun cell(name: String): String = row.cells.getOrNull(names.indexOf(name))?.text.orEmpty()
                val text = cell("hodn")
                if (text.isEmpty()) continue
                val value = gradeValue(text)
                if (value == null) {
                    if (!isFinal) leftOut += 1
                    continue
                }
                (if (isFinal) finals else partials) += MAISGradeDetail.Entry(cell("p.c"), cell("nazov"), letter(text), value, date(cell("datum")))
            }
        }
        return if (isRead) MAISGradeDetail(finals, partials, leftOut) else null
    }

    /**
     * Final grade per graded row: date and partial grades from its detail; without one the known date (or today) and the known partial grades. IDs:
     * subject + term + kind (+ number or date for partial grades). [deferred]: rows over the detail cap; their known grades stay as they were, a new
     * one waits for the next run.
     */
    internal fun result(
        rows: List<MAISGradeRow>, details: Map<Int, MAISGradeDetail>, deferred: Set<Int>, previous: List<SchoolGrade>, today: LocalDate,
    ): MAISStudentResult {
        val old = HashMap<String, SchoolGrade>()
        // Known grades by row ("subject|term:T"): final and partial ones, in their order.
        val known = HashMap<String, MutableList<SchoolGrade>>()
        val knownPartials = HashMap<String, MutableList<SchoolGrade>>()
        for (grade in previous) {
            old.putIfAbsent(grade.externalID, grade)
            val marker = listOf("|final", "|partial|").firstOrNull { it in grade.externalID } ?: continue
            val prefix = grade.externalID.substringBefore(marker)
            known.getOrPut(prefix) { ArrayList() } += grade
            if (marker == "|partial|") knownPartials.getOrPut(prefix) { ArrayList() } += grade
        }
        val grades = ArrayList<SchoolGrade>()
        val ids = HashMap<String, Int>()
        fun add(grade: SchoolGrade) {
            val count = ids.merge(grade.externalID, 1, Int::plus)!!
            grades += if (count > 1) grade.copy(externalID = "${grade.externalID}#$count") else grade
        }
        val credits = HashMap<String, SubjectCredits>()
        var waiting = 0
        for ((index, row) in rows.withIndex()) {
            if (row.credits != null && row.credits in SubjectCredits.range) {
                // A letter A…E or a completion earns them, FX or no result does not. A subject repeated in a later term is one subject: earned once
                // a row earned it (with that row's credits), else the first row's (the most recent term).
                val isEarned = row.isCompleted || (row.value != null && row.letter != "FX")
                val known = credits[row.subject.externalID]
                if (known == null || (isEarned && !known.earned)) credits[row.subject.externalID] = SubjectCredits(row.credits, isEarned)
            }
            if (row.value == null || row.letter == null) continue
            if (index in deferred) {
                waiting += 1
                known[row.prefix]?.forEach(::add)
                continue
            }
            val id = row.subject.externalID
            val detail = details[index]
            // The attempt that gave the final letter (a retake after FX), the latest one when several did.
            val final = detail?.finals?.let { finals -> finals.filter { it.letter == row.letter }.ifEmpty { finals } }?.maxByOrNull { it.date ?: LocalDate.earliest }
            val date = final?.date ?: old[row.finalID]?.date ?: today
            add(SchoolGrade(row.finalID, id, row.letter, row.value, (row.credits ?: 100).coerceIn(Grade.weightRange), date))
            if (detail == null) {
                knownPartials[row.prefix]?.forEach(::add)
                continue
            }
            for ((number, entry) in detail.partials.withIndex()) {
                val isNumbered = entry.number.isNotEmpty() && entry.number.characters().all { isNumber(it.codePointAt(0)) }
                val key = if (isNumbered) entry.number else entry.date?.isoString ?: "n${number + 1}"
                // Partial grades weigh the least, so inside the subject its final grade decides.
                add(
                    SchoolGrade(
                        "${row.prefix}|partial|$key", id, if (entry.name.isEmpty()) entry.letter else entry.letter + " · " + entry.name, entry.value,
                        Grade.weightRange.first, entry.date ?: date,
                    ),
                )
            }
        }
        return MAISStudentResult(
            rows.map { it.subject }.distinctBy { it.externalID }.map { it.copy(credits = credits[it.externalID]) }, grades, withoutLetter = rows.count { it.isWithoutLetter }, waiting = waiting,
        )
    }

    // Exams

    internal class ExamCalendar(
        val exams: List<SchoolExam>, val subjects: List<SchoolSubject>, val range: LocalDateRange, val leftOut: Int,
    ) {
        val isComplete: Boolean get() = leftOut == 0
    }

    /**
     * The "Export do iCal" of "Moje termíny": every event is a date the student is signed up for, so every one is an exam (kind from CATEGORIES or
     * SUMMARY, else a final exam), never a lesson. An empty calendar is "no exams".
     */
    internal fun examCalendar(data: ByteArray, today: LocalDate): ExamCalendar {
        if (data.isEmpty()) throw MAISError.EmptyAnswer
        if (!MAISCalendar.isCalendar(data)) throw MAISError.NotACalendar
        val range = LocalDateRange(today, ICSImport.period(today).end)
        return MAISCalendar.mapped {
            val calendar = ICSSchoolCalendar.read(data) { text ->
                MAISCalendar.describe(text)?.let { it.copy(exam = ICSSchoolText.examKind(text.categories) ?: it.exam ?: ExamKind.final, lessonType = null) }
            }
            val unread = calendar.infos.count { it == null }
            if (calendar.eventCount <= unread) return ExamCalendar(emptyList(), emptyList(), range, unread)
            val read = calendar.snapshot("mais", "", "", null, MAISCalendar.timeZone, today, range)
            // Events the expansion left out (no name, start or length, all day, over midnight) were not read either.
            val skipped = read.notices.sumOf { notice ->
                when (notice) {
                    is ICSImportNotice.Unreadable -> notice.count
                    is ICSImportNotice.AllDay -> notice.count
                    is ICSImportNotice.OverMidnight -> notice.count
                    else -> 0
                }
            }
            ExamCalendar(read.snapshot.exams?.items.orEmpty(), read.snapshot.subjects, range, maxOf(unread, skipped))
        }
    }

    // Values

    private val letters = mapOf("A" to 100, "B" to 150, "C" to 200, "D" to 250, "E" to 300, "FX" to 400)

    /** Slovak ECTS letters as Tabula grades (owner decision M-1): A=1 … E=3, FX=4, in hundredths. "B (1.5)" → 150. */
    fun gradeValue(text: String): Int? = letters[letter(text)]

    private fun letter(text: String): String = text.split(' ', '(', '-', ',').firstOrNull { it.isNotEmpty() }.orEmpty().uppercase()

    /** "15.01.2027", "15. 1. 2027", "2027-01-15", also with a time after it; only years 2000…2100 ("00. 00. 0000" is none). */
    internal fun date(text: String): LocalDate? {
        val date = LocalDate.parse(text.parts(' ').firstOrNull().orEmpty()) ?: run {
            val numbers = text.split('.', ' ').filter { it.isNotEmpty() }.take(3).map { part -> part.swiftInt()?.takeIf { it in 0..9999 }?.toInt() ?: return null }
            if (numbers.size == 3) LocalDate.of(numbers[2], numbers[1], numbers[0]) else null
        }
        return date?.takeIf { it.year in 2000..2100 }
    }
}
