package sk.simondev.tabula.core.mais

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.Grade
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

// After sign-in (SCHOOL_SYNC_MAIS §2): read-only requests to a fixed list of student pages, sign-out detection, and table readers that
// find columns by their header names. The real grade and exam pages are not known yet (the owner's test,
// docs/checklists/MAIS_OWNER_TEST.md); until their addresses are added to `MAISStudentPage`, asking for them is `NotSupportedYet`. The
// readers are tested on hand-made pages only. "Prihlás" / "Odhlás" change real exam registrations: never on the list.

/** A student page Tabula may read. Only these exact paths under the university's `student` address, only GET, no query. */
enum class MAISStudentPage(val path: String) {
    /** The start page after sign-in (seen on the sign-in pages of TUKE, Prešov, Trnava). */
    home("home.mais"),
}

/** What the app may want from the student pages. */
enum class MAISStudentData {
    grades, exams, subjects;

    /** The page that holds it; null until the owner's test shows which one. */
    val page: MAISStudentPage? get() = null
}

/** The functions throw [MAISError]. */
class MAISStudentAccess(val university: MAISUniversity) {
    /** The request for [page], checked. */
    fun request(page: MAISStudentPage): MAISRequest {
        val student = university.student ?: throw MAISError.NotSupportedYet
        return MAISRequest.get(MAISUniversity.page(student, page.path)).also(::check)
    }

    /** The request for [data]: `NotSupportedYet` while its page is unknown. */
    fun request(data: MAISStudentData): MAISRequest = request(data.page ?: throw MAISError.NotSupportedYet)

    /** Refuses everything but a GET of a listed page; the transport calls it before every request and every redirect. */
    fun check(request: MAISRequest) {
        if (request.method != "GET" || request.form.isNotEmpty() || !allows(request.url)) throw MAISError.NotAllowed
    }

    fun allows(url: String): Boolean {
        val student = university.student ?: return false
        val address = MAISUniversity.parse(url)
        return address != null && MAISUniversity.isOnHost(address, of = student) && address.rawQuery == null && address.rawFragment == null &&
            MAISStudentPage.entries.any { MAISUniversity.parse(MAISUniversity.page(student, it.path))?.rawPath == address.rawPath }
    }

    /** Reads a page answer: `SessionExpired` when the sign-in has ended, `NotAllowed` when it came from elsewhere. */
    fun check(response: MAISResponse) {
        if (!MAISUniversity.isOnHost(MAISUniversity.parse(response.url), of = university.student)) throw MAISError.NotAllowed
        if (isSignedOut(response)) throw MAISError.SessionExpired
        if (response.status !in 200..299) throw MAISError.Unavailable
    }

    companion object {
        private val markers = listOf("j_password", "login/authenticate.mais")

        /** The sign-in page instead of the asked one (a redirect to it, its form), or 401/403. */
        fun isSignedOut(response: MAISResponse): Boolean {
            val path = MAISUniversity.parse(response.url)?.path.orEmpty().lowercase()
            if (response.status == 401 || response.status == 403 || path.endsWith("/login.mais") || "/login/" in path) return true
            if (response.status in 300..399 && response.location?.lowercase()?.contains("login") == true) return true
            val page = String(response.body.bytes, Charsets.ISO_8859_1)
            return markers.any { it in page }
        }
    }
}

/** Grades, exams and subjects read from student pages. */
data class MAISStudentResult(
    val subjects: List<SchoolSubject>,
    val grades: List<SchoolGrade>,
    val exams: List<SchoolExam>,
    /** Rows that had a value but could not be read (a grade that is not A–FX, a missing date). */
    val leftOut: Int,
) {
    /**
     * For `SchoolSnapshot.grades`: null when the page had none (nothing read, nothing changes), else the grades with the dates they span,
     * so older ones the page no longer shows (an earlier term) are kept.
     */
    val gradesPart: SchoolPart<SchoolGrade>? get() = part(grades) { it.date }
    /** For `SchoolSnapshot.exams`, the same way. */
    val examsPart: SchoolPart<SchoolExam>? get() = part(exams) { it.date }

    private fun <Item : JSONEncodable> part(items: List<Item>, date: (Item) -> LocalDate): SchoolPart<Item>? =
        if (items.isEmpty()) null else SchoolPart(items, LocalDateRange(items.minOf(date), items.maxOf(date)))

    val texts: List<LocalizedText>
        get() = if (leftOut > 0) listOf(LocalizedText(MAISStudentReader.leftOutKey, listOf(LocalizedArgument.Integer(leftOut)))) else emptyList()
}

