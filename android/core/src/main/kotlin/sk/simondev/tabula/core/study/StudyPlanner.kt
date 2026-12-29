package sk.simondev.tabula.core.study

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.trimBlank

/** What the student chose in "Plan Revision". */
data class StudyPlanOptions(
    val sessionCount: Int = defaultSessionCount,
    val minutes: Int = 45,
    val usesFreePeriods: Boolean = true,
    val usesAfterSchool: Boolean = true,
    val usesDaysOff: Boolean = false,
    val latestEnd: LocalTime = defaultLatestEnd,
) {
    companion object {
        val sessionCounts = 1..20
        val minuteChoices = listOf(25, 45, 60, 90)
        const val defaultSessionCount = 5
        val defaultLatestEnd: LocalTime = LocalTime.of(20, 0)!!
    }
}

/** One planned session. */
data class StudySession(
    val date: LocalDate,
    val start: LocalTime,
    val end: LocalTime,
    /** Null = the whole exam. */
    val topic: String? = null,
) {
    /**
     * The ID of the session of [examID] planned for this slot, derived from exam, date and start (like `Absence.id`), so the same plan made on
     * two devices is one set of tasks. [attempt] > 0: the slot's own ID belongs to a finished session that was moved away. Frozen (shared with
     * iOS): changing it would duplicate sessions.
     */
    fun taskID(examID: EntityID<Exam>, attempt: Int = 0): EntityID<TaskItem> {
        val name = "tabula.study.v1|${examID.uuidString}|${date.isoString}|${start.isoString}"
        return EntityID(DerivedUUID.make(if (attempt == 0) name else "$name|$attempt"))
    }

    /**
     * The task that stores this session: due at the end, reminded at the start (a per-task override, so no homework or to-do rule applies).
     */
    fun task(id: EntityID<TaskItem>, meta: EntityMeta, exam: Exam): TaskItem {
        val minutes = start.minutes(to = end)
        return TaskItem(
            id, meta, topic ?: exam.title, TaskKind.study, exam.subjectID, exam.timetableID, TaskDue.DateTime(date, end),
            reminderOverride = studySessionReminder(minutes),
            examID = exam.id, durationMinutes = minutes,
        )
    }
}

/** The reminder of a revision session (Swift `ReminderOverride.studySession`): at its start (it is due at its end). */
fun studySessionReminder(minutes: Int) = ReminderOverride(
    offsets = listOf(ReminderOffset.MinutesBefore(minutes)), tier = DeliveryTier.standard, followUp = FollowUpOverride.None,
)

/** The result of planning. */
data class StudyPlan(
    /** Ascending by date and time. */
    val sessions: List<StudySession>,
    /** Requested sessions that found no place. */
    val unplacedCount: Int,
    /** How many sessions the options leave room for (at most two a day). */
    val capacity: Int,
)

/** Minutes of the day, `start until end`. */
data class MinuteSpan(val start: Int, val end: Int)

/** One day before the exam, reduced to what planning needs. */
data class StudyDay(
    val date: LocalDate,
    /** Merged lessons of every live timetable, ascending; cancelled ones left out. */
    val lessons: List<MinuteSpan>,
    /** Other exams and sessions that stay, ascending by start. */
    val busy: List<MinuteSpan> = emptyList(),
)

/** Splits revision into sessions placed in free time. Pure and deterministic. */
object StudyPlanner {
    // shortcut: only the last year before an exam is planned; raise it if somebody plans further ahead.
    private const val maxDays = 366
    /** Assumed length of an exam without an end. */
    private const val examMinutes = 60

    /**
     * The days from today to the day before [exam] (empty when it is today or over). Resolve once, then call [plan] for every change of the
     * options.
     */
    fun days(exam: Exam, database: TabulaDatabase, resolvers: List<ScheduleResolver>, today: LocalDate): List<StudyDay> {
        val busy = HashMap<LocalDate, MutableList<MinuteSpan>>()
        for (other in database.exams) {
            val start = other.start?.minuteOfDay
            if (other.isDeleted || other.id == exam.id || start == null) continue
            val end = other.end?.minuteOfDay ?: 0
            busy.getOrPut(other.date, ::ArrayList) += MinuteSpan(start, if (end > start) end else start + examMinutes)
        }
        for (task in database.tasks) {
            if (task.isDeleted || (task.examID == exam.id && !task.isCompleted)) continue
            val start = task.studyStart ?: continue
            val due = task.due as? TaskDue.DateTime ?: continue
            busy.getOrPut(due.date, ::ArrayList) += MinuteSpan(start.minuteOfDay, due.time.minuteOfDay)
        }
        return (minOf(today.days(to = exam.date), maxDays) downTo 1).map { back ->
            val date = exam.date.adding(days = -back)
            val lessons = resolvers.flatMap { it.day(date).entries }
                .filter { it.status != ResolvedLesson.Status.cancelled && it.endTime > it.startTime }
                .map { MinuteSpan(it.startTime.minuteOfDay, it.endTime.minuteOfDay) }
            StudyDay(date, merged(lessons), busy[date].orEmpty().sortedWith(order))
        }
    }

