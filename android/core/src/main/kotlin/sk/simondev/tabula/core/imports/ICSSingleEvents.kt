package sk.simondev.tabula.core.imports

import java.time.Instant
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*

// One-time events of a calendar import (STUDENT_TOOLS.md §4.1, "Pick in the preview"): listed apart from the weekly lessons,
// each with a suggestion; the student's choice per event goes into `ICSImportResult.payload(choices)`. Nothing becomes an exam unseen.

/** What the student does with one single event. */
enum class ICSSingleChoice {
    /** An exam of the new timetable. */
    exam,
    /** A lesson on that one date, exactly as the import has always made it. */
    lesson,
    /** Nothing. */
    leaveOut;

    val l10nKey: String get() = "import.calendar.single.choice.$name"
}

/** An event of the file that is no weekly lesson (it occurs once in its slot), or whose name or category says exam. */
data class ICSSingleEvent(
    val date: LocalDate,
    /** Null for an exam day without a time (an all-day event). */
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    /** The title as the import reads it (lesson type words taken out). */
    val subject: String,
    val lessonType: LessonType? = null,
    val room: String? = null,
    /** The kind its SUMMARY or CATEGORIES names (`ICSSchoolText.suggestedExamKind`); the kind when it is chosen as an exam. */
    val examKind: ExamKind? = null,
    /**
     * Exam when it names a kind and its event has at most 2 dates (a weekly "Test Driven Development" stays a lesson, a one-off exam
     * at a lesson's usual slot is an exam), or for an exam day; else a lesson.
     */
    val suggestion: ICSSingleChoice,
) {
    /** What the student may pick: a day without a time can be no lesson. */
    val choices: List<ICSSingleChoice> get() = if (start == null) listOf(ICSSingleChoice.exam, ICSSingleChoice.leaveOut) else ICSSingleChoice.entries

    /** The occurrence it is among `ICSImportResult.occurrences`; null for an all-day event. */
    internal val occurrence: ICSOccurrence? get() = if (start == null || end == null) null else ICSOccurrence(date, start, end, subject, lessonType, room)
}

/** The suggestions, one per `singles` element. */
val ICSImportResult.suggestedChoices: List<ICSSingleChoice> get() = singles.map { it.suggestion }

/**
 * The timetable with [choices] applied, one per `singles` element in order (missing ones = the suggestion; a choice the event does not
 * offer = `leaveOut`). `lesson` for every timed event gives exactly `payload`, byte for byte.
 *
 * The lessons are made from the occurrences that stay lessons, as `payload` is from all of them (so the timetable resolves to exactly
 * those). None left: a timetable without lessons that keeps `payload`'s name and times; without an exam either → [ICSImportError.NoLessons].
 * Over a share format limit (1,000 exams) → [ICSImportError.TooLarge].
 */
fun ICSImportResult.payload(choices: List<ICSSingleChoice>): SharePayloadV1 {
    val result = draft(choices)
    if (result.lessons.isEmpty() && result.exams.isEmpty()) throw ICSImportError.NoLessons
    if (result == payload) return payload // checked by `ICSImport.result`
    result.validateImport()
    return result
}

/** What `payload(choices)` makes, before its checks: the counts of choices that cannot be imported. */
fun ICSImportResult.draft(choices: List<ICSSingleChoice>): SharePayloadV1 {
    val removed = HashSet<ICSOccurrence>()
    val exams = ArrayList<ICSSingleEvent>()
    singles.forEachIndexed { index, single ->
        val choice = (choices.getOrNull(index) ?: single.suggestion).takeIf { it in single.choices } ?: ICSSingleChoice.leaveOut
        if (choice != ICSSingleChoice.lesson) single.occurrence?.let(removed::add)
        if (choice == ICSSingleChoice.exam) exams += single
    }
    val kept = occurrences.filter { it !in removed }
    val result = when {
        removed.isEmpty() -> payload
        kept.isEmpty() -> ICSTimetable.withoutLessons(payload.timetable.name, payload.timetable.timeStructure)
        else -> ICSTimetable.payload(kept, payload.timetable.name, breakName)
    }
    if (exams.isEmpty()) return result
    val subjects = result.subjects.map { ExamSubjects.words(it.name) }
    return result.copy(includesTasks = true, exams = exams.map {
        ShareExam(it.subject, it.examKind ?: ExamKind.written, ExamSubjects.index(it.subject, subjects), it.date, it.start, it.end, it.room)
    })
}

/** The exams that are new to a timetable, and how many were already there. */
class CalendarExams(val exams: List<Exam>, val skipped: Int)

/**
 * A calendar's exams (a chosen result with exams and no lessons) for the existing timetable [into] of [database] (STUDENT_TOOLS.md §4.1):
 * each gets the subject of THAT timetable that its title names (the payload's own subject is ignored), new IDs and metadata. An exam
 * already there (same title, date and start in that timetable, or earlier in [shared]) is skipped and counted. The caller adds them.
 */
