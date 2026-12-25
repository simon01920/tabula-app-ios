package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.state.ActiveTimetable

/**
 * The non-empty, visible optional fields of an exam. Room, building and notes follow the timetable's `FieldVisibility`; subject, title, kind,
 * date, time and topics are always shown when present.
 */
data class ExamFacts(val room: String?, val building: String?, val notes: String?, /** Non-blank, in the user's order. */ val topics: List<String>) {
    /** "A214, FIIT" (user text only), or the one that exists, or null. */
    fun location(separator: String): String? = listOfNotNull(room, building).ifEmpty { null }?.joinToString(separator)

    companion object {
        fun of(exam: Exam, visibility: FieldVisibility): ExamFacts {
            fun shown(text: String?, field: LessonField) = if (visibility.isVisible(field)) EditorText.trimmedOrNil(text) else null
            return ExamFacts(
                shown(exam.room, LessonField.room), shown(exam.building, LessonField.building), shown(exam.notes, LessonField.notes),
                EditorText.cleanedList(exam.topics),
            )
        }

        /** The visibility that applies to [exam]: its timetable's, else the active timetable's, else everything. */
        fun visibility(exam: Exam, database: TabulaDatabase): FieldVisibility = visibility(exam.timetableID, database)

        /** The visibility of [timetableID]'s timetable, else the active timetable's, else everything. */
        fun visibility(timetableID: EntityID<Timetable>?, database: TabulaDatabase): FieldVisibility =
            (database.timetables.firstOrNull { it.id == timetableID && !it.isDeleted } ?: ActiveTimetable.resolve(database))?.fieldVisibility
                ?: FieldVisibility.all
    }
}

/** Texts of exams for the Exams tab, the exam detail and TalkBack. */
class ExamTexts(val renderer: LocalizedTextRenderer) {
    /** "Today" / "Tomorrow" / "in 5 days" / "Yesterday" / "3 days ago". */
    fun `when`(value: ExamWhen): String = value.count?.let { renderer.format(value.l10nKey, it) } ?: renderer.string(value.l10nKey)

    /** "Written exam", … for the known kinds; the user's own word for any other. */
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
        is ExamWeekGroup.Label.WeekOf -> renderer.format("exams.week.of", renderer.formatter.date(label.start, DateStyle.dayMonth))
    }

    /** Name of an exam period (derived ones get a generic name). */
    fun periodTitle(section: ExamPeriodSection): String = EditorText.trimmedOrNil(section.name) ?: renderer.string("exams.period.derived")

    /** "Oct 26 – Nov 6". */
    fun periodRange(range: LocalDateRange): String = renderer.format(
        "exams.period.range", renderer.formatter.date(range.start, DateStyle.dayMonth), renderer.formatter.date(range.end, DateStyle.dayMonth),
    )

    /** "3 exams", or "No exams yet" for zero. */
    fun periodCount(section: ExamPeriodSection): String =
        if (section.examCount == 0) renderer.string("exams.period.none") else renderer.format("exams.period.count", section.examCount)

    /** "A214, FIIT" with the language's separator, or the one that exists, or null. */
    fun location(facts: ExamFacts): String? = facts.location(separator = renderer.string("a11y.separator"))

    /** First three topics ("limits, derivatives and series"), with an ellipsis when there are more; null without topics. */
    fun topicsPreview(topics: List<String>): String? =
        if (topics.isEmpty()) null else renderer.formatter.list(topics.take(3)) + if (topics.size > 3) "…" else ""

    /**
     * The one-sentence TalkBack label of a row or the featured card: title, subject, kind, when, date, time, room, building and the completed
     * state, joined as a locale-aware list.
     */
    fun accessibilityLabel(row: ExamRow, facts: ExamFacts): String = renderer.formatter.list(
        listOfNotNull(
            EditorText.trimmedOrNil(row.exam.title), row.subject?.name, kind(row.exam.kind), `when`(row.`when`), fullDate(row.exam.date),
            time(row.exam), facts.room?.let { renderer.format("exams.a11y.room", it) },
            facts.building?.let { renderer.format("exams.a11y.building", it) },
            if (row.exam.isCompleted) renderer.string("exams.a11y.done") else null,
        ),
    )
}
