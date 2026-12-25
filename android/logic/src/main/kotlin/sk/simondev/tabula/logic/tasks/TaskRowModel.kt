package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.theme.AppSymbol

// What one task row (and the detail header) shows, plus the one-sentence TalkBack label. A field that is empty or disabled yields
// null / 0 / false here, so the view simply omits it (no placeholders, no dashes).

/** A due date described relative to today ("Today, 8:00", "Tomorrow", "In 3 days", "2 days overdue", "Oct 20"). */
class TaskDueDescription(
    val kind: Kind,
    time: LocalTime?,
    /** The day it was described from: an [Kind.OnDate] in this year drops the year ("Oct 21"). Null keeps the full date. */
    val today: LocalDate? = null,
) {
    /** The due time of a timed due (not shown for overdue-by-days). */
    val time: LocalTime? = if (kind is Kind.OverdueDays) null else time

    sealed interface Kind {
        data object Today : Kind
        data object Tomorrow : Kind
        /** 2…6 days ahead. */
        data class InDays(val days: Int) : Kind
        /** The due date is before today (≥ 1 day ago). */
        data class OverdueDays(val days: Int) : Kind
        /** A date further away. */
        data class OnDate(val date: LocalDate) : Kind
    }

    /** The catalog key of the phrase. */
    val catalogKey: String
        get() = when (kind) {
            Kind.Today -> "tasks.due.today"
            Kind.Tomorrow -> "tasks.due.tomorrow"
            is Kind.InDays -> "tasks.due.inDays"
            is Kind.OverdueDays -> "tasks.due.overdueDays"
            is Kind.OnDate -> "tasks.due.onDate"
        } + if (time == null) "" else "At"

    /** The arguments of [catalogKey]'s format. */
    fun arguments(formatter: TimetableFormatter): List<CatalogArgument> {
        val first = when (kind) {
            Kind.Today, Kind.Tomorrow -> null
            is Kind.InDays -> CatalogArgument.Integer(kind.days.toLong())
            is Kind.OverdueDays -> CatalogArgument.Integer(kind.days.toLong())
            is Kind.OnDate -> CatalogArgument.Text(
                today?.let { formatter.contextualDate(kind.date, it, TimetableFormatter.ContextualDateStyle.dayMonth) } ?: formatter.date(kind.date),
            )
        }
        return listOfNotNull(first, time?.let { CatalogArgument.Text(formatter.time(it)) })
    }

    /** The phrase for display. */
    fun text(renderer: LocalizedTextRenderer): String = renderer.format(catalogKey, arguments(renderer.formatter))

    /**
     * What a row shows for the due date under a list section: the header already says "Today" / "Tomorrow", so a date-only due of that day
     * shows nothing and a timed one only the time. Everything else keeps the full phrase.
     */
    sealed interface Line {
        data class Full(val description: TaskDueDescription) : Line
        data class TimeOnly(val time: LocalTime) : Line
    }

    /** The line to show under [section] (null section = no grouping: always the full phrase); null = show nothing. */
    fun line(section: TaskSection?): Line? {
        val isSaidByHeader = (section == TaskSection.today && kind == Kind.Today) || (section == TaskSection.tomorrow && kind == Kind.Tomorrow)
        return if (isSaidByHeader) time?.let { Line.TimeOnly(it) } else Line.Full(this)
    }

    override fun equals(other: Any?): Boolean =
        other is TaskDueDescription && kind == other.kind && time == other.time && today == other.today
    override fun hashCode(): Int = kind.hashCode() * 31 + time.hashCode()
    override fun toString() = "$kind $time"

    companion object {
        /** Null for a task without a (known) due date. */
        fun of(due: TaskDue?, today: LocalDate): TaskDueDescription? {
            val date = due?.date ?: return null
            val delta = today.days(to = date)
            val kind = when {
                delta < 0 -> Kind.OverdueDays(-delta)
                delta == 0 -> Kind.Today
                delta == 1 -> Kind.Tomorrow
                delta <= 6 -> Kind.InDays(delta)
                else -> Kind.OnDate(date)
            }
            return TaskDueDescription(kind, due.time, today)
        }

        /** Every catalog key [catalogKey] can return. */
        val allKeys: List<String> = listOf(
            "tasks.due.today", "tasks.due.todayAt", "tasks.due.tomorrow", "tasks.due.tomorrowAt", "tasks.due.inDays", "tasks.due.inDaysAt",
            "tasks.due.overdueDays", "tasks.due.onDate", "tasks.due.onDateAt",
        )
    }
}

