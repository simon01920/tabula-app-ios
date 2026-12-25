package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.DaySchedule
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schedule.*

/**
 * The Timetable tab's shown week (plus the selected day), each date resolved once per pass. Every output equals the per-call factory it
 * replaces (tested).
 */
class ResolvedWeek(val selection: TimetableSelection, val resolver: ScheduleResolver) {
    /** The week start the layouts use (normally `selection.weekStart`). */
    val layoutWeekStart: LocalDate = resolver.context.startOfWeek(selection.weekStart)
    private val resolutions: Map<LocalDate, DayResolution> =
        (week(selection.weekStart) + week(layoutWeekStart) + selection.selectedDate).distinct().associateWith { resolver.resolution(it) }

    /** `resolver.resolution(date)` (resolved now when the date is outside the week). */
    fun resolution(date: LocalDate): DayResolution = resolutions[date] ?: resolver.resolution(date)

    fun day(date: LocalDate): DaySchedule = resolution(date).schedule

    /** = `WeekStripModel.make(selection, today, resolver)`. */
    fun strip(today: LocalDate): WeekStripModel = WeekStripModel.make(selection, today, resolver, ::day)

    /** The layout week's dates the timetable shows (its enabled days). */
    private val layoutDays: List<DaySchedule>
        get() = week(layoutWeekStart).filter { it.weekday in resolver.timetable.enabledDays }.map(::day)

    /** = `GridLayout.week(selection.weekStart, resolver)`. */
    fun gridLayout(): GridLayout {
        val cycleWeek = resolver.rotation.cycleWeek(on = layoutWeekStart.adding(days = 3))
        return GridLayout.make(layoutDays, resolver).copy(
            weekStart = layoutWeekStart, cycleWeek = cycleWeek, cycleLabel = cycleWeek?.let(resolver.rotation::labelForCycleWeek),
        )
    }

    /** = `TimeBlockLayout.week(selection.weekStart, resolver)`. */
    fun timeBlockWeekLayout(): TimeBlockLayout = TimeBlockLayout.make(layoutDays)

    /** The modification reasons of every changed occurrence on [dates] (later dates win on a repeated id). */
    fun reasons(dates: List<LocalDate>): Map<OccurrenceID, List<ModificationReason>> =
        dates.flatMap { resolution(it).changes }.associate { it.occurrenceID to it.reasons }

    /** Tasks, exams and absences of the seven shown days and the selected day. */
    fun lessonWork(database: TabulaDatabase?): LessonWorkIndex {
        val absent = AbsencePresentation.markedOccurrences(database, resolver.timetable.id)
        if (database == null || database.tasks.isEmpty() && database.exams.isEmpty() && absent.isEmpty()) return LessonWorkIndex.empty
        val lessons = (week(selection.weekStart) + selection.selectedDate).distinct().flatMap { day(it).entries }
        return LessonWorkIndex.make(lessons, database.tasks, database.exams, absent)
    }

    private fun week(start: LocalDate): List<LocalDate> = (0 until 7).map(start::adding)
}
