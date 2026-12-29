package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.formatting.TimetableFormatter.ContextualDateStyle
import sk.simondev.tabula.logic.theme.AppSymbol

/** A due date described relative to today ("Today, 8:00", "Tomorrow", "In 3 days", "2 days overdue", "Oct 20"). */
@ConsistentCopyVisibility
data class TaskDueDescription private constructor(
    val kind: Kind,
    /** The due time (not shown for overdue-by-days). */
    val time: LocalTime?,
    /** Start of a revision session (`TaskItem.studyStart`): [text] then shows the range from it to [time]. */
    val start: LocalTime?,
    /** The day it was described from: an `OnDate` in this year drops the year. Null keeps the full date. */
    val today: LocalDate?,
) {
    sealed interface Kind {
        data object Today : Kind
        data object Tomorrow : Kind
        /** 2…6 days ahead. */
        data class InDays(val days: Int) : Kind
        /** The due date is before today (>= 1 day ago). */
        data class OverdueDays(val days: Int) : Kind
        /** A date further away. */
        data class OnDate(val date: LocalDate) : Kind
    }

    /** The catalog key of the phrase. */
    val catalogKey: String
        get() = "tasks.due." + when (kind) {
            Kind.Today -> "today"
            Kind.Tomorrow -> "tomorrow"
            is Kind.InDays -> "inDays"
            is Kind.OverdueDays -> "overdueDays"
            is Kind.OnDate -> "onDate"
        } + if (time == null) "" else "At"

    /** The arguments of [catalogKey]'s text. */
    fun arguments(formatter: TimetableFormatter): List<Any> = listOfNotNull(
        when (kind) {
            Kind.Today, Kind.Tomorrow -> null
            is Kind.InDays -> kind.days
            is Kind.OverdueDays -> kind.days
            is Kind.OnDate ->
                if (today == null) formatter.date(kind.date) else formatter.contextualDate(kind.date, today, ContextualDateStyle.dayMonth)
        },
        time?.let { formatter.time(it, from = start) },
    )

    /** The phrase for display. */
    fun text(renderer: LocalizedTextRenderer): String = renderer.format(catalogKey, *arguments(renderer.formatter).toTypedArray())

    /**
     * What a row shows for the due date under a list section: the header already says "Today" / "Tomorrow", so a date-only due of that day
     * shows nothing and a timed one only the time.
     */
    sealed interface Line {
        data class Full(val due: TaskDueDescription) : Line
        /** [from]: the start of a revision session. */
        data class TimeOnly(val time: LocalTime, val from: LocalTime? = null) : Line
    }

    /** The line to show under [section] (null = no grouping: always the full phrase); null = show nothing. */
    fun line(section: TaskSection?): Line? =
        if (section == TaskSection.today && kind == Kind.Today || section == TaskSection.tomorrow && kind == Kind.Tomorrow) time?.let { Line.TimeOnly(it, start) }
        else Line.Full(this)

    companion object {
        fun of(kind: Kind, time: LocalTime?, today: LocalDate? = null, start: LocalTime? = null) =
            if (kind is Kind.OverdueDays || time == null) TaskDueDescription(kind, null, null, today) else TaskDueDescription(kind, time, start, today)

        /** Null for a task without a (known) due date. */
        fun make(due: TaskDue?, today: LocalDate, start: LocalTime? = null): TaskDueDescription? {
            val date = due?.date ?: return null
            val delta = today.days(to = date)
            val kind = when {
                delta < 0 -> Kind.OverdueDays(-delta)
                delta == 0 -> Kind.Today
                delta == 1 -> Kind.Tomorrow
                delta <= 6 -> Kind.InDays(delta)
                else -> Kind.OnDate(date)
            }
            return of(kind, due.time, today, start)
        }

        /** Every catalog key [catalogKey] can return. */
        val allKeys = listOf(
            "tasks.due.today", "tasks.due.todayAt", "tasks.due.tomorrow", "tasks.due.tomorrowAt", "tasks.due.inDays", "tasks.due.inDaysAt",
            "tasks.due.overdueDays", "tasks.due.onDate", "tasks.due.onDateAt",
        )
    }
}