fun calendarExams(
    shared: List<ShareExam>, into: EntityID<Timetable>, database: TabulaDatabase, ids: IDGenerator, clock: TimestampClock, now: Instant,
): CalendarExams {
    val subjects = database.subjects.filter { it.timetableID == into && !it.isDeleted }
    val names = subjects.map { ExamSubjects.words(it.name) }
    // The title folded, so "Math Exam" is "math exam".
    fun key(title: String, date: LocalDate, start: LocalTime?) = Triple(ImportText.fold(title), date, start)
    val seen = database.exams.filter { it.timetableID == into && !it.isDeleted }.mapTo(HashSet()) { key(it.title, it.date, it.start) }
    val new = shared.filter { seen.add(key(it.title, it.date, it.start)) }
    return CalendarExams(new.map {
        Exam(
            ids.next(), EntityMeta.created(at = clock.tick(now)), into, ExamSubjects.index(it.title, names)?.let { index -> subjects[index].id }, it.title,
            it.kind, it.date, it.start, it.end, it.room, it.building, it.topics, it.notes,
        )
    }, shared.size - new.size)
}

internal object ExamSubjects {
    /** The folded words (runs of letters and digits). */
    fun words(text: String): List<String> = ImportText.fold(text).partsWhere { !isLetter(it) && !isNumber(it) }

    /**
     * The subject of an exam titled [title]: the one whose words ([names], see [words]) are consecutive words of the title ("Lineárna
     * algebra" in "LINEÁRNA ALGEBRA – písomka"). A name of 2 letters or fewer ("IT", "M") matches only the whole title. Of several, the one
     * with the most words; a tie → null: an exam never adds a subject and never guesses between two. No subject at all: word **stems**
     * (Slovak and Czech inflect, "Zápočet z fyziky" names "Fyzika"), taken only when exactly one subject matches so.
     * shortcut: Japanese and Chinese titles have no spaces, so only a title that is exactly the subject matches; upgrade with a word
     * segmenter if such calendars turn up.
     */
    fun index(title: String, names: List<List<String>>): Int? {
        val words = words(title)
        fun matches(name: List<String>, isSame: (String, String) -> Boolean) =
            words.windowed(name.size).any { part -> part.indices.all { isSame(part[it], name[it]) } }
        fun isShort(name: List<String>) = name.sumOf { it.characterCount } <= 2
        val found = names.indices.filter { index ->
            val name = names[index]
            name.isNotEmpty() && if (isShort(name)) name == words else matches(name, String::equals)
        }
        if (found.isNotEmpty()) {
            val longest = found.maxOf { names[it].size }
            return found.singleOrNull { names[it].size == longest }
        }
        return names.indices.singleOrNull { names[it].isNotEmpty() && !isShort(names[it]) && matches(names[it], ::isStem) }
    }

    /** Equal, or after a common beginning of 4+ letters the subject word ends as a nominative and the title word as another case. */
    private fun isStem(titleWord: String, subjectWord: String): Boolean {
        if (titleWord == subjectWord) return true
        val a = titleWord.characters()
        val b = subjectWord.characters()
        val common = a.zip(b).takeWhile { (x, y) -> x == y }.size
        return common >= 4 && b.drop(common).joinToString("") in subjectEndings && a.drop(common).joinToString("") in titleEndings
    }

    /** Slovak and Czech endings (folded): a subject's name (nominative) and the same word in a title (other cases). */
    private val subjectEndings = setOf("", "a", "o", "e", "y", "ia", "ie")
    private val titleEndings = setOf("a", "e", "i", "o", "u", "y", "ou", "om", "ej", "ov", "ie", "ii", "iu", "ami", "ach")
}

/** How often an exam kind is named: the first such event's kind and how many occurrences that event itself has. */
internal class NamedExam(val kind: ExamKind, val eventDates: Int)

/**
 * The single events of sorted [occurrences]: those whose slot (weekday, start, end, subject, type, room) has only their date, and those
 * [examKinds] names; plus [examDays], each (date, title, type, room) once. Ascending by date, all-day first, then start, end, subject,
 * type, room.
 */
internal fun singles(occurrences: List<ICSOccurrence>, examKinds: Map<ICSOccurrence, NamedExam>, examDays: List<ICSSingleEvent>): List<ICSSingleEvent> {
    // The same weekday at the same times, whatever the date.
    fun slot(item: ICSOccurrence): Pair<Weekday, ICSOccurrence> = item.date.weekday to item.copy(date = LocalDate.earliest)
    val counts = occurrences.groupingBy(::slot).eachCount()
    val timed = occurrences.filter { it in examKinds || counts[slot(it)] == 1 }.map {
        val exam = examKinds[it]
        ICSSingleEvent(
            it.date, it.start, it.end, it.subject, it.lessonType, it.room, exam?.kind,
            if (exam != null && exam.eventDates <= 2) ICSSingleChoice.exam else ICSSingleChoice.lesson,
        )
    }
    val text = Comparator(::compareScalars)
    return (examDays.distinctBy { it.copy(examKind = null) } + timed).sortedWith(
        compareBy<ICSSingleEvent>({ it.date }, { it.start?.minuteOfDay ?: -1 }, { it.end?.minuteOfDay ?: -1 }).thenBy(text) { it.subject }
            .thenBy(text) { it.lessonType?.rawValue.orEmpty() }.thenBy(text) { it.room.orEmpty() },
    )
}
