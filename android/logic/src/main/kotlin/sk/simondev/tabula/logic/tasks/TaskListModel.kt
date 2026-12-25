package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.compareScalars
import java.time.Instant
import java.util.Locale

// The Tasks tab's list logic: one grouped list. `TaskSection` (Overdue, Today, Tomorrow, This week, Later, No date) groups the open tasks;
// completed tasks sit behind a button. `TaskSegment` is the "where to look" vocabulary of the routes (it maps to a scroll anchor).
//
// Classification (all in the user's wall clock, `now` = `CalendarContext.local(…)`):
//   - completed (`completedAt` set)                         → Completed
//   - open, due date before today                           → Overdue
//   - open, due today with a time that has already passed   → Overdue (a date-only task is due all day)
//   - open, due today                                       → Today
//   - open, due later, undated, or an unknown due kind      → Upcoming (undated tasks sort last)
// Tombstoned tasks never appear. Segments are disjoint, so the counts add up.

/** The segments of the Tasks tab, in display order. */
enum class TaskSegment { today, upcoming, overdue, completed }

/**
 * The sections of the grouped Tasks list, in display order. Undated tasks get their own "No date" section, last: they are neither late nor
 * planned, and a "Later" section full of undated items would hide the dated ones.
 */
enum class TaskSection {
    overdue, today, tomorrow, thisWeek, later, noDate;

    /** Catalog key of the section header. */
    val titleKey: String get() = "tasks.section.$name"
}

/** One non-empty section with its tasks (sorted). */
data class TaskSectionGroup(val section: TaskSection, val tasks: List<TaskItem>)

/** A place in the grouped list a route or an in-app link can scroll to. */
sealed interface TaskListAnchor {
    data class Section(val section: TaskSection) : TaskListAnchor
    /** The "Show N completed tasks" button; also opens the completed tasks. */
    data object Completed : TaskListAnchor
}

/** How a segment is sorted. */
enum class TaskSort {
    /** Due date/time ascending, undated last; ties by priority (highest first), title, id. */
    due,
    /** Priority (highest first); ties by due date/time (undated last), title, id. */
    priority;

    /** Catalog key of the menu entry. */
    val titleKey: String get() = "tasks.sort.$name"
}

/** Number of tasks per segment (after the subject filter). */
data class TaskSegmentCounts(val today: Int = 0, val upcoming: Int = 0, val overdue: Int = 0, val completed: Int = 0) {
    operator fun get(segment: TaskSegment): Int = when (segment) {
        TaskSegment.today -> today
        TaskSegment.upcoming -> upcoming
        TaskSegment.overdue -> overdue
        TaskSegment.completed -> completed
    }

    /** Open tasks (everything but Completed). */
    val open: Int get() = today + upcoming + overdue
    /** All shown tasks. */
    val total: Int get() = open + completed
}

/** Classification, filtering and sorting. */
object TaskListModel {
    /** The segment of [task] at [now]; null for tombstoned tasks. */
    fun segment(task: TaskItem, now: LocalDateTime): TaskSegment? {
        if (task.isDeleted) return null
        if (task.isCompleted) return TaskSegment.completed
        val date = task.due?.date ?: return TaskSegment.upcoming
        val time = task.due?.time
        return when {
            date < now.date -> TaskSegment.overdue
            date > now.date -> TaskSegment.upcoming
            time != null && time < now.time -> TaskSegment.overdue
            else -> TaskSegment.today
        }
    }

    /** The last day of the calendar week that contains [today] (honours the first weekday). */
    fun lastDayOfWeek(today: LocalDate, context: CalendarContext): LocalDate = context.startOfWeek(today).adding(days = 6)

    /**
     * The grouped-list section of an OPEN task; null for completed and deleted tasks. Overdue = before today, or today with a time that has
     * passed ([segment]); "This week" = after tomorrow until [lastDayOfWeek]; later weeks are "Later"; undated and unknown due kinds are
     * "No date". Dates are calendar days, so DST changes cannot move a task between sections.
     */
    fun section(task: TaskItem, now: LocalDateTime, lastDayOfWeek: LocalDate): TaskSection? = when (segment(task, now)) {
        null, TaskSegment.completed -> null
        TaskSegment.overdue -> TaskSection.overdue
        TaskSegment.today -> TaskSection.today
        TaskSegment.upcoming -> {
            val date = task.due?.date
            when {
                date == null -> TaskSection.noDate
                now.date.days(to = date) == 1 -> TaskSection.tomorrow
                date <= lastDayOfWeek -> TaskSection.thisWeek
                else -> TaskSection.later
            }
        }
    }

