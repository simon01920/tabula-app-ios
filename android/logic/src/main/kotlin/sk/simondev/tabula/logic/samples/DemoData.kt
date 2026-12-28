package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.state.ActiveTimetable
import java.time.Instant
import java.time.ZoneId

/**
 * Demo data for the Developer screen: a seed scenario moved to the current week, so its "today", overdue task and upcoming exams read
 * naturally on a real device. Applied with `DatabaseMutation.restore(…, replace)`, which re-stamps everything with the device's own clock.
 * The shift is a whole number of weeks, so weekdays stay on their days.
 */
object DemoData {
    /**
     * The scenario's database moved to the week of [today], with onboarding finished at [now] and its first timetable active. Null for
     * kinds without a database (`empty`).
     */
    fun database(kind: SeedKind, today: LocalDate, now: Instant): TabulaDatabase? {
        val scenario = SampleScenarios.make(kind)
        val shifted = shifted(scenario.database ?: return null, 7 * weeks(scenario.today, today), scenario.timeZone)
        return shifted.copy(
            settings = shifted.settings.copy(onboardingCompletedAt = now, activeTimetableID = ActiveTimetable.resolve(shifted)?.id),
        )
    }

    /** Whole weeks from [reference] to the nearest same weekday around [today]. */
    internal fun weeks(reference: LocalDate, today: LocalDate): Int = Math.round(reference.days(to = today) / 7.0).toInt()

    /** Every stored date of [database] moved by [days] (wall-clock dates; instants keep their local time). */
    internal fun shifted(database: TabulaDatabase, days: Int, timeZone: ZoneId = SampleScenarios.timeZone): TabulaDatabase {
        if (days == 0) return database
        fun date(value: LocalDate) = value.adding(days = days)
        fun range(value: LocalDateRange) = LocalDateRange(date(value.start), date(value.end))
        fun instant(value: Instant?): Instant? = value?.atZone(timeZone)?.plusDays(days.toLong())?.toInstant()
        return database.copy(
            timetables = database.timetables.map { timetable ->
                val rotation = when (val rotation = timetable.rotation) {
                    is RotationScheme.WeekCycle -> when (val anchor = rotation.cycle.anchor) {
                        is WeekCycleAnchor.ReferenceWeek ->
                            RotationScheme.WeekCycle(rotation.cycle.copy(anchor = anchor.copy(date = date(anchor.date))))
                        else -> rotation
                    }
                    is RotationScheme.DayCycle -> RotationScheme.DayCycle(rotation.cycle.copy(anchorDate = date(rotation.cycle.anchorDate)))
                    RotationScheme.None -> rotation
                }
                timetable.copy(rotation = rotation)
            },
            lessons = database.lessons.map { lesson ->
                (lesson.validity as? LessonValidity.Range)?.let { lesson.copy(validity = LessonValidity.Range(range(it.range))) } ?: lesson
            },
            terms = database.terms.map { it.copy(range = range(it.range)) },
            breaks = database.breaks.map { it.copy(range = range(it.range)) },
            overrides = database.overrides.map { it.copy(date = date(it.date)) },
            tasks = database.tasks.map { task ->
                task.copy(
                    due = when (val due = task.due) {
                        is TaskDue.Date -> TaskDue.Date(date(due.date))
                        is TaskDue.DateTime -> TaskDue.DateTime(date(due.date), due.time)
                        else -> due
                    },
                    linkedLesson = task.linkedLesson?.let { it.copy(date = date(it.date)) },
                    repeatRule = task.repeatRule?.let { rule -> rule.copy(until = rule.until?.let(::date)) },
                    completedAt = instant(task.completedAt),
                    subtasks = task.subtasks.map { it.copy(completedAt = instant(it.completedAt)) },
                )
            },
            exams = database.exams.map { it.copy(date = date(it.date), completedAt = instant(it.completedAt)) },
            // A record's ID is derived from (lesson, date), so a moved record is rebuilt with its new ID.
            absences = database.absences.map { Absence(it.meta, it.timetableID, it.lessonID, date(it.date), it.subjectID, it.lessonType) },
            grades = database.grades.map { it.copy(date = date(it.date)) },
            settings = when (val period = database.settings.absencePeriod) {
                is AbsencePeriod.Range -> database.settings.copy(absencePeriod = AbsencePeriod.Range(range(period.range)))
                else -> database.settings
            },
        )
    }
}
