package sk.simondev.tabula.logic.exams

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.compareScalars

// The data behind the Exams tab: the next exam (featured), the other upcoming exams grouped by exam period (university) and week, and the
// history of past / completed exams.
//
// Rules:
//  - Upcoming = live, not completed, date ≥ today. An exam on today's date stays upcoming for the whole day.
//  - History = live and (completed or date < today). Newest first. An uncompleted past exam offers "mark done".
//  - Sort order of upcoming exams: date, start time (no start sorts last), title, id.
//  - Exam periods are `CalendarBreak`s of kind `examPeriod` that end today or later. An upcoming exam belongs to the first period (by start
//    date) that contains its date and applies to its timetable. For the university profile with no such break, two or more upcoming exams
//    form one derived period (first to last exam date).
//  - Exams outside every period are grouped by week (honours the first weekday).
//  - The featured exam is not repeated in the groups; `periodName` of its row names its period.

/** How close an exam is. Escalates towards the exam; the UI shows it with text and an icon as well as colour. */
enum class ExamUrgency(
    /** Symbol that accompanies the urgency (never colour alone). */
    val symbolName: String,
) {
    later("calendar"),
    thisWeek("calendar"),
    soon("clock.fill"),
    tomorrow("exclamationmark.circle.fill"),
    today("exclamationmark.triangle.fill"),
    past("calendar");

    /** The symbol that stresses imminence; null where the urgency is no more than "a date" (next to the date line's calendar). */
    val emphasisSymbolName: String? get() = if (this == today || this == tomorrow || this == soon) symbolName else null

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

/** "Today", "Tomorrow", "in 5 days", "Yesterday", "3 days ago". */
sealed class ExamWhen(
    /** Catalog key (plural variations on `%lld` for [InDays] / [DaysAgo]). */
    val l10nKey: String,
) {
    /** The `%lld` argument, if the key has one. */
    open val count: Int? get() = null

    data object Today : ExamWhen("exams.when.today")
    data object Tomorrow : ExamWhen("exams.when.tomorrow")
    data class InDays(override val count: Int) : ExamWhen("exams.when.inDays")
    data object Yesterday : ExamWhen("exams.when.yesterday")
    data class DaysAgo(override val count: Int) : ExamWhen("exams.when.daysAgo")

    companion object {
        /** The phrase for an exam [daysUntil] days away. */
        fun of(daysUntil: Int): ExamWhen = when {
            daysUntil == 0 -> Today
            daysUntil == 1 -> Tomorrow
            daysUntil > 1 -> InDays(daysUntil)
            daysUntil == -1 -> Yesterday
            else -> DaysAgo(-daysUntil)
        }

        /** Every catalog key [l10nKey] can return. */
        val allKeys: List<String> =
            listOf("exams.when.today", "exams.when.tomorrow", "exams.when.inDays", "exams.when.yesterday", "exams.when.daysAgo")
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
    val whenText: ExamWhen get() = ExamWhen.of(daysUntil)
    /** [ExamUrgency.past] for completed exams, whatever their date. */
    val urgency: ExamUrgency get() = if (exam.isCompleted) ExamUrgency.past else ExamUrgency.of(daysUntil)
    /** False when the exam is further away (or further back) than [relativeTimeHorizonDays]. */
    val showsRelativeTime: Boolean get() = daysUntil in -relativeTimeHorizonDays..relativeTimeHorizonDays

    companion object {
        /** Beyond this many days "in 91 days" carries no meaning, so only the date is shown. */
        const val relativeTimeHorizonDays = 14
    }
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
    val examCount: Int = 0,
    /** The exams to list under the header (without the featured one). */
    val rows: List<ExamRow> = emptyList(),
)

/** The whole Exams tab. */
data class ExamListModel(
    val next: ExamRow?, val periods: List<ExamPeriodSection>, val weeks: List<ExamWeekGroup>, val history: List<ExamRow>,
) {
    /** Nothing to show on either segment. */
    val isEmpty: Boolean get() = next == null && periods.isEmpty() && weeks.isEmpty() && history.isEmpty()
    /** At least one upcoming exam. */
    val hasUpcoming: Boolean get() = next != null

    companion object {
        /** Builds the model from the live exams of [database] as seen on [today]. */
        fun make(database: TabulaDatabase, today: LocalDate, context: CalendarContext): ExamListModel {
            val subjects = database.subjects.filter { !it.isDeleted }.associate { it.id to SubjectSummary(it) }
            fun row(exam: Exam, period: String? = null) = ExamRow(exam, subjects[exam.subjectID], today, period)
            val live = database.exams.filter { !it.isDeleted }
            val upcoming = live.filter { !it.isCompleted && it.date >= today }.sortedWith(order)
            val history = live.filter { it.isCompleted || it.date < today }
                .sortedWith(compareBy<Exam>({ it.date }, { it.start ?: LocalTime.midnight }, { it.id }).reversed()).map { row(it) }
            val first = upcoming.firstOrNull() ?: return ExamListModel(null, emptyList(), emptyList(), history)

            val candidates = periodCandidates(database, upcoming, today)
            val byPeriod = upcoming.groupBy { exam ->
                candidates.firstOrNull { (section, timetableID) ->
                    exam.date in section.range && (timetableID == null || exam.timetableID == null || timetableID == exam.timetableID)
                }?.first?.id
            }
            val sections = candidates.map { (section, _) ->
                val exams = byPeriod[section.id].orEmpty()
                section.copy(examCount = exams.size, rows = exams.filter { it !== first }.map { row(it) })
            }
            val todayWeek = context.startOfWeek(today)
            val weeks = byPeriod[null].orEmpty().filter { it !== first }.groupBy { context.startOfWeek(it.date) }.map { (start, exams) ->
                val label = when (todayWeek.days(to = start)) {
                    0 -> ExamWeekGroup.Label.ThisWeek
                    7 -> ExamWeekGroup.Label.NextWeek
                    else -> ExamWeekGroup.Label.WeekOf(start)
                }
                ExamWeekGroup(start, label, exams.map { row(it) })
            }
            val featuredPeriod = candidates.firstOrNull { (section, _) -> byPeriod[section.id].orEmpty().any { it === first } }
            return ExamListModel(row(first, featuredPeriod?.first?.name), sections, weeks, history)
        }

        private val order: Comparator<Exam> = compareBy<Exam>({ it.date }, { it.start?.minuteOfDay ?: Int.MAX_VALUE })
            .thenComparator { a, b -> compareScalars(a.title, b.title) }.thenBy { it.id }

        /** The exam-period breaks that end today or later (with the timetable they apply to), or the derived period. */
        private fun periodCandidates(
            database: TabulaDatabase, upcoming: List<Exam>, today: LocalDate,
        ): List<Pair<ExamPeriodSection, EntityID<Timetable>?>> {
            val breaks = database.breaks
                .filter { !it.isDeleted && it.kind == BreakKind.examPeriod && !it.range.isEmpty && it.range.end >= today }
                .sortedWith(compareBy({ it.range.start }, { it.range.end }, { it.id }))
            if (breaks.isNotEmpty()) return breaks.map {
                ExamPeriodSection(it.id.uuidString, it.name, it.range, isDerived = false, isCurrent = today in it.range) to it.timetableID
            }
            if (database.settings.profile.effective != UserProfile.university || upcoming.size < 2) return emptyList()
            val range = LocalDateRange(upcoming.first().date, upcoming.last().date)
            return listOf(ExamPeriodSection("derived", null, range, isDerived = true, isCurrent = today in range) to null)
        }
    }
}