    /** The non-empty sections of the open tasks in display order, each sorted by [sort]. Filters: one subject, one kind. */
    fun sections(
        tasks: List<TaskItem>, now: LocalDateTime, lastDayOfWeek: LocalDate, subjectFilter: EntityID<Subject>? = null,
        kindFilter: TaskKind? = null, sort: TaskSort = TaskSort.due,
    ): List<TaskSectionGroup> {
        val bySection = tasks.filter { matches(it, subjectFilter, kindFilter) }.groupBy { section(it, now, lastDayOfWeek) }
        return TaskSection.entries.mapNotNull { section -> bySection[section]?.let { TaskSectionGroup(section, it.sortedWith(order(sort))) } }
    }

    /** The completed tasks (same filters), newest completed first. */
    fun completedTasks(
        tasks: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null, kindFilter: TaskKind? = null,
    ): List<TaskItem> = tasks(TaskSegment.completed, tasks.filter { matches(it, null, kindFilter) }, now, subjectFilter)

    /**
     * Where [segment] points in the grouped list: Overdue and Today to their sections (null when empty), Upcoming to the first non-empty
     * section after today, Completed to the completed button. Null = stay at the top.
     */
    fun anchor(segment: TaskSegment, groups: List<TaskSectionGroup>): TaskListAnchor? {
        val candidates = when (segment) {
            TaskSegment.completed -> return TaskListAnchor.Completed
            TaskSegment.overdue -> listOf(TaskSection.overdue)
            TaskSegment.today -> listOf(TaskSection.today)
            TaskSegment.upcoming -> listOf(TaskSection.tomorrow, TaskSection.thisWeek, TaskSection.later, TaskSection.noDate)
        }
        return candidates.firstOrNull { section -> groups.any { it.section == section } }?.let { TaskListAnchor.Section(it) }
    }

    /** Counts per segment. [subjectFilter] limits to one subject (null = all). */
    fun counts(tasks: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null): TaskSegmentCounts {
        val counts = tasks.filter { matches(it, subjectFilter, null) }.groupingBy { segment(it, now) }.eachCount()
        fun count(segment: TaskSegment) = counts[segment] ?: 0
        return TaskSegmentCounts(count(TaskSegment.today), count(TaskSegment.upcoming), count(TaskSegment.overdue), count(TaskSegment.completed))
    }

    /** The tasks of [segment], sorted. Completed tasks are always newest-completed first ([sort] does not apply). */
    fun tasks(
        segment: TaskSegment, from: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null, sort: TaskSort = TaskSort.due,
    ): List<TaskItem> {
        val newestFirst = compareByDescending<TaskItem> { it.completedAt ?: Instant.MIN }.then(byTitle)
        return from.filter { matches(it, subjectFilter, null) && segment(it, now) == segment }
            .sortedWith(if (segment == TaskSegment.completed) newestFirst else order(sort))
    }

    /**
     * The subjects (live, referenced by at least one live task) a filter menu should offer: grouped by timetable in [timetableOrder] (the
     * timetables list order), each timetable's subjects in display order ([SubjectOrder]).
     */
    fun filterSubjects(
        tasks: List<TaskItem>, subjects: List<Subject>, timetableOrder: List<EntityID<Timetable>>, locale: Locale,
    ): List<Subject> {
        val used = tasks.filter { !it.isDeleted }.mapNotNullTo(HashSet()) { it.subjectID }
        return SubjectOrder.sorted(subjects.filter { !it.isDeleted && it.id in used }, timetableOrder, locale)
    }

    private fun matches(task: TaskItem, subject: EntityID<Subject>?, kind: TaskKind?): Boolean =
        (subject == null || task.subjectID == subject) && (kind == null || task.kind == kind)

    /** Sort key of the due date: undated (or unknown due) tasks sort after every dated task. */
    private fun dueKey(task: TaskItem): Long {
        val date = task.due?.date ?: return Long.MAX_VALUE
        return date.daysSinceEpoch * 1_440L + (task.due?.time?.minuteOfDay ?: 1_439)
    }

    private val byTitle = Comparator<TaskItem> { a, b -> compareScalars(a.title, b.title) }.thenBy { it.id }
    private val byDue = compareBy(::dueKey)
    private val byPriority = compareByDescending<TaskItem> { it.priority }

    private fun order(sort: TaskSort): Comparator<TaskItem> = when (sort) {
        TaskSort.due -> byDue.then(byPriority).then(byTitle)
        TaskSort.priority -> byPriority.then(byDue).then(byTitle)
    }
}