    /** Places `options.sessionCount` sessions and deals [topics] to them in order, round robin. */
    fun plan(topics: List<String>, options: StudyPlanOptions, days: List<StudyDay>, now: LocalDateTime): StudyPlan {
        val minutes = options.minutes.coerceIn(TaskItem.studyDurations)
        val available = days.map { it.date to starts(it, options, minutes, now) }.filter { it.second.isNotEmpty() }
        val wanted = options.sessionCount.coerceIn(0, StudyPlanOptions.sessionCounts.last)
        val firsts = minOf(wanted, available.size)
        // A second session a day only when every available day has one.
        val roomy = available.filter { it.second.size > 1 }
        val placed = spread(firsts, available).map { it.first to it.second[0] } +
            spread(minOf(wanted - firsts, roomy.size), roomy).map { it.first to it.second[1] }

        val named = topics.map { it.trimBlank() }.filter { it.isNotEmpty() }
        val sessions = placed.sortedWith(compareBy({ it.first }, { it.second })).mapIndexedNotNull { index, (date, minute) ->
            val start = LocalTime.of(minute)
            val end = start?.adding(minutes)
            if (start == null || end == null) null else StudySession(date, start, end, if (named.isEmpty()) null else named[index % named.size])
        }
        return StudyPlan(sessions, wanted - sessions.size, available.size + roomy.size)
    }

    /** One session per topic, else five, never more than fit (at least 1). */
    fun defaultSessionCount(topics: List<String>, capacity: Int): Int {
        val named = topics.count { it.trimBlank().isNotEmpty() }
        return maxOf(1, minOf(if (named == 0) StudyPlanOptions.defaultSessionCount else named, capacity, StudyPlanOptions.sessionCounts.last))
    }

    // Internals

    private val order = compareBy(MinuteSpan::start, MinuteSpan::end)

    /** [count] of [items], evenly spaced, the last one always included. */
    private fun <T> spread(count: Int, items: List<T>): List<T> = (0 until count).map { items[(it + 1) * items.size / count - 1] }

    /** The starts of at most two sessions on [day], preferred first: free periods, then after school; or a day off. */
    private fun starts(day: StudyDay, options: StudyPlanOptions, minutes: Int, now: LocalDateTime): List<Int> {
        if (day.date < now.date) return emptyList()
        // Today: from now, rounded up to five minutes.
        val earliest = if (day.date == now.date) (now.time.minuteOfDay + 4) / 5 * 5 else 0
        val latest = options.latestEnd.minuteOfDay
        val windows = ArrayList<MinuteSpan>()
        val last = day.lessons.lastOrNull()
        if (last != null) {
            if (options.usesFreePeriods) windows += day.lessons.zipWithNext { a, b -> MinuteSpan(a.end, b.start) }
            if (options.usesAfterSchool) windows += MinuteSpan(maxOf(last.end + 60, 15 * 60), latest)
        } else if (options.usesDaysOff) {
            windows += MinuteSpan(10 * 60, latest)
        }
        return windows.mapNotNull { window ->
            var start = maxOf(window.start, earliest)
            for (item in day.busy) if (item.start < start + minutes && item.end > start) start = item.end
            start.takeIf { it + minutes <= minOf(window.end, latest) }
        }.take(2)
    }

    private fun merged(spans: List<MinuteSpan>): List<MinuteSpan> {
        val result = ArrayList<MinuteSpan>()
        for (span in spans.sortedWith(order)) {
            val last = result.lastOrNull()
            if (last != null && span.start <= last.end) result[result.lastIndex] = last.copy(end = maxOf(last.end, span.end)) else result += span
        }
        return result
    }
}
