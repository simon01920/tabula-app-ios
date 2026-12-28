package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.holidays.HolidayCandidate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.util.UUID

/**
 * The terms & breaks editor's state. A term that lessons are limited to cannot be deleted (the lessons would silently stop occurring);
 * breaks and unused terms can. Change the lists with `copy`.
 */
data class TermsDraft(
    val timetableID: EntityID<Timetable>,
    val terms: List<Term>,
    val breaks: List<CalendarBreak>,
    private val originalTermIDs: Set<EntityID<Term>>,
    private val originalBreakIDs: Set<EntityID<CalendarBreak>>,
) {
    /** A problem that blocks saving. */
    sealed interface Issue {
        data class EmptyName(val id: EntityID<Term>) : Issue
        data class InvalidTermRange(val id: EntityID<Term>) : Issue
        data class InvalidBreakRange(val id: EntityID<CalendarBreak>) : Issue
        data class EmptyBreakName(val id: EntityID<CalendarBreak>) : Issue
    }

    /** Adds a term starting at [start] (default length 120 days). */
    fun addingTerm(name: String, start: LocalDate, id: EntityID<Term>): TermsDraft =
        copy(terms = terms + Term(id, EditorEntities.placeholderMeta, timetableID, name, LocalDateRange(start, start.adding(days = 120))))

    /** Adds a break starting at [start] (default length 7 days). */
    fun addingBreak(name: String, kind: BreakKind, start: LocalDate, id: EntityID<CalendarBreak>): TermsDraft = copy(
        breaks = breaks + CalendarBreak(id, EditorEntities.placeholderMeta, timetableID, name, LocalDateRange(start, start.adding(days = 6)), kind),
    )

    /** Appends looked-up holidays, except those whose dates a break of the draft already has. */
    fun addingBreaks(holidays: List<HolidayCandidate>): TermsDraft = copy(
        breaks = holidays.fold(breaks) { all, holiday ->
            if (all.any { it.range == holiday.range }) all
            else all + CalendarBreak(EntityID(UUID.randomUUID()), EditorEntities.placeholderMeta, timetableID, holiday.name, holiday.range, holiday.kind)
        },
    )

    /** Problems that block saving. */
    val issues: List<Issue>
        get() = terms.flatMap {
            listOfNotNull(
                if (EditorText.trimmedOrNil(it.name) == null) Issue.EmptyName(it.id) else null,
                if (it.range.isEmpty) Issue.InvalidTermRange(it.id) else null,
            )
        } + breaks.flatMap {
            listOfNotNull(
                if (EditorText.trimmedOrNil(it.name) == null) Issue.EmptyBreakName(it.id) else null,
                if (it.range.isEmpty) Issue.InvalidBreakRange(it.id) else null,
            )
        }

    val canSave: Boolean get() = issues.isEmpty()

    /** Mutations that store the edited terms and breaks and delete the removed ones. */
    fun mutations(): List<DatabaseMutation> =
        terms.map { DatabaseMutation.upsert(it.copy(name = EditorText.trimmedOrNil(it.name) ?: it.name)) } +
            breaks.map { DatabaseMutation.upsert(it.copy(name = EditorText.trimmedOrNil(it.name) ?: it.name)) } +
            (originalTermIDs - terms.map { it.id }.toSet()).sorted().map { DatabaseMutation.delete(it) } +
            (originalBreakIDs - breaks.map { it.id }.toSet()).sorted().map { DatabaseMutation.delete(it) }

    companion object {
        /** Loads the live terms and breaks of [timetableID] (global breaks have no timetable and are not edited here). */
        fun of(timetableID: EntityID<Timetable>, database: TabulaDatabase): TermsDraft {
            val terms = database.terms.filter { !it.isDeleted && it.timetableID == timetableID }
                .sortedWith(compareBy({ it.range.start }, { it.id }))
            val breaks = database.breaks.filter { !it.isDeleted && it.timetableID == timetableID }
                .sortedWith(compareBy({ it.range.start }, { it.id }))
            return TermsDraft(timetableID, terms, breaks, terms.map { it.id }.toSet(), breaks.map { it.id }.toSet())
        }

        /** Term IDs that lessons are limited to (not deletable). */
        fun lockedTerms(lessons: List<Lesson>, timetableID: EntityID<Timetable>): Set<EntityID<Term>> =
            lessons.filter { !it.isDeleted && it.timetableID == timetableID }
                .flatMapTo(HashSet()) { (it.validity as? LessonValidity.Terms)?.termIDs.orEmpty() }
    }
}
