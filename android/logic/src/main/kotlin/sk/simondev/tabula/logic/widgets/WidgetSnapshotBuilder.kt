package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.TimeZoneMode
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.prefixCharacters
import sk.simondev.tabula.logic.components.VisibleLessonFields
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.exams.ExamFacts
import sk.simondev.tabula.logic.state.ActiveTimetable
import sk.simondev.tabula.logic.tasks.TaskListModel
import sk.simondev.tabula.logic.tasks.TaskSegment
import sk.simondev.tabula.logic.thenByText
import java.time.Instant
import java.util.Locale

/**
 * Builds the [WidgetSnapshot] from the app's database.
 *
 * Rules (same sources of truth as the Today tab, so widget and app never disagree):
 * - Days: today through the next school day after tomorrow, every day in between included; without a school day in the next 31 days: today + 7
 *   days. A break wins over a cancelled day, which wins over a free day. Cancelled lessons are kept and flagged.
 * - Tasks: the Tasks tab's Today + Upcoming segments due within 7 days, by due date; overdue = the Tasks tab's overdue count.
 * - Next exam: the Exams tab's featured exam.
 * - User text is shortened to [maxTextLength] characters.
 * - Timetable sections: with ≥ 2 live timetables, one section each; the other timetables' days only while the whole snapshot fits
 *   [maxEncodedBytes].
 */
object WidgetSnapshotBuilder {
    /** Tasks due within this many days (today included as day 0). */
    const val taskHorizonDays = 7
    const val maxTasks = 20
    /** At most this many overdue tasks are listed (the count is always complete). */
    const val maxOverdueTasks = 8
    /** User text longer than this is cut (characters). */
    const val maxTextLength = 60
    const val maxExams = 4
    /** The encoded snapshot is trimmed until it is at most this many bytes: it also goes to the watch. */
    const val maxEncodedBytes = 19_000
    /** Days covered after today when no school day follows tomorrow within the horizon. */
    const val fallbackCoveredDays = 7
    /** Horizon of the next-school-day and following-lesson searches. */
    const val searchHorizonDays = 31

    /**
     * The snapshot at [now]. No [database] (first launch, onboarding) → a snapshot without timetable. [languageCode] is the app's UI language.
     * [resolvers]: resolvers the caller already built from [database] in [context]; one built for another timetable value or context is ignored
     * and built again.
     */
    fun make(
        database: TabulaDatabase?, now: Instant, context: CalendarContext, tier: Tier, locale: Locale, languageCode: String?,
        resolvers: List<ScheduleResolver> = emptyList(),
    ): WidgetSnapshot {
        val untrimmed = untrimmed(database, now, context, tier, locale, languageCode, resolvers)
        if (database == null) return untrimmed
        return addingTimetableSections(enforcingBudget(untrimmed), database, context.localDate(now), context, resolvers)
    }

