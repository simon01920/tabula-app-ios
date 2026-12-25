package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import java.time.Instant

// The quick-entry sheet of the Tasks tab: a title, a subject that defaults to the current or next lesson's, a due choice (next lesson /
// tomorrow / pick a date) and a type. It edits a normal `TaskDraft` (no second model): the sheet's save path, validation and "More options"
// (the full editor on the same draft) are the task editor's.
//
// Defaults: a task with a subject is Homework due at that subject's next lesson; without a subject it is a To-do due tomorrow. While the
// user has not chosen the type or the due, changing the subject re-derives them.

/** How the quick-entry sheet asks for the due date. */
enum class QuickDue { nextLesson, tomorrow, date }

object TaskQuickEntry {
    /** The types the segmented control offers, in order. */
    val kinds: List<TaskKind> = listOf(TaskKind.homework, TaskKind.todo, TaskKind.assignment)

    /** The due choices on offer: "next lesson" only when the subject has one. */
    fun options(nextLesson: NextLesson?): List<QuickDue> = if (nextLesson == null) listOf(QuickDue.tomorrow, QuickDue.date) else QuickDue.entries

    /** The default due: the next lesson for Homework that has one, else tomorrow. */
    fun defaultDue(kind: TaskKind, nextLesson: NextLesson?): QuickDue =
        if (kind == TaskKind.homework && nextLesson != null) QuickDue.nextLesson else QuickDue.tomorrow

    /** The type a task gets from its subject (Homework with, To-do without). */
    fun defaultKind(subjectID: EntityID<Subject>?): TaskKind = if (subjectID == null) TaskKind.todo else TaskKind.homework

    /** The draft the sheet opens on: [subjectID] (the current or next lesson's) and its [nextLesson]. */
    fun initialDraft(
        id: EntityID<TaskItem>, today: LocalDate, timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>?, nextLesson: NextLesson?,
    ): TaskDraft = TaskDraft.new(id, today, timetableID, subjectID, if (subjectID == null) null else nextLesson)

    /** The choice a draft currently represents (for the picker's selection); [QuickDue.date] for every explicit date. */
    fun choice(draft: TaskDraft, today: LocalDate): QuickDue = when {
        draft.dueMode == TaskDraft.DueMode.nextLesson -> QuickDue.nextLesson
        draft.dueMode == TaskDraft.DueMode.date && draft.dueDate == TaskDraft.tomorrow(today) -> QuickDue.tomorrow
        else -> QuickDue.date
    }
}

/** Applies a due choice. [QuickDue.nextLesson] without a lesson falls back to tomorrow (it is never offered then). */
fun TaskDraft.withQuickDue(due: QuickDue, nextLesson: NextLesson?, today: LocalDate): TaskDraft = when {
    due == QuickDue.date -> withDueMode(TaskDraft.DueMode.date)
    due == QuickDue.nextLesson && nextLesson != null ->
        withDueMode(TaskDraft.DueMode.nextLesson).copy(nextLesson = nextLesson, dueDate = nextLesson.date)
    else -> withDueMode(TaskDraft.DueMode.date).copy(dueDate = TaskDraft.tomorrow(today))
}

/**
 * The subject changed. [followKind] / [followDue]: the user has not chosen the type / the due, so they follow the subject; otherwise a
 * chosen "next lesson" only moves to the new subject's lesson.
 */
fun TaskDraft.withQuickSubject(
    id: EntityID<Subject>?, nextLesson: NextLesson?, today: LocalDate, followKind: Boolean, followDue: Boolean,
): TaskDraft {
    val draft = withSubject(id).let { if (followKind) it.copy(kind = TaskQuickEntry.defaultKind(id)) else it }
    val lesson = if (id == null) null else nextLesson
    return when {
        followDue -> draft.withQuickDue(TaskQuickEntry.defaultDue(draft.kind, lesson), lesson, today)
        draft.dueMode == TaskDraft.DueMode.nextLesson -> draft.withQuickDue(QuickDue.nextLesson, lesson, today)
        else -> draft
    }
}

/** The type changed; with [followDue] the due is re-derived (Homework: next lesson, others: tomorrow). */
fun TaskDraft.withQuickKind(newKind: TaskKind, nextLesson: NextLesson?, today: LocalDate, followDue: Boolean): TaskDraft {
    val draft = copy(kind = newKind)
    if (!followDue) return draft
    val lesson = if (subjectID == null) null else nextLesson
    return draft.withQuickDue(TaskQuickEntry.defaultDue(newKind, lesson), lesson, today)
}

/** Small edits the list and detail views apply with `DatabaseMutation.upsert`. */
object TaskEdits {
    /** [task] with the subtask [id] toggled (done at [now] / reopened); null when the task has no such live subtask. */
    fun togglingSubtask(id: EntityID<Subtask>, task: TaskItem, now: Instant): TaskItem? {
        if (task.subtasks.none { it.id == id && !it.meta.isDeleted }) return null
        return task.copy(subtasks = task.subtasks.map { if (it.id == id) it.copy(completedAt = if (it.completedAt == null) now else null) else it })
    }

    /**
     * [task] marked open again. (Undo of a completed repeating task keeps the next occurrence the completion made: deleting it would leave a
     * tombstone that stops the series from continuing, DOMAIN_MODEL §3.9.)
     */
    fun reopened(task: TaskItem): TaskItem = task.copy(completedAt = null)

    /** The live subtasks in display order. */
    fun liveSubtasks(task: TaskItem): List<Subtask> =
        task.subtasks.filter { !it.meta.isDeleted }.sortedWith(compareBy({ it.sortIndex }, { it.id }))
}
