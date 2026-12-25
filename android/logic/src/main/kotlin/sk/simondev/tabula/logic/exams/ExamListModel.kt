package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.thenByText

// The data behind the Exams tab: the next exam (featured), the other upcoming exams grouped by exam period (university) and week, and the
// history of past / completed exams.
//
//  - Upcoming = live, not completed, date >= today (an exam stays upcoming for the whole day).
//  - History = live and (completed or date < today). Newest first.
//  - Exam periods are `CalendarBreak`s of kind `examPeriod` that end today or later. An upcoming exam belongs to the first period (by start
//    date) that contains its date and applies to its timetable. For the university profile with no such break, two or more upcoming exams
//    form one *derived* period (first to last exam date).
//  - Exams outside every period are grouped by week. The featured exam is not repeated in the groups; its row names its period.

/** How close an exam is. The UI shows it with text and an icon ([symbolName]) as well as colour. */
enum class ExamUrgency(val symbolName: String) {
    later("calendar"), thisWeek("calendar"), soon("clock.fill"), tomorrow("exclamationmark.circle.fill"),
    today("exclamationmark.triangle.fill"), past("calendar");

    companion object {
        /** Urgency of an exam [daysUntil] days away (negative = past). */
        fun of(daysUntil: Int): ExamUrgency = when {
            daysUntil < 0 -> past
            daysUntil == 0 -> today
            daysUntil == 1 -> tomorrow
            daysUntil <= 3 -> soon
            daysUntil <= 7 -> thisWeek
            else -> later
        }
    }
}

/** "Today", "Tomorrow", "in 5 days", "Yesterday", "3 days ago". [count]: the argument of [l10nKey], if it has one. */
sealed class ExamWhen(val l10nKey: String, val count: Int? = null) {
    data object Today : ExamWhen("exams.when.today")
    data object Tomorrow : ExamWhen("exams.when.tomorrow")
    data class InDays(val days: Int) : ExamWhen("exams.when.inDays", days)
    data object Yesterday : ExamWhen("exams.when.yesterday")
    data class DaysAgo(val days: Int) : ExamWhen("exams.when.daysAgo", days)

    companion object {
        /** The phrase for an exam [daysUntil] days away. */
        fun of(daysUntil: Int): ExamWhen = when {
            daysUntil == 0 -> Today
            daysUntil == 1 -> Tomorrow
            daysUntil > 1 -> InDays(daysUntil)
            daysUntil == -1 -> Yesterday
            else -> DaysAgo(-daysUntil)
        }

        val allKeys = listOf("exams.when.today", "exams.when.tomorrow", "exams.when.inDays", "exams.when.yesterday", "exams.when.daysAgo")
    }
}

/** One exam as the lists show it. */
data class ExamRow(
    val exam: Exam,
    val subject: SubjectSummary?,
    /** Whole days from today to the exam date (negative = past). */
    val daysUntil: Int,
    /** Name of the exam period containing the exam (only set for the featured row; the others sit under the period). */
    val periodName: String? = null,
) {
    constructor(exam: Exam, subject: SubjectSummary?, today: LocalDate, periodName: String? = null) :
        this(exam, subject, today.days(to = exam.date), periodName)

    val id: EntityID<Exam> get() = exam.id
    val `when`: ExamWhen get() = ExamWhen.of(daysUntil)
    /** `past` for completed exams, whatever their date. */
    val urgency: ExamUrgency get() = if (exam.isCompleted) ExamUrgency.past else ExamUrgency.of(daysUntil)
}

/** Exams of one calendar week. */
data class ExamWeekGroup(val weekStart: LocalDate, val label: Label, val rows: List<ExamRow>) {
    sealed interface Label {
        data object ThisWeek : Label
        data object NextWeek : Label
        /** "Week of 26 Oct". */
        data class WeekOf(val start: LocalDate) : Label
    }
}

/** An exam period with the exams inside it. */
data class ExamPeriodSection(
    /** The break's id, or `derived`. */
    val id: String,
    /** The break's name (user text); null for a derived period. */
    val name: String?,
    val range: LocalDateRange,
    val isDerived: Boolean,
    /** Today lies within the range. */
    val isCurrent: Boolean,
    /** Upcoming exams inside the period, including the featured one. */
    val examCount: Int,
    /** The exams to list under the header (without the featured one). */
    val rows: List<ExamRow>,
)