/** The presentation model of one task row. Empty or disabled fields are null / 0 / false, so the view simply omits them. */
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
    /** Live subtasks done / total (`total == 0`: no subtasks). */
    val subtasksDone: Int,
    val subtasksTotal: Int,
    val attachmentCount: Int,
    val repeats: Boolean,
    /** Catalog key of the kind, for a revision session only: its title is just a topic. */
    val kindKey: String? = null,
) {
    /** The due line under [section]; null when the section header already says it. */
    fun dueLine(section: TaskSection?): TaskDueDescription.Line? = due?.line(section)

    /** The line below the title: "Calculus", "Calculus · Revision" (as exam rows), or null. */
    fun subtitle(renderer: LocalizedTextRenderer): String? {
        val kind = kindKey?.let(renderer::string) ?: return subject?.name
        return subject?.let { renderer.format("exams.subtitle", it.name, kind) } ?: kind
    }

    /** True for High and Urgent (Low and Normal show no badge). */
    val showsPriorityBadge: Boolean get() = priority >= TaskPriority.high

    /** Catalog key of the badge text, null when there is no badge. */
    val priorityBadgeKey: String? get() = if (showsPriorityBadge) TaskL10nKeys.priority(priority) else null

    /** Symbol of the priority badge (shape, never colour alone). */
    val prioritySymbolName: String get() = (if (priority == TaskPriority.urgent) AppSymbol.priorityUrgent else AppSymbol.priorityHigh).rawValue

    /** The one-sentence TalkBack label. */
    fun accessibilityLabel(renderer: LocalizedTextRenderer): String = renderer.joined(accessibilityParts(renderer))

    /** The phrases of [accessibilityLabel], in reading order. */
    fun accessibilityParts(renderer: LocalizedTextRenderer): List<String> {
        val saysOverdue = due?.kind is TaskDueDescription.Kind.OverdueDays
        val dueText = due?.text(renderer)
        return listOfNotNull(
            title, subject?.name, kindKey?.let(renderer::string),
            if (isOverdue && dueText != null && !saysOverdue) renderer.string("a11y.task.overdue") else null,
            if (dueText == null || saysOverdue || due.start != null) dueText else renderer.format("a11y.task.due", dueText),
            if (showsPriorityBadge) renderer.string(TaskL10nKeys.priorityAccessibility(priority)) else null,
            if (subtasksTotal > 0) renderer.format("a11y.task.subtasks", subtasksDone, subtasksTotal) else null,
            if (attachmentCount > 0) renderer.format("a11y.task.attachments", attachmentCount) else null,
            if (repeats) renderer.string("a11y.task.repeats") else null,
            if (isCompleted) renderer.string("a11y.task.completed") else null,
        )
    }

    companion object {
        /** [subjects] are looked up by the task's `subjectID` (deleted subjects are ignored). */
        fun of(task: TaskItem, subjects: Map<EntityID<Subject>, Subject>, now: LocalDateTime): TaskRowModel {
            val subtasks = TaskEdits.liveSubtasks(task)
            return TaskRowModel(
                task.id, task.title, task.isCompleted, isOverdue = TaskListModel.segment(task, now) == TaskSegment.overdue,
                subject = task.subjectID?.let(subjects::get)?.takeIf { !it.isDeleted }?.let(::SubjectSummary),
                due = TaskDueDescription.make(task.due, now.date, task.studyStart), priority = task.priority,
                subtasksDone = subtasks.count { it.completedAt != null }, subtasksTotal = subtasks.size,
                attachmentCount = task.attachments.count { !it.meta.isDeleted }, repeats = task.repeatRule != null, kindKey = if (task.kind == TaskKind.study) TaskL10nKeys.kind(TaskKind.study) else null,
            )
        }
    }
}
