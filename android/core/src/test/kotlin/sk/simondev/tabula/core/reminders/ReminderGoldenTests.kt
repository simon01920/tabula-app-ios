package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.next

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
            val input = PlannerInput(
                now, context, db.settings, db.reminderRules, db.tasks, db.exams, lessons, PackTonightDay.days(lessons),
            )
            val ids = SequentialIDGenerator(0x6016)
            val quiet = input.copy(
                tasks = db.tasks + lessons.take(12).map {
                    TaskItem(
                        ids.next(), EntityMeta.untouchedSingleton, "Due in class", due = TaskDue.DateTime(it.date, it.endTime.adding(-10)!!),
                        reminderOverride = ReminderOverride(
                            offsets = listOf(ReminderOffset.MinutesBefore(15)), followUp = FollowUpOverride.Custom(FollowUp.AfterMinutes(5)),
                        ),
                    )
                },
                settings = db.settings.copy(quietDuringLessons = true, globalQuietHours = QuietHours(LocalTime.of(6, 30)!!, LocalTime.of(8, 10)!!)),
                rules = db.reminderRules.map { it.copy(offsets = it.offsets + ReminderOffset.MinutesBefore(100) + ReminderOffset.MinutesBefore(5)) },
            )
            for ((file, planned) in listOf("plan" to input, "plan-quiet" to quiet)) {
                val plan = ReminderPlanner.plan(planned)
                val golden = Golden.file("$name.$file.json")
                assertEquals(String(golden), TabulaJSON.encodeToString(plan), "$name $file")
                assertEquals(plan, TabulaJSON.decode(ReminderPlan, golden), "$name $file")
            }
        }
    }
}
