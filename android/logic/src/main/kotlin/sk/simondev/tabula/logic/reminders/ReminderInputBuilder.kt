package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.reminders.NotificationBudget
import sk.simondev.tabula.core.reminders.PackTonightDay
import sk.simondev.tabula.core.reminders.PlannerInput
import sk.simondev.tabula.core.reminders.ReminderID
import sk.simondev.tabula.core.schedule.ScheduleResolver
import java.time.Instant

/** Knobs of one planning run (defaults = the planner's defaults). */
data class ReminderPlanningOptions(
    val horizonDays: Int = 14,
    val budget: NotificationBudget = NotificationBudget.iOSDefault,
    val alarmSoftLimit: Int = 10,
    /** Decided by the caller: alarms authorised AND the `loudAlarms` entitlement. The planner itself enforces the settings policy. */
    val canScheduleAlarms: Boolean,
    /** `PlannerInput.deliveredEarly`. */
    val deliveredEarly: Set<ReminderID> = emptySet(),
)

/**
 * Builds the planner's [PlannerInput] from the app's database snapshot.
 * - Lessons: every live timetable's occurrences from the start of today to the horizon end (the planner ignores elapsed ones; today's earlier
 *   lessons still anchor date-only tasks linked to them).
 * - Pack tonight: the days of those lessons, plus each timetable's next school day after the horizon's last date, so the evening before the
 *   first school day past the horizon is covered too.
 */
object ReminderInputBuilder {
    /** Planner input for [database] at [now]. [resolvers] = `ScheduleResolver.all(database, context)` (the app keeps them). */
    fun input(
        database: TabulaDatabase, context: CalendarContext, now: Instant, options: ReminderPlanningOptions,
        resolvers: List<ScheduleResolver> = ScheduleResolver.all(database, context),
    ): PlannerInput {
        val days = maxOf(1, options.horizonDays)
        val local = context.local(now)
        val horizonEnd = context.date(local.date.adding(days = days), local.time)
        val start = context.startOfDay(local.date)
        val inWindow = if (start < horizonEnd) resolvers.flatMap { it.occurrences(DateInterval(start, horizonEnd)) } else emptyList()
        val lastDate = context.localDate(horizonEnd)
        val afterwards = resolvers.flatMap { it.nextSchoolDay(after = lastDate, horizonDays = 7)?.entries.orEmpty() }
        val lessons = (inWindow + afterwards).filter { it.status != ResolvedLesson.Status.cancelled }.distinctBy { it.id }
        return PlannerInput(
            now, context, database.settings, database.reminderRules, database.tasks, database.exams, lessons, PackTonightDay.days(from = lessons),
            options.budget, options.alarmSoftLimit, days, options.canScheduleAlarms,
            deliveredEarly = options.deliveredEarly,
        )
    }
}
