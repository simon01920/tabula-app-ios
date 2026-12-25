package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.thenByText
import java.util.Locale

// The Tasks tab's list logic: ONE grouped list. `TaskSection` groups the open tasks; completed tasks sit behind a button. `TaskSegment`
// is the "where to look" vocabulary of the routes and in-app links (it maps to a scroll anchor).
//
// Classification (all in the user's wall clock):
//   - completed (`completedAt` set)                        -> Completed
//   - open, due date before today                          -> Overdue
//   - open, due today with a time that has already passed  -> Overdue (a date-only task is due all day)
//   - open, due today                                      -> Today
//   - open, due later, undated, or an unknown due kind     -> Upcoming (undated tasks sort last)
// Tombstoned tasks never appear. Segments are disjoint, so the counts add up.

enum class TaskSegment { today, upcoming, overdue, completed }

/** The sections of the grouped Tasks list, in display order. Undated tasks get their own section, last. */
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
    val total: Int get() = open + completed
}

/** Sort key of the due date: undated (or unknown due) tasks sort after every dated task, untimed ones at the end of their day. */
internal val TaskItem.dueKey: Long
    get() = due?.date?.let { it.daysSinceEpoch * 1_440L + (due?.time?.minuteOfDay ?: 1_439) } ?: Long.MAX_VALUE

/** Classification, filtering and sorting. */
object TaskListModel {
    /** The segment of [task] at [now]; null for tombstoned tasks. */
    fun segment(of: TaskItem, now: LocalDateTime): TaskSegment? {
        if (of.isDeleted) return null
        if (of.isCompleted) return TaskSegment.completed
        val date = of.due?.date ?: return TaskSegment.upcoming
        val time = of.due?.time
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
     * The grouped-list section of an OPEN task; null for completed and deleted tasks. "This week" = after tomorrow until [lastDayOfWeek];
     * later weeks are "Later"; undated and unknown due kinds are "No date".
     */
    fun section(of: TaskItem, now: LocalDateTime, lastDayOfWeek: LocalDate): TaskSection? = when (segment(of, now)) {
        null, TaskSegment.completed -> null
        TaskSegment.overdue -> TaskSection.overdue
        TaskSegment.today -> TaskSection.today
        TaskSegment.upcoming -> {
            val date = of.due?.date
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
        of: List<TaskItem>, now: LocalDateTime, lastDayOfWeek: LocalDate, subjectFilter: EntityID<Subject>? = null,
        kindFilter: TaskKind? = null, sort: TaskSort = TaskSort.due,
    ): List<TaskSectionGroup> {
        val bySection = of.filter { matches(it, subjectFilter) && (kindFilter == null || it.kind == kindFilter) }
            .groupBy { section(it, now, lastDayOfWeek) }
        return TaskSection.entries.mapNotNull { section -> bySection[section]?.let { TaskSectionGroup(section, it.sortedWith(order(sort))) } }
    }

    /** The completed tasks (same filters), newest completed first. */
    fun completedTasks(
        of: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null, kindFilter: TaskKind? = null,
    ): List<TaskItem> = tasks(TaskSegment.completed, of.filter { kindFilter == null || it.kind == kindFilter }, now, subjectFilter)

    /**
     * Where [segment] points in the grouped list: Overdue and Today to their sections (null when empty), Upcoming to the first non-empty
     * section after today, Completed to the completed button. Null = stay at the top.
     */
    fun anchor(segment: TaskSegment, groups: List<TaskSectionGroup>): TaskListAnchor? {
        val sections = when (segment) {
            TaskSegment.completed -> return TaskListAnchor.Completed
            TaskSegment.overdue -> listOf(TaskSection.overdue)
            TaskSegment.today -> listOf(TaskSection.today)
            TaskSegment.upcoming -> listOf(TaskSection.tomorrow, TaskSection.thisWeek, TaskSection.later, TaskSection.noDate)
        }
        return sections.firstOrNull { section -> groups.any { it.section == section } }?.let(TaskListAnchor::Section)
    }

    /** Counts per segment. [subjectFilter] limits to one subject (null = all). */
    fun counts(of: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null): TaskSegmentCounts {
        val counts = of.filter { matches(it, subjectFilter) }.groupingBy { segment(it, now) }.eachCount()
        fun count(segment: TaskSegment) = counts[segment] ?: 0
        return TaskSegmentCounts(count(TaskSegment.today), count(TaskSegment.upcoming), count(TaskSegment.overdue), count(TaskSegment.completed))
    }

    /** The tasks of [segment], sorted. Completed tasks are always newest-completed first ([sort] does not apply). */
    fun tasks(
        segment: TaskSegment, from: List<TaskItem>, now: LocalDateTime, subjectFilter: EntityID<Subject>? = null, sort: TaskSort = TaskSort.due,
    ): List<TaskItem> = from.filter { matches(it, subjectFilter) && segment(it, now) == segment }.sortedWith(
        if (segment == TaskSegment.completed) compareByDescending<TaskItem> { it.completedAt }.thenByText { it.title }.thenBy { it.id }
        else order(sort),
    )

    /**
     * The subjects (live, referenced by at least one live task) a filter menu should offer: grouped by timetable in [timetableOrder], each
     * timetable's subjects in display order.
     */
    fun filterSubjects(
        tasks: List<TaskItem>, subjects: List<Subject>, timetableOrder: List<EntityID<Timetable>>, locale: Locale,
    ): List<Subject> {
        val used = tasks.filter { !it.isDeleted }.mapNotNullTo(HashSet()) { it.subjectID }
        return SubjectOrder.sorted(subjects.filter { !it.isDeleted && it.id in used }, timetableOrder, locale)
    }

    private fun matches(task: TaskItem, filter: EntityID<Subject>?) = filter == null || task.subjectID == filter

    private fun order(sort: TaskSort): Comparator<TaskItem> = when (sort) {
        TaskSort.due -> compareBy<TaskItem> { it.dueKey }.thenByDescending { it.priority }
        TaskSort.priority -> compareByDescending<TaskItem> { it.priority }.thenBy { it.dueKey }
    }.thenByText { it.title }.thenBy { it.id }
}
