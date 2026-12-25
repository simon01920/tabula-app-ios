package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.SubjectSummary
import kotlin.math.abs

/** How the exam editor asks for the time: a view over the stored start / end. */
enum class ExamTimeMode {
    lesson, custom, allDay;

    /** Catalog key of the option. */
    val l10nKey: String get() = "exams.editor.when.$name"
}

/** One lesson of the exam's date that "During a lesson" can take its times from. */
data class ExamLessonChoice(val id: OccurrenceID, val subject: SubjectSummary, val start: LocalTime, val end: LocalTime) {
    companion object {
        /** The choices of a day: lessons that are not cancelled, by start time. */
        fun choices(lessons: List<ResolvedLesson>): List<ExamLessonChoice> = lessons.filter { it.status != ResolvedLesson.Status.cancelled }
            .sortedWith(compareBy({ it.startTime }, { it.id })).map { ExamLessonChoice(it.id, it.subject, it.startTime, it.endTime) }
    }
}

/**
 * What the "done" action of an exam is called and where it lives: "I've Taken This Exam" from the exam date on, as a button; before that
 * "Move to History" in the ⋯ menu. Both do the same thing (`completeExam`).
 */
enum class ExamCompletionAction {
    takenIt, moveToHistory;

    /** Catalog key of the label. */
    val l10nKey: String get() = "exams.action.$name"

    /** True: a button in the detail's body. False: only in the ⋯ menu. */
    val isPrimaryButton: Boolean get() = this == takenIt

    companion object {
        fun of(examDate: LocalDate, today: LocalDate): ExamCompletionAction = if (today >= examDate) takenIt else moveToHistory
        val allKeys = entries.map { it.l10nKey }
    }
}

/** Beyond this many days "in 91 days" carries no meaning, so only the date is shown. */
const val relativeTimeHorizonDays = 14

/** False when the exam is further away (or further back) than [relativeTimeHorizonDays]. */
val ExamRow.showsRelativeTime: Boolean get() = abs(daysUntil) <= relativeTimeHorizonDays

/** The symbol that stresses imminence; null where the urgency is no more than "a date" (no second calendar next to the date line). */
val ExamUrgency.emphasisSymbolName: String?
    get() = if (this == ExamUrgency.today || this == ExamUrgency.tomorrow || this == ExamUrgency.soon) symbolName else null
