package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.DaySchedule
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter

/** One day of the week strip. */
data class WeekStripDay(
    val date: LocalDate,
    val isToday: Boolean,
    val isSelected: Boolean,
    /** Lessons can take place. */
    val isSchoolDay: Boolean,
    /** Lessons that take place (not cancelled). */
    val lessonCount: Int,
    /** Occurrences that differ from the regular timetable (modified, added or cancelled). */
    val changeCount: Int,
    /** The whole day is cancelled by a "cancel day" change. */
    val isDayCancelled: Boolean,
    /** A holiday/break covers the day. */
    val isInBreak: Boolean,
    /** The day's cycle position for day cycles ("Day 3"); null otherwise. */
    val cycleDay: CycleLabel?,
) {
    /** Show the change dot. */
    val hasChanges: Boolean get() = changeCount > 0 || isDayCancelled
}

/** The week strip above every timetable view: one entry per shown day with markers, plus the week's cycle label. */
data class WeekStripModel(
    val weekStart: LocalDate,
    val days: List<WeekStripDay>,
    /** The week's cycle label for week cycles ("Week A"); null otherwise. */
    val cycleWeek: CycleLabel?,
    val containsToday: Boolean,
) {
    companion object {
        /**
         * The strip for [selection] (shown days = the timetable's enabled days). [scheduleOf] may return already-resolved days, equal to
         * `resolver.day(date)`.
         */
        fun make(
            selection: TimetableSelection, today: LocalDate, resolver: ScheduleResolver,
            scheduleOf: (LocalDate) -> DaySchedule = { resolver.day(it) },
        ): WeekStripModel {
            val scheme = resolver.timetable.rotation
            val days = TimetableSelection.shownDays(selection.weekStart, resolver).map { date ->
                val schedule = scheduleOf(date)
                WeekStripDay(
                    date, isToday = date == today, isSelected = date == selection.selectedDate, isSchoolDay = schedule.isSchoolDay,
                    lessonCount = schedule.entries.count { it.status != ResolvedLesson.Status.cancelled },
                    changeCount = schedule.entries.count { it.status != ResolvedLesson.Status.scheduled },
                    isDayCancelled = schedule.cancellingOverrideID != null, isInBreak = schedule.activeBreakID != null,
                    cycleDay = if (scheme is RotationScheme.DayCycle) CycleLabel.of(schedule, scheme) else null,
                )
            }
            val cycleWeek = resolver.rotation.cycleWeek(on = selection.weekStart.adding(days = 3))
            return WeekStripModel(
                selection.weekStart, days, CycleLabel.week(cycleWeek, scheme, cycleWeek?.let(resolver.rotation::labelForCycleWeek)),
                containsToday = today in selection.weekStart..selection.weekStart.adding(days = 6),
            )
        }

        /** The TalkBack sentence of a day: "Tuesday, 13 October, today, 7 lessons, 2 changes" (only true facts). */
        fun accessibilityLabel(day: WeekStripDay, renderer: LocalizedTextRenderer): String = renderer.joined(
            listOfNotNull(
                renderer.formatter.date(day.date, TimetableFormatter.DateStyle.full),
                if (day.isToday) renderer.string("timetable.strip.today") else null,
                day.cycleDay?.text(renderer),
                when {
                    day.isInBreak -> renderer.string("timetable.strip.holiday")
                    day.isDayCancelled -> renderer.string("timetable.strip.dayCancelled")
                    day.lessonCount == 0 -> renderer.string("timetable.strip.noLessons")
                    else -> renderer.format("timetable.strip.lessons", day.lessonCount)
                },
                if (day.changeCount > 0) renderer.format("timetable.strip.changes", day.changeCount) else null,
            ),
        )
    }
}