    /** Everything before the size budget: the active timetable's days, the tasks, overdue items and exams. */
    internal fun untrimmed(
        database: TabulaDatabase?, now: Instant, context: CalendarContext, tier: Tier, locale: Locale, languageCode: String?,
        resolvers: List<ScheduleResolver>,
    ): WidgetSnapshot {
        val settings = database?.settings ?: AppSettings.untouchedDefaults
        val base = WidgetSnapshot(
            generatedAt = now, timeZoneID = context.timeZone.id, followsDeviceTimeZone = settings.timeZoneMode == TimeZoneMode.FollowDevice,
            localeID = locale.toLanguageTag(), languageCode = languageCode, hourCycle = settings.hourCycle, tier = tier,
        )
        if (database == null) return base
        val local = context.local(now)
        val today = local.date
        val covered = ActiveTimetable.resolve(database)?.let { coverage(it, database, today, context, resolvers) }

        val liveTasks = database.tasks.filter { !it.isDeleted }
        val counts = TaskListModel.counts(liveTasks, local)
        val subjects = database.subjects.filter { !it.isDeleted }.associate { it.id to shortened(SubjectSummary(it)) }
        fun due(segment: TaskSegment) = TaskListModel.tasks(segment, liveTasks, local).mapNotNull { task ->
            task.due?.date?.let { WidgetSnapshot.DueTask(task.id.uuid, shortened(task.title), subjects[task.subjectID], it, task.due?.time, task.studyStart, task.priority) }
        }
        val horizon = today.adding(days = taskHorizonDays)
        // Overdue tasks: those due today (time passed) first, then the oldest; listed oldest first.
        val (overdueToday, overdueOlder) = due(TaskSegment.overdue).partition { it.dueDate == today }
        val overdue = (overdueToday + overdueOlder).take(maxOverdueTasks).sortedWith(compareBy({ it.dueDate }, { it.dueTime ?: LocalTime.midnight }))

        // Not completed, and not ended yet (no end: the whole exam day), soonest first.
        val exams = database.exams.filter { !it.isDeleted && !it.isCompleted && it.date >= today && !hasEnded(it, now, today, context) }
            .sortedWith(compareBy<Exam>({ it.date }, { it.start ?: LocalTime.midnight }).thenByText { it.title }).take(maxExams)
            .map { exam ->
                val room = ExamFacts.of(exam, ExamFacts.visibility(exam, database)).room
                WidgetSnapshot.UpcomingExam(
                    exam.id.uuid, shortened(exam.title), subjects[exam.subjectID], exam.date, exam.start, exam.end, room?.let(::shortened),
                )
            }
        return base.copy(
            hasTimetable = covered != null, days = covered?.first.orEmpty(), followingLesson = covered?.second,
            tasks = (due(TaskSegment.today) + due(TaskSegment.upcoming)).filter { it.dueDate <= horizon }.take(maxTasks),
            overdueTaskCount = counts.overdue, openTaskCount = counts.open, overdueItems = overdue.ifEmpty { null },
            nextExam = exams.firstOrNull(), exams = exams.ifEmpty { null },
        )
    }

    private fun hasEnded(exam: Exam, now: Instant, today: LocalDate, context: CalendarContext): Boolean {
        val end = exam.end
        return exam.date == today && end != null && end > (exam.start ?: LocalTime.midnight) && context.date(exam.date, end) <= now
    }

    /**
     * The days of [timetable] from [today] through the next school day after tomorrow, and the first lesson after them; null when the timetable
     * cannot be resolved.
     */
    private fun coverage(
        timetable: Timetable, database: TabulaDatabase, today: LocalDate, context: CalendarContext, resolvers: List<ScheduleResolver>,
    ): Pair<List<WidgetSnapshot.Day>, WidgetSnapshot.Lesson?>? {
        val resolver = resolvers.firstOrNull { it.timetable == timetable && it.context == context }
            ?: ScheduleResolver.of(database, timetable.id, context) ?: return null
        val last = resolver.nextSchoolDay(after = today.adding(days = 1), horizonDays = searchHorizonDays)?.date
            ?: today.adding(days = fallbackCoveredDays)
        val days = generateSequence(today) { it.adding(days = 1) }.takeWhile { it <= last }
            .map { day(it, resolver, database, timetable.fieldVisibility) }.toList()
        // One second before the day after `last` starts: `nowAndNext` then looks at `last` (nothing starts later that day) and beyond.
        val probe = context.startOfDay(last.adding(days = 1)).minusSeconds(1)
        val following = resolver.nowAndNext(probe, horizonDays = searchHorizonDays).next?.let { lesson(it, emptyList(), timetable.fieldVisibility) }
        return days to following
    }

    /**
     * Trims the lowest-priority lists until the encoded snapshot fits [limit]: tasks beyond the first 8, overdue beyond 3, exams beyond 2, tasks
     * beyond 4, exams beyond 1, overdue beyond 1; then covered days from the far end, never today; then, for pathological input only, the lists
     * and today's last lessons.
     */
    internal fun enforcingBudget(snapshot: WidgetSnapshot, limit: Int = maxEncodedBytes): WidgetSnapshot {
        fun fits(candidate: WidgetSnapshot) = WidgetSnapshotStore.encode(candidate).size <= limit
        var result = snapshot
        val steps = listOf<(WidgetSnapshot) -> WidgetSnapshot>(
            { it.copy(tasks = it.tasks.take(8)) }, { it.copy(overdueItems = it.overdueItems?.take(3)) }, { it.copy(exams = it.exams?.take(2)) },
            { it.copy(tasks = it.tasks.take(4)) }, { it.copy(exams = it.exams?.take(1)) }, { it.copy(overdueItems = it.overdueItems?.take(1)) },
        )
        for (step in steps) {
            if (fits(result)) return result
            result = step(result)
        }
        // The first lesson that takes place on a dropped day IS the first lesson after the new last covered day, so "Next lesson" stays right;
        // days past the covered range show "Open Tabula", never invented data.
        while (!fits(result) && result.days.size > 1) {
            val first = result.days.last().lessons.firstOrNull { it.takesPlace }
            result = result.copy(days = result.days.dropLast(1), followingLesson = first ?: result.followingLesson)
        }
        if (fits(result)) return result
        result = result.copy(tasks = emptyList(), overdueItems = null, exams = result.nextExam?.let(::listOf))
        while (!fits(result) && result.days.firstOrNull()?.lessons?.isNotEmpty() == true) {
            result = result.copy(days = result.days.mapIndexed { index, day -> if (index == 0) day.copy(lessons = day.lessons.dropLast(1)) else day })
        }
        return if (fits(result)) result else result.copy(followingLesson = null, exams = null, nextExam = null)
    }

