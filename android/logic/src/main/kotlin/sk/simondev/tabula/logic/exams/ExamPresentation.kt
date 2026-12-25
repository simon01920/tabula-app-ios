package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.state.ActiveTimetable

// Texts and visible facts of exams for the Exams tab, the exam detail and TalkBack.
//
// Field rule: room, building and notes follow the timetable's `FieldVisibility` (a disabled field is hidden everywhere; an
// enabled-but-empty field is simply absent). The timetable is the exam's own, else the active one. Subject, title, kind, date, time and
// topics are always shown when present. No sentence is concatenated from translated fragments; user text is inserted verbatim.

/** The non-empty, visible optional fields of an exam. */
data class ExamFacts(
    val room: String?,
    val building: String?,
    val notes: String?,
    /** Non-blank topics in the user's order. */
    val topics: List<String>,
) {
    constructor(exam: Exam, visibility: FieldVisibility) : this(
        room = EditorText.trimmedOrNull(exam.room).takeIf { visibility.isVisible(LessonField.room) },
        building = EditorText.trimmedOrNull(exam.building).takeIf { visibility.isVisible(LessonField.building) },
        notes = EditorText.trimmedOrNull(exam.notes).takeIf { visibility.isVisible(LessonField.notes) },
        topics = EditorText.cleanedList(exam.topics),
    )

    /**
     * "A214, FIIT" (user text only), or the one that exists, or null. [separator] is the language's list separator (`a11y.separator`: "、" in
     * Japanese, never a hard-coded Latin comma).
     */
    fun location(separator: String): String? = listOfNotNull(room, building).joinToString(separator).ifEmpty { null }

    companion object {
        /** The visibility that applies to [exam]: its timetable's, else the active timetable's, else everything. */
        fun visibility(exam: Exam, database: TabulaDatabase): FieldVisibility = visibility(exam.timetableID, database)

        /** The visibility of [timetableID]'s timetable, else the active timetable's, else everything. */
        fun visibility(timetableID: EntityID<Timetable>?, database: TabulaDatabase): FieldVisibility =
            (database.timetables.firstOrNull { it.id == timetableID && !it.isDeleted } ?: ActiveTimetable.resolve(database))?.fieldVisibility
                ?: FieldVisibility.all
    }
}

/** Renders exam texts with a [LocalizedTextRenderer]. */
class ExamTexts(val renderer: LocalizedTextRenderer) {
    private fun text(value: String) = CatalogArgument.Text(value)

    /** "Today" / "Tomorrow" / "in 5 days" / "Yesterday" / "3 days ago". */
    fun whenText(value: ExamWhen): String = renderer.format(value.l10nKey, listOfNotNull(value.count?.let { CatalogArgument.Integer(it.toLong()) }))

    /** "Written exam", … for the known kinds; the user's own word for any other (open vocabulary). */
    fun kind(kind: ExamKind): String = if (kind.isKnown) renderer.string("exams.kind.${kind.rawValue}") else kind.rawValue

    /** "Tue, Oct 20". */
    fun date(date: LocalDate): String = renderer.formatter.date(date, DateStyle.weekdayDayMonth)

    /** "Tuesday, October 20, 2026". */
    fun fullDate(date: LocalDate): String = renderer.formatter.date(date, DateStyle.full)

    /** "8:00" or "8:00 – 9:30"; null without a start (an end alone is not shown). */
    fun time(exam: Exam): String? {
        val start = exam.start ?: return null
        val end = exam.end
        return if (end != null && end > start) renderer.formatter.timeRange(start, end) else renderer.formatter.time(start)
    }

    /** Header of a week group. */
    fun weekTitle(label: ExamWeekGroup.Label): String = when (label) {
        ExamWeekGroup.Label.ThisWeek -> renderer.string("exams.week.thisWeek")
        ExamWeekGroup.Label.NextWeek -> renderer.string("exams.week.nextWeek")
        is ExamWeekGroup.Label.WeekOf -> renderer.format("exams.week.of", listOf(text(renderer.formatter.date(label.start, DateStyle.dayMonth))))
    }

    /** Name of an exam period (derived ones get a generic name). */
    fun periodTitle(section: ExamPeriodSection): String = EditorText.trimmedOrNull(section.name) ?: renderer.string("exams.period.derived")

    /** "Oct 26 – Nov 6". */
    fun periodRange(range: LocalDateRange): String =
        renderer.format("exams.period.range", listOf(range.start, range.end).map { text(renderer.formatter.date(it, DateStyle.dayMonth)) })

    /** "3 exams" (plural variations), or "No exams yet" for zero. */
    fun periodCount(section: ExamPeriodSection): String =
        if (section.examCount == 0) renderer.string("exams.period.none")
        else renderer.format("exams.period.count", listOf(CatalogArgument.Integer(section.examCount.toLong())))

    /** "A214, FIIT" with the language's separator, or the one that exists, or null. */
    fun location(facts: ExamFacts): String? = facts.location(renderer.string("a11y.separator"))

    /** First three topics ("limits, derivatives and series"), with an ellipsis when there are more; null without topics. */
    fun topicsPreview(topics: List<String>): String? =
        if (topics.isEmpty()) null else renderer.formatter.list(topics.take(3)) + if (topics.size > 3) "…" else ""

    /**
     * The one-sentence TalkBack label of a row or the featured card: title, subject, kind, when, date, time, room, building and the completed
     * state, joined as a locale-aware list.
     */
    fun accessibilityLabel(row: ExamRow, facts: ExamFacts): String = renderer.formatter.list(listOfNotNull(
        EditorText.trimmedOrNull(row.exam.title), row.subject?.name, kind(row.exam.kind), whenText(row.whenText), fullDate(row.exam.date),
        time(row.exam), facts.room?.let { renderer.format("exams.a11y.room", listOf(text(it))) },
        facts.building?.let { renderer.format("exams.a11y.building", listOf(text(it))) },
        if (row.exam.isCompleted) renderer.string("exams.a11y.done") else null,
    ))
}
