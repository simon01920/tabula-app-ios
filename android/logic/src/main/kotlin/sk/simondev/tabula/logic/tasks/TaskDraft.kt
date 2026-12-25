package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.editors.moving
import sk.simondev.tabula.logic.editors.removingAt
import java.time.Instant

/** One checklist row in the editor. */
data class SubtaskDraft(
    val id: EntityID<Subtask>,
    val title: String,
    val isDone: Boolean = false,
    internal val meta: EntityMeta = EditorEntities.placeholderMeta,
    internal val originalCompletedAt: Instant? = null,
) {
    /** An existing subtask. */
    constructor(subtask: Subtask) : this(subtask.id, subtask.title, subtask.completedAt != null, subtask.meta, subtask.completedAt)
}

/**
 * The task editor's state: title, kind, subject, due (none / date / date + time / next lesson of the subject), priority, notes, subtasks,
 * repetition, reminder override, attachments.
 *
 * The draft never touches sync metadata: [makeTask] returns the task as it should be stored and `AppModel.apply(upsert(…))` stamps it (new
 * children are created, removed children become tombstones). Values from a newer app version (unknown due kind, unknown repeat frequency)
 * survive an edit that does not touch them. [issues] lists what blocks saving, in display order.
 *
 * Change [dueMode], [subjectID] and [repeatMode] only through their `with…` functions: they keep the dependent fields consistent.
 */
