package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.TabulaJSON

class ReminderGoldenTests {
    @Test fun fourteenDayPlansEqualSwift() {
        for (name in Golden.scenarios) {
            val db = Golden.database(name)
            val (_, zone, millis, _, firstWeekday) = Golden.sections("$name.results.json").getValue("scenario")[0].split("|")
            val context = CalendarContext(db.settings, timeZone(zone)!!, Weekday.of(firstWeekday.toInt())!!)
            val now = Instant.ofEpochMilli(millis.toLong())
            // As TimetableUI's ReminderInputBuilder: today through the horizon, plus the first school day after it.
            val local = context.local(now)
            val end = context.date(local.date.adding(14), local.time)
            val resolvers = ScheduleResolver.all(db, context)
            val lessons = resolvers.flatMap { it.occurrences(DateInterval(context.startOfDay(local.date), end)) } +
                resolvers.flatMap { it.nextSchoolDay(context.localDate(end), horizonDays = 7)?.entries.orEmpty() }
            val plan = ReminderPlanner.plan(PlannerInput(
                now, context, db.settings, db.reminderRules, db.tasks, db.exams, lessons, PackTonightDay.days(lessons),
            ))
            val golden = Golden.file("$name.plan.json")
            assertEquals(String(golden), TabulaJSON.encodeToString(plan), name)
            assertEquals(plan, TabulaJSON.decode(ReminderPlan, golden), name)
        }
    }
}
