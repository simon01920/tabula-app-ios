package sk.simondev.tabula.core.reminders

import java.time.Instant
import sk.simondev.tabula.core.Fixture
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue

/** Builders for planner inputs. */
object PlannerFixture {
    val bratislava = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
    val newYork = CalendarContext(Fixture.zone("America/New_York"), Weekday.sunday)
    val utc = CalendarContext(Fixture.zone("UTC"), Weekday.monday)

    // Namespaces keep IDs of different entity kinds apart and readable in failures.
    const val ruleNS = 0x2C01L
    const val taskNS = 0x2C02L
    const val examNS = 0x2C03L
    const val subjectNS = 0x2C04L
    const val lessonNS = 0x2C05L
    const val timetableNS = 0x2C06L

    /** The [n]-th deterministic ID in namespace [ns]. */
    fun <Entity> id(n: Int, ns: Long): EntityID<Entity> = SequentialIDGenerator(ns, start = n.toLong()).next()

    fun ruleID(n: Int): EntityID<ReminderRule> = id(n, ruleNS)
    fun taskID(n: Int): EntityID<TaskItem> = id(n, taskNS)
    fun examID(n: Int): EntityID<Exam> = id(n, examNS)
    val timetableID: EntityID<Timetable> = id(1, timetableNS)

    fun t(string: String): LocalTime = Fixture.time(string)
    fun d(string: String): LocalDate = Fixture.date(string)

    fun settings(
        quiet: QuietHours? = null, timeSensitive: TimeSensitivePolicy = TimeSensitivePolicy(), alarms: AlarmPolicy = AlarmPolicy(),
    ) = AppSettings(meta = Fixture.meta(), globalQuietHours = quiet, timeSensitivePolicy = timeSensitive, alarmPolicy = alarms)

    /** Alarm policy with loud alarms switched on (user opt-in), preset alarms still off. */
    val alarmsOn = AlarmPolicy(isEnabled = true, allowsPresetRules = false)

    fun rule(
        n: Int, target: ReminderTarget, offsets: List<ReminderOffset>, tier: DeliveryTier = DeliveryTier.standard, followUp: FollowUp? = null,
        quiet: QuietHours? = null, origin: RuleOrigin = RuleOrigin.user, enabled: Boolean = true, deleted: Boolean = false,
    ) = ReminderRule(ruleID(n), Fixture.meta().copy(isDeleted = deleted), target, offsets, followUp, tier, quiet, enabled, origin)

    fun task(
        n: Int, due: TaskDue?, kind: TaskKind = TaskKind.homework, title: String? = null, completed: Boolean = false, deleted: Boolean = false,
        linked: LessonLink? = null, override: ReminderOverride? = null,
    ) = TaskItem(
        taskID(n), Fixture.meta().copy(isDeleted = deleted), title ?: "Task $n", kind, due = due, linkedLesson = linked,
        completedAt = if (completed) Fixture.now else null, reminderOverride = override,
    )

    fun exam(
        n: Int, date: String, start: String? = null, room: String? = null, title: String? = null, completed: Boolean = false,
        override: ReminderOverride? = null,
    ) = Exam(
        examID(n), Fixture.meta(), title = title ?: "Exam $n", date = d(date), start = start?.let(::t), room = room, reminderOverride = override,
        completedAt = if (completed) Fixture.now else null,
    )

    fun subject(n: Int, name: String) = SubjectSummary(id(n, subjectNS), name, color = ColorValue.black)

    /** A resolved occurrence of recurring lesson [n] on [date] (instants computed in [context]). */
    fun lesson(
        n: Int, date: String, start: String, end: String, subject: SubjectSummary, room: String? = null, bring: List<String> = emptyList(),
        status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled, context: CalendarContext = bratislava,
    ): ResolvedLesson {
        val lessonID: EntityID<Lesson> = id(n, lessonNS)
        return ResolvedLesson(
            OccurrenceID.lesson(lessonID, on = d(date)), ResolvedLesson.Source.Lesson(lessonID), timetableID, d(date), subject, t(start), t(end),
            context.date(d(date), t(start)), context.date(d(date), t(end)), room = room, bringList = bring, status = status,
        )
    }

    fun input(
        now: Instant = Fixture.now, context: CalendarContext = bratislava, settings: AppSettings = settings(), rules: List<ReminderRule>,
        tasks: List<TaskItem> = emptyList(), exams: List<Exam> = emptyList(), lessons: List<ResolvedLesson> = emptyList(),
        packTonight: List<PackTonightDay> = emptyList(), budget: NotificationBudget = NotificationBudget.iOSDefault, alarmSoftLimit: Int = 10,
        horizonDays: Int = 14, canScheduleAlarms: Boolean = true,
    ) = PlannerInput(
        now, context, settings, rules, tasks, exams, lessons, packTonight, budget, alarmSoftLimit, horizonDays, canScheduleAlarms,
    )

    /** Wall-clock [date] [time] in [context] as an instant. */
    fun at(date: String, time: String, context: CalendarContext = bratislava): Instant = context.date(d(date), t(time))
}

/** Notifications for one source. */
fun ReminderPlan.plannerNotifications(source: ReminderSource): List<PlannedNotification> = notifications.filter { it.source == source }

/** Every ID the plan schedules (notifications and alarms). */
val ReminderPlan.plannerScheduledIDs: List<ReminderID> get() = notifications.map { it.id } + alarms.map { it.id }

/** Every catalog key in the scheduled content (including nested texts). */
val ReminderPlan.plannerContentKeys: Set<String>
    get() {
        fun keys(text: LocalizedText): List<String> =
            listOf(text.key) + text.args.filterIsInstance<LocalizedArgument.Localized>().flatMap { keys(it.value) }
        return (notifications.map { it.content } + alarms.map { it.content })
            .flatMap { listOfNotNull(it.title, it.subtitle, it.body) }.flatMap(::keys).toSet()
    }