data class TaskDraft(
    val taskID: EntityID<TaskItem>,
    val isNew: Boolean,
    val timetableID: EntityID<Timetable>?,
    val title: String,
    val kind: TaskKind,
    val subjectID: EntityID<Subject>?,
    val dueMode: DueMode,
    val dueDate: LocalDate,
    val dueTime: LocalTime,
    /** The resolved "next lesson" (null until resolved or when the subject has none). */
    val nextLesson: NextLesson?,
    val priority: TaskPriority,
    val notes: String,
    val subtasks: List<SubtaskDraft>,
    val repeatMode: RepeatMode,
    val repeatInterval: Int,
    val repeatWeekdays: Set<Weekday>,
    val hasUntil: Boolean,
    val until: LocalDate,
    val reminderOverride: ReminderOverride?,
    val attachments: List<AttachmentRef>,
    internal val base: TaskItem,
    internal val keepsUnknownDue: Boolean,
    internal val keepsUnknownRepeat: Boolean,
) {
    /** How the due date is chosen. */
    enum class DueMode { none, date, dateTime, nextLesson }

    /** How the task repeats. */
    enum class RepeatMode(
        /** The stored frequency; null for [none]. */
        val frequency: RepeatFrequency?,
    ) {
        none(null), daily(RepeatFrequency.daily), weekly(RepeatFrequency.weekly), monthly(RepeatFrequency.monthly)
    }

    /** A problem that blocks saving. */
    enum class Issue {
        titleEmpty, nextLessonNeedsSubject, nextLessonNotFound, repeatNeedsDue, untilBeforeDue;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "tasks.editor.issue.$name"
    }

    // Edits

    /**
     * Chooses how the due date is given. Choosing [DueMode.nextLesson] clears the resolved lesson: the caller resolves it
     * ([NextLessonResolver]) and assigns [nextLesson].
     */
    fun withDueMode(mode: DueMode): TaskDraft =
        if (mode == dueMode) this else copy(dueMode = mode, keepsUnknownDue = false, nextLesson = null)

    /** Chooses the subject; a "next lesson" due must be resolved again. */
    fun withSubject(id: EntityID<Subject>?): TaskDraft =
        if (id == subjectID) this else copy(subjectID = id, nextLesson = if (dueMode == DueMode.nextLesson) null else nextLesson)

    fun withRepeatMode(mode: RepeatMode): TaskDraft = if (mode == repeatMode) this else copy(repeatMode = mode, keepsUnknownRepeat = false)

    /** Adds or removes [weekday] from the weekly repeat days. */
    fun togglingWeekday(weekday: Weekday): TaskDraft =
        copy(repeatWeekdays = if (weekday in repeatWeekdays) repeatWeekdays - weekday else repeatWeekdays + weekday)

    /** Appends an open subtask; null for a blank title (nothing to add). */
    fun addingSubtask(title: String, id: EntityID<Subtask>): TaskDraft? =
        EditorText.trimmedOrNull(title)?.let { copy(subtasks = subtasks + SubtaskDraft(id, it)) }

    fun removingSubtasks(indices: Set<Int>): TaskDraft = copy(subtasks = subtasks.removingAt(indices))

    /** [to] is a position in the list before the move. */
    fun movingSubtasks(from: Set<Int>, to: Int): TaskDraft = copy(subtasks = subtasks.moving(from, to))

    // Reading

    /** `completedAt` of the task when the editor opened (the editor never changes it; `EditorStoreMerge`). */
    val openedCompletedAt: Instant? get() = base.completedAt

    /** The due date the task will have (null = undated). */
    val effectiveDueDate: LocalDate?
        get() = when (dueMode) {
            DueMode.none -> null
            DueMode.date, DueMode.dateTime -> dueDate
            DueMode.nextLesson -> nextLesson?.date
        }

    /** Problems that block saving, in display order. */
    val issues: List<Issue>
        get() = buildList {
            if (EditorText.trimmedOrNull(title) == null) add(Issue.titleEmpty)
            if (dueMode == DueMode.nextLesson) {
                if (subjectID == null) add(Issue.nextLessonNeedsSubject) else if (nextLesson == null) add(Issue.nextLessonNotFound)
            }
            if (repeatMode != RepeatMode.none) {
                val due = effectiveDueDate
                if (dueMode == DueMode.none) add(Issue.repeatNeedsDue) else if (hasUntil && due != null && until < due) add(Issue.untilBeforeDue)
            }
        }

    val canSave: Boolean get() = issues.isEmpty()

    /** The task to store, or null while [issues] is not empty. */
    fun makeTask(now: Instant): TaskItem? {
        if (!canSave) return null
        val (due, link) = when (dueMode) {
            DueMode.none -> if (keepsUnknownDue) base.due to base.linkedLesson else null to null
            DueMode.date -> TaskDue.Date(dueDate) to null
            DueMode.dateTime -> TaskDue.DateTime(dueDate, dueTime) to null
            DueMode.nextLesson -> nextLesson?.due to nextLesson?.link
        }
        val frequency = repeatMode.frequency
        val rule = when {
            frequency != null -> RepeatRule(
                frequency, repeatInterval.coerceIn(1, maxInterval), if (repeatMode == RepeatMode.weekly) repeatWeekdays else emptySet(),
                if (hasUntil) until else null,
            )
            keepsUnknownRepeat -> base.repeatRule
            else -> null
        }
        return base.copy(
            title = EditorText.trimmedOrNull(title) ?: return null, kind = kind, subjectID = subjectID, timetableID = timetableID, due = due,
            linkedLesson = link, priority = priority, notes = EditorText.trimmedOrNull(notes), attachments = attachments, repeatRule = rule,
            reminderOverride = reminderOverride,
            subtasks = subtasks.mapIndexedNotNull { index, draft ->
                val clean = EditorText.trimmedOrNull(draft.title) ?: return@mapIndexedNotNull null
                Subtask(draft.id, draft.meta, clean, if (draft.isDone) draft.originalCompletedAt ?: now else null, index)
            },
        )
    }

    companion object {
        /** Time used when a date-only due becomes a date + time due. */
        val defaultDueTime: LocalTime = LocalTime.of(8, 0)!!
        /** Longest allowed repeat interval. */
        const val maxInterval = 99

        /** Edits [task]. [today] seeds the date pickers when the task has no usable due date. */
        fun of(task: TaskItem, today: LocalDate): TaskDraft = make(task, today, isNew = false)

        /** A new task. [nextLesson] (the subject's next lesson) selects "next lesson" as the due; otherwise the due is tomorrow. */
        fun new(
            id: EntityID<TaskItem>, today: LocalDate, timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>? = null,
            nextLesson: NextLesson? = null,
        ): TaskDraft {
            val task = TaskItem(
                id, EditorEntities.placeholderMeta, title = "", kind = TaskQuickEntry.defaultKind(subjectID), subjectID = subjectID,
                timetableID = timetableID, due = TaskDue.Date(tomorrow(today)),
            )
            val draft = make(task, today, isNew = true)
            return if (nextLesson == null) draft
            else draft.copy(dueMode = DueMode.nextLesson, nextLesson = nextLesson, dueDate = nextLesson.date)
        }

        internal fun tomorrow(today: LocalDate): LocalDate = today.addingIfValid(days = 1) ?: today

        private fun make(task: TaskItem, today: LocalDate, isNew: Boolean): TaskDraft {
            val due = task.due
            val rule = task.repeatRule
            val link = task.linkedLesson.takeIf { due is TaskDue.Date }
            val dueDate = due?.date ?: tomorrow(today)
            val repeatMode = RepeatMode.entries.firstOrNull { it.frequency == rule?.frequency }
            return TaskDraft(
                taskID = task.id, isNew = isNew, timetableID = task.timetableID, title = task.title, kind = task.kind, subjectID = task.subjectID,
                dueMode = when (due) {
                    is TaskDue.Date -> if (link != null) DueMode.nextLesson else DueMode.date
                    is TaskDue.DateTime -> DueMode.dateTime
                    else -> DueMode.none
                },
                dueDate = dueDate, dueTime = due?.time ?: defaultDueTime, nextLesson = link?.let(NextLessonResolver::stored),
                priority = task.priority, notes = task.notes.orEmpty(), subtasks = TaskEdits.liveSubtasks(task).map(::SubtaskDraft),
                repeatMode = repeatMode ?: RepeatMode.none, repeatInterval = (rule?.interval ?: 1).coerceIn(1, maxInterval),
                repeatWeekdays = rule?.weekdays.orEmpty(), hasUntil = rule?.until != null, until = rule?.until ?: dueDate.adding(days = 84),
                reminderOverride = task.reminderOverride,
                attachments = task.attachments.filter { !it.meta.isDeleted }.sortedWith(compareBy({ it.sortIndex }, { it.id })),
                base = task, keepsUnknownDue = due is TaskDue.Unknown, keepsUnknownRepeat = repeatMode == null,
            )
        }
    }
}