    /**
     * One section per live timetable, display order. Added AFTER the trim, so the active timetable, tasks and exams keep everything they had;
     * another timetable's days are kept only while the encoded snapshot stays within [maxEncodedBytes]. Nothing is added with a single timetable,
     * or when not even the names fit.
     */
    private fun addingTimetableSections(
        snapshot: WidgetSnapshot, database: TabulaDatabase, today: LocalDate, context: CalendarContext, resolvers: List<ScheduleResolver>,
    ): WidgetSnapshot {
        fun fits(candidate: WidgetSnapshot) = WidgetSnapshotStore.encode(candidate).size <= maxEncodedBytes
        val active = ActiveTimetable.resolve(database)
        val ordered = ActiveTimetable.ordered(database)
        val sections = ordered.map { TimetableSection(it.id.uuid, shortened(it.name), isActive = it.id == active?.id) }
        val named = snapshot.copy(timetables = sections)
        if (ordered.size < 2 || !fits(named)) return snapshot
        return ordered.withIndex().filter { it.value.id != active?.id }.fold(named) { current, (index, timetable) ->
            val covered = coverage(timetable, database, today, context, resolvers) ?: return@fold current
            val candidate = current.copy(timetables = current.timetables!!.mapIndexed { position, section ->
                if (position == index) section.copy(days = covered.first, followingLesson = covered.second) else section
            })
            if (fits(candidate)) candidate else current
        }
    }

    private fun day(date: LocalDate, resolver: ScheduleResolver, database: TabulaDatabase, visibility: FieldVisibility): WidgetSnapshot.Day {
        val resolution = resolver.resolution(date)
        val schedule = resolution.schedule
        val (kind, note) = when {
            schedule.activeBreakID != null ->
                WidgetSnapshot.Day.Kind.holiday to database.breaks.firstOrNull { it.id == schedule.activeBreakID }?.name
            schedule.cancellingOverrideID != null -> {
                val change = database.overrides.firstOrNull { it.id == schedule.cancellingOverrideID }?.change
                WidgetSnapshot.Day.Kind.cancelled to (change as? OverrideChange.CancelDay)?.note
            }
            else -> (if (schedule.isSchoolDay) WidgetSnapshot.Day.Kind.school else WidgetSnapshot.Day.Kind.free) to null
        }
        return WidgetSnapshot.Day(
            date, kind, EditorText.trimmedOrNil(note)?.let(::shortened),
            schedule.entries.map { lesson(it, resolution.reasons(it.id), visibility) },
        )
    }

    private fun lesson(lesson: ResolvedLesson, reasons: List<ModificationReason>, visibility: FieldVisibility) = WidgetSnapshot.Lesson(
        lesson.id.rawValue, shortened(lesson.subject), lesson.date, lesson.startTime, lesson.endTime,
        VisibleLessonFields.of(lesson, visibility).room?.let(::shortened), lesson.status, reasons.ifEmpty { null },
    )

    /** [text] cut to [maxTextLength] user-perceived characters. */
    private fun shortened(text: String): String = if (text.characterCount > maxTextLength) text.prefixCharacters(maxTextLength) else text

    private fun shortened(subject: SubjectSummary) =
        subject.copy(name = shortened(subject.name), shortName = subject.shortName?.let(::shortened))
}