object MAISStudentReader {
    internal const val leftOutKey = "mais.notice.leftOut"

    /** Header names, folded (no case, no diacritics), Slovak and English. */
    internal enum class Column(vararg val names: String) {
        subject("predmet", "nazov predmetu", "nazov", "subject", "course", "course name"),
        code("kod", "kod predmetu", "skratka", "code", "course code"),
        credits("kredity", "kredit", "pocet kreditov", "kr", "credits", "ects"),
        grade("hodnotenie", "znamka", "vysledok", "klasifikacia", "grade", "result", "mark"),
        date("datum", "datum hodnotenia", "datum skusky", "datum a cas", "termin", "date", "exam date"),
        attempt("pokus", "attempt"),
        time("cas", "zaciatok", "time", "start"),
        room("miestnost", "ucebna", "room", "place", "location"),
        type("typ", "typ terminu", "druh", "type", "kind"),
    }

    private val letters = mapOf("A" to 100, "B" to 150, "C" to 200, "D" to 250, "E" to 300, "FX" to 400)

    /** Slovak ECTS letters as Tabula grades (owner decision M-1): A=1 … E=3, FX=4, in hundredths. */
    fun gradeValue(text: String): Int? = letters[text.split(' ', '(', '-', ',').firstOrNull { it.isNotEmpty() }?.uppercase()]

    /**
     * The grades table of a page: a header row with at least subject and grade. [owner] is the connected student's name as the pages show it
     * (confirmed by the student when connecting); a page that does not show it is refused. Throws [MAISError].
     */
    fun grades(fromPage: ByteArray, owner: String): MAISStudentResult {
        val table = table(fromPage, listOf(Column.subject, Column.grade), owner)
        val grades = ArrayList<SchoolGrade>()
        var leftOut = 0
        val subjects = HashMap<String, SchoolSubject>()
        val ids = HashMap<String, Int>()
        for (row in table.rows) {
            fun cell(column: Column) = table.cell(row, column)
            val gradeText = cell(Column.grade)
            val name = cell(Column.subject)
            if (gradeText.isEmpty() || name.isEmpty()) continue
            val value = gradeValue(gradeText)
            val date = date(cell(Column.date))
            if (value == null || date == null) {
                leftOut += 1
                continue
            }
            val subject = subjectFor(name, cell(Column.code))
            subjects.putIfAbsent(subject.externalID, subject)
            val credits = cell(Column.credits).replace(',', '.').swiftDouble()?.let { it.coerceIn(0.0, 1000.0) }?.let { roundedInt(it * 100) } ?: 100
            val id = listOf(subject.externalID, date.isoString, cell(Column.attempt)).joinToString("|")
            val count = ids.merge(id, 1, Int::plus)!!
            grades += SchoolGrade(
                if (count > 1) "$id#$count" else id, subject.externalID, gradeText.parts(' ').firstOrNull().orEmpty().uppercase(), value,
                credits.coerceIn(Grade.weightRange), date,
            )
        }
        return MAISStudentResult(sorted(subjects), grades, emptyList(), leftOut)
    }

    /**
     * The exam dates table of a page: a header row with at least subject and date. The kind comes from a type column when it names one,
     * else it is a final exam. Throws [MAISError].
     */
    fun exams(fromPage: ByteArray, owner: String): MAISStudentResult {
        val table = table(fromPage, listOf(Column.subject, Column.date), owner)
        val exams = ArrayList<SchoolExam>()
        var leftOut = 0
        val subjects = HashMap<String, SchoolSubject>()
        val seen = HashSet<String>()
        for (row in table.rows) {
            fun cell(column: Column) = table.cell(row, column)
            val name = cell(Column.subject)
            if (name.isEmpty()) continue
            val date = date(cell(Column.date))
            if (date == null) {
                leftOut += 1
                continue
            }
            val subject = subjectFor(name, cell(Column.code))
            subjects.putIfAbsent(subject.externalID, subject)
            val time = time(cell(Column.time)) ?: time(cell(Column.date))
            val id = listOf(subject.externalID, date.isoString, time?.isoString.orEmpty()).joinToString("|")
            if (!seen.add(id)) continue
            val type = cell(Column.type)
            exams += SchoolExam(
                id, subject.externalID, type.ifEmpty { name }, ICSSchoolText.examKind(type) ?: ExamKind.final, date,
                listOfNotNull(time?.isoString, cell(Column.room).ifEmpty { null }).joinToString(" · ").ifEmpty { null },
            )
        }
        return MAISStudentResult(sorted(subjects), emptyList(), exams, leftOut)
    }

