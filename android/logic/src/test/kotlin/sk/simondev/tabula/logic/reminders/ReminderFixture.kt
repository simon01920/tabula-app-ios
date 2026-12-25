package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.ReminderPlan
import sk.simondev.tabula.core.reminders.ReminderPlanner
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.formatting.CatalogFormat
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import java.time.Instant
import java.util.UUID

/** The reminder adapter's test world (Swift `Fixture` of ReminderAdapterTests). */
object ReminderFixture {
    val context = CalendarContext(SampleScenarios.timeZone, Weekday.monday)
    val london = CalendarContext(zone("Europe/London"), Weekday.monday)
    val now: Instant = SampleScenarios.referenceNow // Tue 2026-10-13 10:20 Bratislava
    val today = SampleScenarios.today
    val meta = EntityMeta.created(at = HLCTimestamp.zero)
    fun uuid(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))
    fun <E> id(n: Int): EntityID<E> = EntityID(uuid(n))

    val homework = TaskItem(id(1), meta, "Essay", TaskKind.homework, due = TaskDue.DateTime(today.adding(days = 3), time("08:00")))
    val weekly = TaskItem(
        id(2), meta, "Vocabulary", TaskKind.homework, due = TaskDue.Date(today.adding(days = 2)), repeatRule = RepeatRule(RepeatFrequency.weekly),
    )
    val exam = Exam(id(3), meta, title = "Maths test", date = today.adding(days = 5), start = time("08:00"), room = "204")
    val homeworkSource = ReminderSource.Task(homework.id)

    private val rules = listOf(
        ReminderRule(id(10), meta, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, time("19:00"))), tier = DeliveryTier.standard),
        ReminderRule(
            id(11), meta, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, time("18:00")), ReminderOffset.MinutesBefore(30)),
            tier = DeliveryTier.timeSensitive,
        ),
        ReminderRule(
            id(12), meta, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(0, time("06:30"))), tier = DeliveryTier.alarm, origin = RuleOrigin.user,
        ),
    )

    fun database(alarmsOn: Boolean = true, tasks: List<TaskItem> = listOf(homework, weekly), exams: List<Exam> = listOf(exam)): TabulaDatabase {
        val base = SampleScenarios.make(SeedKind.secondary).database!!
        val settings = base.settings.copy(alarmPolicy = base.settings.alarmPolicy.copy(isEnabled = alarmsOn))
        return base.copy(reminderRules = rules, tasks = tasks, exams = exams, settings = settings)
    }

    private val strings = mapOf(
        "reminder.task.title" to "%@", "reminder.exam.title" to "Exam: %@", "reminder.room" to "Room %@",
        "reminder.task.dueInDaysAt" to "In %lld days, on %@ at %@", "alarm.snoozed.title" to "Snoozed: %@",
        "reminder.action.markDone" to "Mark done",
    )
    val renderer = LocalizedTextRenderer(
        sk.simondev.tabula.logic.formatting.TimetableFormatter(java.util.Locale.US, HourCycle.h24, SampleScenarios.timeZone, sk.simondev.tabula.logic.formatting.IcuTextFormats), CatalogLookup { key, arguments -> CatalogFormat.substitute(strings[key] ?: key, arguments) },
    )

    fun input(
        database: TabulaDatabase = database(), context: CalendarContext = this.context, now: Instant = this.now, entitled: Boolean = true,
    ) = ReminderRunInput(database, ScheduleResolver.all(database, context), context, renderer, now, loudAlarmsEntitled = entitled)

    /** What the planner makes of [database]. */
    fun plan(): ReminderPlan =
        ReminderPlanner.plan(ReminderInputBuilder.input(database(), context, now, ReminderPlanningOptions(canScheduleAlarms = true)))

    fun engine(
        center: NotificationCenterClient = InMemoryNotificationCenterClient(), alarms: AlarmClient = InMemoryAlarmClient(),
        store: ReminderStateStore = InMemoryReminderStateStore(),
    ) = ReminderEngine(center, alarms, store)
}