/** The presentation model of one task row. */
data class TaskRowModel(
    val id: EntityID<TaskItem>,
    val title: String,
    val isCompleted: Boolean,
    /** Open and past due (by date, or today with the time passed). */
    val isOverdue: Boolean,
    /** The task's subject, if it has one that still exists. */
    val subject: SubjectSummary?,
    val due: TaskDueDescription?,
    val priority: TaskPriority,
    /** Live subtasks done / total ([subtasksTotal] 0: no subtasks). */
    val subtasksDone: Int,
    val subtasksTotal: Int,
    val attachmentCount: Int,
    val repeats: Boolean,
) {
    /** [subjects] are looked up by the task's `subjectID` (deleted subjects are ignored). */
    constructor(task: TaskItem, subjects: Map<EntityID<Subject>, Subject>, now: LocalDateTime) : this(
        id = task.id, title = task.title, isCompleted = task.isCompleted,
        isOverdue = TaskListModel.segment(task, now) == TaskSegment.overdue,
        subject = subjects[task.subjectID]?.takeIf { !it.isDeleted }?.let { SubjectSummary(it) },
        due = TaskDueDescription.of(task.due, now.date), priority = task.priority,
        subtasksDone = task.subtasks.count { !it.meta.isDeleted && it.completedAt != null },
        subtasksTotal = task.subtasks.count { !it.meta.isDeleted }, attachmentCount = task.attachments.count { !it.meta.isDeleted },
        repeats = task.repeatRule != null,
    )

    /** The due line under [section]; null when the section header already says it. */
    fun dueLine(section: TaskSection?): TaskDueDescription.Line? = due?.line(section)

    /** True for High and Urgent (Low and Normal show no badge). */
    val showsPriorityBadge: Boolean get() = priority >= TaskPriority.high
    /** Catalog key of the badge text, null when there is no badge. */
    val priorityBadgeKey: String? get() = if (showsPriorityBadge) TaskL10nKeys.priority(priority) else null
    /** Symbol of the priority badge (shape, never colour alone). */
    val prioritySymbol: AppSymbol get() = if (priority == TaskPriority.urgent) AppSymbol.priorityUrgent else AppSymbol.priorityHigh

    /** The one-sentence TalkBack label: parts joined with the catalog's list separator, empty parts omitted. */
    fun accessibilityLabel(renderer: LocalizedTextRenderer): String =
        accessibilityParts(renderer).joinToString(renderer.string("a11y.separator"))

    /** The phrases of [accessibilityLabel], in reading order. */
    fun accessibilityParts(renderer: LocalizedTextRenderer): List<String> = buildList {
        fun number(value: Int) = CatalogArgument.Integer(value.toLong())
        add(title)
        subject?.let { add(it.name) }
        due?.let {
            val text = it.text(renderer)
            if (it.kind is TaskDueDescription.Kind.OverdueDays) {
                add(text)
            } else {
                if (isOverdue) add(renderer.string("a11y.task.overdue"))
                add(renderer.format("a11y.task.due", listOf(CatalogArgument.Text(text))))
            }
        }
        if (showsPriorityBadge) add(renderer.string(TaskL10nKeys.priorityAccessibility(priority)))
        if (subtasksTotal > 0) add(renderer.format("a11y.task.subtasks", listOf(number(subtasksDone), number(subtasksTotal))))
        if (attachmentCount > 0) add(renderer.format("a11y.task.attachments", listOf(number(attachmentCount))))
        if (repeats) add(renderer.string("a11y.task.repeats"))
        if (isCompleted) add(renderer.string("a11y.task.completed"))
    }
}
