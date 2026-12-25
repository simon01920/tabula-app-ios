package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.theme.AppSymbol
import java.util.Locale

/**
 * What the absence screens say: a record of missed lessons, never attendance. Turns the results of `AbsenceCounter` into catalog phrases,
 * sorts groups by urgency and names the counted period.
 */
object AbsencePresentation {
    /** Every key this type renders. */
    val catalogKeys = listOf(
        "absences.line.used", "absences.line.reached", "absences.line.over", "absences.line.count", "absences.line.missed",
        "absences.group.typed", "absences.period.footer", "absences.period.schoolYear", "absences.period.range",
        "absences.period.currentTerm",
    ) + AbsenceRecorder.Reason.entries.map(::rejectionKey)

    /** The alert message for a refused mark (`MutationError.AbsenceRejected`). */
    fun rejectionKey(reason: AbsenceRecorder.Reason): String = "absences.error.$reason"

    /**
     * Subjects by ID for naming courses, a live one preferred over a tombstone with the same ID: a course whose subject was deleted keeps
     * its name (its records still count).
     */
    fun subjectsByID(subjects: List<Subject>): Map<EntityID<Subject>, Subject> =
        subjects.groupBy { it.id }.mapValues { (_, same) -> same.firstOrNull { !it.isDeleted } ?: same.last() }

    /** The occurrences marked absent in [timetableID], or none while tracking is off (the switch hides every mark but keeps the records). */
    fun markedOccurrences(database: TabulaDatabase?, timetableID: EntityID<Timetable>): Set<OccurrenceID> {
        if (database == null || !database.settings.absenceSettings.isEnabled) return emptySet()
        return database.absences.filter { !it.isDeleted && it.timetableID == timetableID }.mapTo(HashSet()) { it.occurrenceID }
    }

    /**
     * The one-line summary of a group: "1 of 2 absences used · 1 remaining", "2 of 2 · allowance reached", "3 of 2 · 1 over", or
     * "2 absences" without an allowance. Never a negative remaining.
     */
    fun line(count: AbsenceGroupCount, renderer: LocalizedTextRenderer): String = line(count.count, count.allowance, renderer)

    /** The same for [count] absences against [allowance] (null = "2 absences"). */
    fun line(count: Int, allowance: Int?, renderer: LocalizedTextRenderer): String = when (val state = AbsenceState.of(count, allowance)) {
        AbsenceState.NoAllowance -> renderer.format("absences.line.count", count)
        // Plural on argument 1 (the allowance: "of 2 absences"), the other numbers positional.
        is AbsenceState.Under -> renderer.format("absences.line.used", allowance ?: 0, count, state.remaining)
        AbsenceState.Reached -> renderer.format("absences.line.reached", count, allowance ?: 0)
        is AbsenceState.Exceeded -> renderer.format("absences.line.over", count, allowance ?: 0, state.by)
    }

    /** "N missed lessons" (overall mode). */
    fun total(count: Int, renderer: LocalizedTextRenderer): String = renderer.format("absences.line.missed", count)

    /** The status symbol of a group: reached and exceeded get one, so the state is never carried by colour alone. */
    fun symbol(state: AbsenceState): AppSymbol? = when (state) {
        AbsenceState.Reached -> AppSymbol.absenceLimitReached
        is AbsenceState.Exceeded -> AppSymbol.absenceLimitExceeded
        is AbsenceState.Under, AbsenceState.NoAllowance -> null
    }

    /** "Matematika · Seminar", or the subject alone for lessons without a type. Unknown types show their raw value. */
    fun groupName(group: AbsenceGroup, subjects: Map<EntityID<Subject>, Subject>, renderer: LocalizedTextRenderer): String {
        val subject = subjects[group.subjectID]?.name.orEmpty()
        val type = group.lessonType ?: return subject
        return renderer.format("absences.group.typed", subject, VisibleLessonFields.name(type, renderer))
    }

    /**
     * Most urgent first: over the allowance (most over first), at it, below it (fewest remaining first), then groups without an allowance
     * (most absences first). Ties: the subjects' display order, then the type key.
     */
    fun sortedByUrgency(groups: List<AbsenceGroupCount>, subjects: Map<EntityID<Subject>, Subject>, locale: Locale): List<AbsenceGroupCount> {
        fun rank(count: AbsenceGroupCount): Pair<Int, Int> = when (val state = count.state) {
            is AbsenceState.Exceeded -> 0 to -state.by
            AbsenceState.Reached -> 1 to 0
            is AbsenceState.Under -> 2 to state.remaining
            AbsenceState.NoAllowance -> 3 to -count.count
        }
        val subjectOrder = SubjectOrder.comparator(locale)
        return groups.sortedWith(
            compareBy<AbsenceGroupCount>({ rank(it).first }, { rank(it).second }).thenComparator { a, b ->
                val left = subjects[a.group.subjectID]
                val right = subjects[b.group.subjectID]
                if (left == null || right == null || left.id == right.id) 0 else subjectOrder.compare(left, right)
            }.thenBy { it.group },
        )
    }

    /** The name of the counted period: the term's name, "School year 2026/27", or a date range. */
    fun periodName(period: AbsencePeriod, range: LocalDateRange, terms: List<Term>, renderer: LocalizedTextRenderer): String = when (period) {
        is AbsencePeriod.Range ->
            renderer.format("absences.period.range", renderer.formatter.date(range.start), renderer.formatter.date(range.end))
        // The term the range came from (a deleted term falls back to the current one, which `range` reflects).
        is AbsencePeriod.Term, AbsencePeriod.CurrentTerm -> terms.firstOrNull { !it.isDeleted && it.range == range }
            ?.let { EditorText.trimmedOrNil(it.name) ?: renderer.string("absences.period.currentTerm") } ?: schoolYearName(range, renderer)
        else -> schoolYearName(range, renderer)
    }

    /** "Period: Winter semester 2026/27" (always shown with a count). */
    fun periodFooter(name: String, renderer: LocalizedTextRenderer): String = renderer.format("absences.period.footer", name)

    /** "School year 2026/27" for a 1 Sep – 31 Aug range. */
    internal fun schoolYearName(range: LocalDateRange, renderer: LocalizedTextRenderer): String {
        val start = range.start.year
        return renderer.format("absences.period.schoolYear", "$start/${((start + 1) % 100).toString().padStart(2, '0')}")
    }
}