/** The whole Exams tab. */
data class ExamListModel(
    val next: ExamRow?,
    val periods: List<ExamPeriodSection>,
    val weeks: List<ExamWeekGroup>,
    val history: List<ExamRow>,
) {
    /** Nothing to show on either segment. */
    val isEmpty: Boolean get() = next == null && periods.isEmpty() && weeks.isEmpty() && history.isEmpty()
    val hasUpcoming: Boolean get() = next != null

    companion object {
        /** Builds the model from the live exams of [database] as seen on [today]. */
        fun make(database: TabulaDatabase, today: LocalDate, context: CalendarContext): ExamListModel {
            val subjects = database.subjects.filter { !it.isDeleted }.asReversed().associate { it.id to SubjectSummary(it) }
            fun row(exam: Exam, period: String? = null) = ExamRow(exam, exam.subjectID?.let(subjects::get), today, period)
            val (upcoming, history) = database.exams.filter { !it.isDeleted }.partition { !it.isCompleted && it.date >= today }
                .let { (a, b) -> a.sortedWith(order) to b.sortedWith(historyOrder).map { row(it) } }
            if (upcoming.isEmpty()) return ExamListModel(null, emptyList(), emptyList(), history)

            val candidates = periodCandidates(database, upcoming, today)
            fun period(exam: Exam): Candidate? = candidates.firstOrNull {
                exam.date in it.section.range && (it.timetableID == null || exam.timetableID == null || it.timetableID == exam.timetableID)
            }
            val featured = upcoming.first()
            val others = upcoming.drop(1).groupBy(::period)
            val sections = candidates.map { candidate ->
                val rows = others[candidate].orEmpty().map { row(it) }
                candidate.section.copy(rows = rows, examCount = rows.size + if (period(featured) === candidate) 1 else 0)
            }
            val thisWeek = context.startOfWeek(today)
            val weeks = others[null].orEmpty().groupBy { context.startOfWeek(it.date) }.map { (start, exams) ->
                val label = when (thisWeek.days(to = start)) {
                    0 -> ExamWeekGroup.Label.ThisWeek
                    7 -> ExamWeekGroup.Label.NextWeek
                    else -> ExamWeekGroup.Label.WeekOf(start)
                }
                ExamWeekGroup(start, label, exams.map { row(it) })
            }
            return ExamListModel(row(featured, period(featured)?.section?.name), sections, weeks, history)
        }

        private class Candidate(val section: ExamPeriodSection, val timetableID: EntityID<Timetable>?)

        /** Date, start time (no start sorts last), title, id. */
        private val order: Comparator<Exam> =
            compareBy<Exam>({ it.date }, { it.start?.minuteOfDay ?: Int.MAX_VALUE }).thenByText { it.title }.thenBy { it.id }

        /** Newest first: date, start (no start = midnight), id. */
        private val historyOrder: Comparator<Exam> =
            compareBy<Exam>({ it.date }, { it.start ?: LocalTime.midnight }, { it.id }).reversed()

        /** The exam-period breaks that end today or later (with the timetable they apply to), or the derived period. */
        private fun periodCandidates(database: TabulaDatabase, upcoming: List<Exam>, today: LocalDate): List<Candidate> {
            fun section(id: String, name: String?, range: LocalDateRange, isDerived: Boolean) =
                ExamPeriodSection(id, name, range, isDerived, isCurrent = today in range, examCount = 0, rows = emptyList())
            val breaks = database.breaks
                .filter { !it.isDeleted && it.kind == BreakKind.examPeriod && !it.range.isEmpty && it.range.end >= today }
                .sortedWith(compareBy({ it.range.start }, { it.range.end }, { it.id }))
            if (breaks.isNotEmpty()) return breaks.map { Candidate(section(it.id.uuidString, it.name, it.range, isDerived = false), it.timetableID) }
            if (database.settings.profile.effective != UserProfile.university || upcoming.size < 2) return emptyList()
            val range = LocalDateRange(upcoming.minOf { it.date }, upcoming.maxOf { it.date })
            return listOf(Candidate(section("derived", null, range, isDerived = true), null))
        }
    }
}