    private fun sorted(subjects: Map<String, SchoolSubject>): List<SchoolSubject> =
        subjects.values.sortedWith(Comparator<SchoolSubject> { a, b -> compareCanonical(a.name, b.name) }.thenByCanonical { it.externalID })

    private fun subjectFor(name: String, code: String) = SchoolSubject(if (code.isEmpty()) "name:" + ImportText.fold(name) else "code:$code", name)

    internal class Table(val rows: List<List<String>>, private val columns: Map<Column, Int>) {
        fun cell(row: List<String>, column: Column): String = columns[column]?.let(row::getOrNull).orEmpty()
    }

    /** The rows after the first header row that has [required], and where each column is. */
    internal fun table(data: ByteArray, required: List<Column>, owner: String): Table {
        val tokens = HTML.tokens(data) ?: throw MAISError.TooLarge
        // Whose page it is: the owner's name somewhere in the page text (outside tags), as a whole phrase.
        fun words(text: String) = ImportText.fold(text).partsWhere { !isLetter(it) && !isNumber(it) }
        val page = words(tokens.filterIsInstance<HTML.Token.Text>().joinToString(" ") { it.text }).joinToString(" ", " ", " ")
        // At least two words (a first name alone could be anybody), in either order ("Ján Novák", "Novák Ján").
        val parts = words(owner)
        if (parts.size < 2 || listOf(parts, parts.asReversed()).none { it.joinToString(" ", " ", " ") in page }) throw MAISError.NotYourData
        for (table in HTML.tables(tokens) ?: throw MAISError.TooLarge) {
            for ((index, row) in table.withIndex()) {
                val columns = header(row)
                if (!columns.keys.containsAll(required)) continue
                // A repeated header row inside the table is not data.
                return Table(table.drop(index + 1).filter { header(it) != columns }, columns)
            }
        }
        throw MAISError.NotSupportedYet
    }

    /** Columns of a header row: an exact name first, then a name followed by more words ("Dátum hodnotenia"). */
    internal fun header(row: List<String>): Map<Column, Int> {
        val cells = row.map { cell -> ImportText.fold(cell).trim { it in ".:*" } }
        val result = HashMap<Column, Int>()
        for (isExact in listOf(true, false)) {
            for (column in Column.entries) {
                if (column in result) continue
                val found = cells.indices.firstOrNull { index ->
                    index !in result.values && column.names.any { if (isExact) cells[index] == it else cells[index].startsWith("$it ") }
                }
                if (found != null) result[column] = found
            }
        }
        return result
    }

    /** "15.01.2027", "15. 1. 2027", "2027-01-15", also with a time after it; only years 2000…2100 ("15.01.27" is left out). */
    internal fun date(text: String): LocalDate? {
        val date = LocalDate.parse(text.parts(' ').firstOrNull().orEmpty()) ?: run {
            val numbers = text.split('.', ' ').filter { it.isNotEmpty() }.take(3).map { part -> part.swiftInt()?.takeIf { it in 0..9999 }?.toInt() ?: return null }
            if (numbers.size == 3) LocalDate.of(numbers[2], numbers[1], numbers[0]) else null
        }
        return date?.takeIf { it.year in 2000..2100 }
    }

    /** The first "H:MM" or "HH:MM" in [text]. */
    internal fun time(text: String): LocalTime? = text.split(' ', '-', '–').firstNotNullOfOrNull { word ->
        val parts = word.parts(':').take(2).map { part -> part.swiftInt()?.takeIf { it in 0..59 }?.toInt() }
        val (hour, minute) = if (parts.size == 2) parts else return@firstNotNullOfOrNull null
        if (hour == null || minute == null) null else LocalTime.of(hour, minute)
    }
}
