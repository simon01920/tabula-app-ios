package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.study.studySessionReminder
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorText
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
 * Edit state of the task editor. It never touches sync metadata: [makeTask] returns the task as it should be stored and `AppModel.apply`
 * stamps it (new children are created, removed children become tombstones). Values from a newer app version (unknown due kind, unknown repeat
 * frequency) survive an edit that does not touch them. [issues] lists what blocks saving, in display order.
 *
 * Change plain fields with `copy`; [dueMode], [subjectID] and [repeatMode] only with `withDueMode`, `withSubject`, `withRepeatMode`.
 */
data class TaskDraft(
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
    enum class RepeatMode(/** The stored frequency. */ val frequency: RepeatFrequency?) {
        none(null), daily(RepeatFrequency.daily), weekly(RepeatFrequency.weekly), monthly(RepeatFrequency.monthly)
    }

    /** A problem that blocks saving. */
    enum class Issue {
        titleEmpty, nextLessonNeedsSubject, nextLessonNotFound, repeatNeedsDue, untilBeforeDue;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "tasks.editor.issue.$name"
    }

    val taskID: EntityID<TaskItem> get() = base.id

    // Editing

    /**
     * Chooses how the due date is given. Choosing `nextLesson` clears the resolved lesson: the caller resolves it ([NextLessonResolver]) and
     * assigns [nextLesson].
     */
    fun withDueMode(mode: DueMode): TaskDraft =
        if (mode == dueMode) this else copy(dueMode = mode, keepsUnknownDue = false, nextLesson = null)

    /** Chooses the subject; a "next lesson" due must be resolved again. */
    fun withSubject(id: EntityID<Subject>?): TaskDraft =
        if (id == subjectID) this else copy(subjectID = id, nextLesson = if (dueMode == DueMode.nextLesson) null else nextLesson)

    /** Chooses the repetition. */
    fun withRepeatMode(mode: RepeatMode): TaskDraft = if (mode == repeatMode) this else copy(repeatMode = mode, keepsUnknownRepeat = false)

    /** Adds or removes [weekday] from the weekly repeat days. */
    fun togglingWeekday(weekday: Weekday): TaskDraft =
        copy(repeatWeekdays = if (weekday in repeatWeekdays) repeatWeekdays - weekday else repeatWeekdays + weekday)

    /** Appends an open subtask; a blank title changes nothing. */
    fun addingSubtask(title: String, id: EntityID<Subtask>): TaskDraft =
        EditorText.trimmedOrNil(title)?.let { copy(subtasks = subtasks + SubtaskDraft(id, it)) } ?: this

    /** Removes the subtasks at [offsets]. */
    fun removingSubtasks(offsets: Set<Int>): TaskDraft = copy(subtasks = subtasks.filterIndexed { index, _ -> index !in offsets })

    /** Moves the subtasks at [from] in front of the one that is at [to] now (`subtasks.size` = the end), like SwiftUI's `move`. */
    fun movingSubtasks(from: Set<Int>, to: Int): TaskDraft {
        val (moving, rest) = subtasks.withIndex().partition { it.index in from }
        val target = (to - from.count { it < to }).coerceIn(0, rest.size)
        return copy(subtasks = (rest.take(target) + moving + rest.drop(target)).map { it.value })
    }

    /** `completedAt` of the task when the editor opened (the editor never changes it). */
    val openedCompletedAt: Instant? get() = base.completedAt

    // Validation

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
            if (EditorText.trimmedOrNil(title) == null) add(Issue.titleEmpty)
            if (dueMode == DueMode.nextLesson) {
                if (subjectID == null) add(Issue.nextLessonNeedsSubject) else if (nextLesson == null) add(Issue.nextLessonNotFound)
            }
            if (repeatMode != RepeatMode.none) {
                val due = effectiveDueDate
                if (dueMode == DueMode.none) add(Issue.repeatNeedsDue) else if (hasUntil && due != null && until < due) add(Issue.untilBeforeDue)
            }
        }

    val canSave: Boolean get() = issues.isEmpty()

    /** The one reminder choice of a revision session: at its start, or none. */
    val remindsAtSessionStart: Boolean get() = reminderOverride?.let { it.isEnabled && !it.offsets.isNullOrEmpty() } ?: false

    fun withReminderAtSessionStart(on: Boolean): TaskDraft =
        copy(reminderOverride = if (on) base.durationMinutes?.let(::studySessionReminder) else ReminderOverride(isEnabled = false))

    /** The task to store, or null while [issues] is not empty. */
    fun makeTask(now: Instant): TaskItem? {
        val cleanTitle = EditorText.trimmedOrNil(title)
        if (!canSave || cleanTitle == null) return null
        val (due, link) = when (dueMode) {
            DueMode.none -> if (keepsUnknownDue) base.due to base.linkedLesson else null to null
            DueMode.date -> TaskDue.Date(dueDate) to null
            DueMode.dateTime -> TaskDue.DateTime(dueDate, dueTime) to null
            DueMode.nextLesson -> nextLesson!!.due to nextLesson.link
        }
        return base.copy(
            title = cleanTitle, kind = kind, subjectID = subjectID, timetableID = timetableID, due = due, linkedLesson = link,
            priority = priority, notes = EditorText.trimmedOrNil(notes),
            subtasks = subtasks.mapIndexedNotNull { index, draft ->
                EditorText.trimmedOrNil(draft.title)?.let {
                    Subtask(draft.id, draft.meta, it, if (draft.isDone) draft.originalCompletedAt ?: now else null, index)
                }
            },
            attachments = attachments,
            repeatRule = repeatMode.frequency?.let {
                RepeatRule(
                    it, repeatInterval.coerceIn(1, maxInterval), if (repeatMode == RepeatMode.weekly) repeatWeekdays else emptySet(),
                    if (hasUntil) until else null,
                )
            } ?: if (keepsUnknownRepeat) base.repeatRule else null,
            reminderOverride = reminderOverride,
        )
    }

    companion object {
        /** Time used when a date-only due becomes a date + time due. */
        val defaultDueTime: LocalTime = LocalTime.of(8, 0)!!
        /** Longest allowed repeat interval. */
        const val maxInterval = 99

        /** Edits [task]. [today] seeds the date pickers when the task has no usable due date. */
        fun of(task: TaskItem, today: LocalDate): TaskDraft = of(task, today, isNew = false)

        private fun of(task: TaskItem, today: LocalDate, isNew: Boolean): TaskDraft {
            val dueDate = task.due?.date ?: tomorrow(today)
            val rule = task.repeatRule
            val repeatMode = RepeatMode.entries.firstOrNull { it.frequency == rule?.frequency }
            val link = task.linkedLesson
            return TaskDraft(
                isNew = isNew, timetableID = task.timetableID, title = task.title, kind = task.kind, subjectID = task.subjectID,
                dueMode = when (task.due) {
                    null, is TaskDue.Unknown -> DueMode.none
                    is TaskDue.Date -> if (link != null) DueMode.nextLesson else DueMode.date
                    is TaskDue.DateTime -> DueMode.dateTime
                },
                dueDate = dueDate, dueTime = task.due?.time ?: defaultDueTime,
                nextLesson = if (task.due is TaskDue.Date) link?.let(NextLessonResolver::stored) else null,
                priority = task.priority, notes = task.notes.orEmpty(),
                subtasks = task.subtasks.filter { !it.meta.isDeleted }.sortedWith(compareBy({ it.sortIndex }, { it.id })).map(::SubtaskDraft),
                repeatMode = repeatMode ?: RepeatMode.none, repeatInterval = (rule?.interval ?: 1).coerceIn(1, maxInterval),
                repeatWeekdays = rule?.weekdays.orEmpty(), hasUntil = rule?.until != null, until = rule?.until ?: dueDate.adding(days = 84),
                reminderOverride = task.reminderOverride,
                attachments = task.attachments.filter { !it.meta.isDeleted }.sortedWith(compareBy({ it.sortIndex }, { it.id })),
                base = task, keepsUnknownDue = task.due is TaskDue.Unknown, keepsUnknownRepeat = repeatMode == null,
            )
        }

        /** A new task. [nextLesson] selects "next lesson" as the due; otherwise the due is the day after [today]. */
        fun new(
            id: EntityID<TaskItem>, today: LocalDate, timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>? = null,
            nextLesson: NextLesson? = null, kind: TaskKind? = null,
        ): TaskDraft {
            val task = TaskItem(
                id, EditorEntities.placeholderMeta, title = "", kind = kind ?: if (subjectID == null) TaskKind.todo else TaskKind.homework,
                subjectID = subjectID, timetableID = timetableID, due = TaskDue.Date(tomorrow(today)),
            )
            val draft = of(task, today, isNew = true)
            return if (nextLesson == null) draft
            else draft.copy(dueMode = DueMode.nextLesson, nextLesson = nextLesson, dueDate = nextLesson.date)
        }

        /** Saturates at the last supported date. */
        private fun tomorrow(today: LocalDate) = today.adding(days = 1)
    }
}
