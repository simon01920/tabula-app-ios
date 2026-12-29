package sk.simondev.tabula.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.attachments.AttachmentsHost
import sk.simondev.tabula.attachments.AttachmentsSection
import sk.simondev.tabula.attachments.attachmentsBanner
import sk.simondev.tabula.attachments.rememberAttachmentEditorSession
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.editors.EditorScaffold
import sk.simondev.tabula.editors.EditorUnavailableView
import sk.simondev.tabula.editors.TimeRow
import sk.simondev.tabula.editors.WeekdayChips
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.EditorSaveMerge
import sk.simondev.tabula.logic.editors.EditorStoreMerge
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.editors.ValidationSeverity
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.logic.components.TaskPrefill
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.reminders.ReminderOverrideSection
import sk.simondev.tabula.reminders.ReminderPermissionSheetHost
import sk.simondev.tabula.reminders.ReminderSystemState
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import java.util.UUID

// The task editor (routes `tasks.editor` and `tasks.editor-new`): title, kind, subject, due (none / date / date + time / the next
// lesson of the subject), priority, notes, subtasks (add, check, reorder, delete), repetition, the reminder-override section and
// the attachments section. Cancel / Save with a discard confirmation come from `EditorScaffold`; blocking problems show under the
// section they belong to and disable Save. All decisions live in `TaskDraft`; this file only draws and bridges.

/** What the editor opens on. */
sealed interface TaskEditorMode {
    data class Edit(val id: EntityID<TaskItem>) : TaskEditorMode
    /** Create a task with this (pre-generated) ID. */
    data class New(val id: EntityID<TaskItem>) : TaskEditorMode
}

/** [prefill]: a new task for one lesson occurrence (subject, due date, link), of the timetable [prefillTimetableID]. [newKind]: the type a new task starts with (null = the draft's default). */
@Composable
fun TaskEditorView(mode: TaskEditorMode, prefill: TaskPrefill? = null, prefillTimetableID: EntityID<Timetable>? = null, newKind: TaskKind? = null) {
    val model = appModel
    // Made once: a later change of the store must not replace what the user is editing.
    val initial = remember(mode, model.database == null) {
        model.database?.let { database ->
            when (mode) {
                is TaskEditorMode.Edit -> database.tasks.firstOrNull { it.id == mode.id && !it.isDeleted }?.let { TaskDraft.of(it, model.today) }
                is TaskEditorMode.New -> prefill?.draft(mode.id, model.today, prefillTimetableID ?: model.activeTimetable?.id)
                    ?: TaskDraft.new(mode.id, model.today, model.activeTimetable?.id, kind = newKind)
            }
        }
    }
    if (initial == null) EditorUnavailableView(l10n("tasks.editor.unavailable")) else TaskEditorBody(initial)
}

/** [startsDirty]: the draft already holds typed input (the quick-entry sheet's "More options"). */
@Composable
fun TaskEditorBody(initial: TaskDraft, startsDirty: Boolean = false) {
    val model = appModel
    val attachments = rememberAttachmentEditorSession()
    var showsReminderExplainer by remember { mutableStateOf(false) }
    AttachmentsHost(attachments, initial.attachments) { EditorScaffold(
        title = l10n(if (initial.isNew) "tasks.editor.title.new" else "tasks.editor.title.edit"),
        initial = initial,
        canSave = { it.canSave },
        save = { draft -> saveTask(draft, model) },
        isBusy = attachments.importingCount > 0,
        startsDirty = startsDirty,
        bottomBar = attachmentsBanner(attachments),
        presentations = { _, _ ->
            ReminderPermissionSheetHost(showsReminderExplainer) { showsReminderExplainer = false }
        },
    ) { draft, edit ->
        SideEffect { attachments.draft = draft }
        TaskFormContent(draft, edit) { showsReminderExplainer = true }
    } }
}

/**
 * Merged with the task as stored NOW, so a "Mark as Done" from a notification while the editor was open is kept, and a task
 * deleted meanwhile is not resurrected (inline error instead).
 */
fun saveTask(draft: TaskDraft, model: sk.simondev.tabula.state.AppModel): ApplyResult? {
    val edited = draft.makeTask(model.now) ?: return null
    val stored = model.database?.tasks?.firstOrNull { it.id == draft.taskID }
    return when (val merged = EditorStoreMerge.task(edited, draft.openedCompletedAt, stored, draft.isNew)) {
        is EditorSaveMerge.Save -> model.apply(DatabaseMutation.upsert(merged.entity), ApplyOrigin.userSave)
        EditorSaveMerge.DeletedMeanwhile -> ApplyResult.Failed(MutationError.NotFound(EntityType.task, draft.taskID.uuid))
    }
}

@Composable
private fun TaskFormContent(draft: TaskDraft, edit: ((TaskDraft) -> TaskDraft) -> Unit, onExplain: () -> Unit) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var newSubtask by remember { mutableStateOf("") }
    var reordering by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }

    val timetableID = draft.timetableID ?: model.activeTimetable?.id
    val subjects = SubjectOrder.sorted(
        model.database?.subjects.orEmpty().filter { !it.isDeleted && (it.timetableID == timetableID || it.id == draft.subjectID) },
        listOfNotNull(timetableID) + model.timetables.map { it.id }, model.formatter.locale,
    )
    fun resolved(d: TaskDraft) = if (d.dueMode == TaskDraft.DueMode.nextLesson) d.copy(nextLesson = TaskSupport.nextLesson(d.subjectID, model)) else d

    // Title, kind, subject
    Section {
        EditorTitleField(
            l10n("tasks.field.title.prompt"), draft.title, { title -> edit { it.copy(title = title) } }, singleLine = false,
            missingHint = l10n(TaskDraft.Issue.titleEmpty.l10nKey),
        )
        val kinds = TaskKind.selectableValues + listOfNotNull(draft.kind.takeIf { it !in TaskKind.selectableValues })
        val kindTitles = kinds.associateWith { kind -> TaskL10nKeys.kind(kind)?.let { l10n(it) } ?: kind.rawValue }
        // A revision session stays one: its kind is not offered for change.
        if (draft.kind != TaskKind.study) MenuPicker(l10n("tasks.field.kind"), kinds, draft.kind, { kind -> edit { it.copy(kind = kind) } }) { kindTitles.getValue(it) }
        // What the type means, in one line.
        TaskL10nKeys.kindHint(draft.kind)?.let { Text(l10n(it), font = Font.footnote, color = Color.secondary) }
        val none = l10n("tasks.subject.none")
        LongValuePicker(l10n("tasks.field.subject"), listOf<EntityID<Subject>?>(null) + subjects.map { it.id }, draft.subjectID, { id ->
            edit { old ->
                val chosen = old.withSubject(id)
                resolved(subjects.firstOrNull { it.id == id }?.let { chosen.copy(timetableID = it.timetableID) } ?: chosen)
            }
        }) { id -> subjects.firstOrNull { it.id == id }?.name ?: none }
    }

    // Due. The picker carries the label, so the section has no header.
    // A session's due time is its END; the start follows from its length.
    if (draft.kind == TaskKind.study && draft.dueMode == TaskDraft.DueMode.dateTime) Section {
        val minutes = model.database?.tasks?.firstOrNull { it.id == draft.taskID }?.durationMinutes
        DateRow(l10n("tasks.field.date"), draft.dueDate, { date -> edit { it.copy(dueDate = date) } })
        minutes?.let { draft.dueTime.adding(minutes = -it) }?.let { LabeledContent(l10n("tasks.editor.study.start"), model.formatter.time(it)) }
        TimeRow(l10n("tasks.editor.study.end"), draft.dueTime, { time -> edit { it.copy(dueTime = time) } })
    } else Section(footerContent = issueFooter(draft.issues.filter { it == TaskDraft.Issue.nextLessonNeedsSubject || it == TaskDraft.Issue.nextLessonNotFound })) {
        val modes = TaskDraft.DueMode.entries.associateWith { l10n(TaskL10nKeys.dueMode(it)) }
        MenuPicker(l10n("tasks.field.due"), TaskDraft.DueMode.entries, draft.dueMode, { mode -> edit { resolved(it.withDueMode(mode)) } }) { modes.getValue(it) }
        when (draft.dueMode) {
            TaskDraft.DueMode.none -> {}
            TaskDraft.DueMode.date -> DateRow(l10n("tasks.field.date"), draft.dueDate, { date -> edit { it.copy(dueDate = date) } })
            TaskDraft.DueMode.dateTime -> {
                DateRow(l10n("tasks.field.date"), draft.dueDate, { date -> edit { it.copy(dueDate = date) } })
                TimeRow(l10n("tasks.field.time"), draft.dueTime, { time -> edit { it.copy(dueTime = time) } })
            }
            TaskDraft.DueMode.nextLesson -> draft.nextLesson?.let { lesson ->
                val date = model.formatter.contextualDate(lesson.date, model.today)
                val start = lesson.startTime
                val text = if (start == null) l10n("tasks.editor.due.nextLesson.when", date)
                else l10n("tasks.editor.due.nextLesson.whenAt", date, model.formatter.time(start))
                Label(text, "calendar.badge.clock")
            }
        }
    }

    Section {
        val priorities = TaskPriority.entries.associateWith { l10n(TaskL10nKeys.priority(it)) }
        MenuPicker(l10n("tasks.field.priority"), TaskPriority.entries, draft.priority, { p -> edit { it.copy(priority = p) } }) { priorities.getValue(it) }
    }
    Section(header = l10n("tasks.field.notes")) {
        TextField(
            draft.notes, { notes -> edit { it.copy(notes = notes) } }, l10n("tasks.field.notes"), Modifier.fillMaxWidth().heightIn(min = 44.dp),
            wraps = true, keepsLineBreaks = true, minLines = 3,
        )
    }

    // Subtasks
    fun addSubtask() {
        if (EditorText.trimmedOrNil(newSubtask) == null) return
        val title = newSubtask
        edit { it.addingSubtask(title, EntityID(UUID.randomUUID())) }
        newSubtask = ""
    }
    Section(headerContent = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l10n("tasks.field.subtasks"), Modifier.weight(1f))
            // "Edit", like the other lists (it also reveals the drag handles).
            if (draft.subtasks.size > 1) Button(l10n(if (reordering) "tasks.editor.subtask.doneReordering" else "editor.common.edit"), { reordering = !reordering })
        }
    }) {
        val row: @Composable (SubtaskDraft) -> Unit = { subtask ->
            SubtaskEditRow(subtask) { changed -> edit { d -> d.copy(subtasks = d.subtasks.map { if (it.id == changed.id) changed else it }) } }
        }
        if (reordering && draft.subtasks.size > 1) {
            ReorderableRows(
                draft.subtasks, { it.id }, editing = true,
                // Our rows give the final index, the draft takes SwiftUI's "in front of" offset.
                onMove = { from, to -> edit { it.movingSubtasks(setOf(from), if (to > from) to + 1 else to) } },
                onDelete = { index -> edit { it.removingSubtasks(setOf(index)) } },
                row = row,
            )
        } else {
            val delete = l10n("system.delete")
            for ((index, subtask) in draft.subtasks.withIndex()) key(subtask.id) {
                SwipeActions(
                    trailing = listOf(SwipeAction(delete, "trash", Color.red) { edit { it.removingSubtasks(setOf(index)) } }),
                    trailingFullSwipe = true, padded = true,
                ) { row(subtask) }
            }
        }
        val newTitle = l10n("tasks.editor.subtask.new")
        LabeledContent(newTitle) {
            TextField(
                newSubtask, { newSubtask = it }, newTitle, Modifier.fillMaxWidth(), align = TextAlign.End,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), onSubmit = ::addSubtask,
            )
        }
        ButtonRow(l10n("tasks.editor.subtask.add"), ::addSubtask, icon = "plus.circle.fill", enabled = EditorText.trimmedOrNil(newSubtask) != null)
    }

    // Repeat
    val repeatIssues = issueFooter(draft.issues.filter { it == TaskDraft.Issue.repeatNeedsDue || it == TaskDraft.Issue.untilBeforeDue })
    val weekdaysNote = draft.repeatMode == TaskDraft.RepeatMode.weekly && draft.repeatWeekdays.isEmpty()
    if (draft.kind != TaskKind.study) Section(footerContent = if (repeatIssues == null && !weekdaysNote) null else ({
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeatIssues?.invoke()
            if (weekdaysNote) Text(l10n("tasks.editor.repeat.weekdaysNote"))
        }
    })) {
        val modes = TaskDraft.RepeatMode.entries.associateWith { l10n(TaskL10nKeys.repeatMode(it)) }
        MenuPicker(l10n("tasks.field.repeat"), TaskDraft.RepeatMode.entries, draft.repeatMode, { mode -> edit { it.withRepeatMode(mode) } }) { modes.getValue(it) }
        draft.repeatMode.frequency?.let { frequency ->
            val every = TaskRepeatSummary.everyText(frequency, draft.repeatInterval, model.renderer).orEmpty()
            fun set(value: Int) = edit { it.copy(repeatInterval = value.coerceIn(1, TaskDraft.maxInterval)) }
            Stepper(
                { set(draft.repeatInterval - 1) }, { set(draft.repeatInterval + 1) },
                canDecrement = draft.repeatInterval > 1, canIncrement = draft.repeatInterval < TaskDraft.maxInterval, valueText = every,
            ) { Text(every) }
            if (draft.repeatMode == TaskDraft.RepeatMode.weekly) {
                WeekdayChips(Weekday.week(startingAt = model.calendarContext.firstWeekday), { it in draft.repeatWeekdays }) { day, on ->
                    edit { if (on != day in it.repeatWeekdays) it.togglingWeekday(day) else it }
                }
            }
            Toggle(l10n("tasks.editor.repeat.until"), draft.hasUntil, { on -> edit { it.copy(hasUntil = on) } })
            if (draft.hasUntil) DateRow(l10n("tasks.editor.repeat.untilDate"), draft.until, { date -> edit { it.copy(until = date) } })
        }
    }

    // A revision session has one choice: a reminder at its start, or none.
    if (draft.kind == TaskKind.study) Section(header = l10n("reminders.override.title")) {
        val context = LocalContext.current
        Toggle(l10n("reminders.override.enabled"), draft.remindsAtSessionStart, { on ->
            edit { it.withReminderAtSessionStart(on) }
            if (on && ReminderSystemState.shouldExplainNotificationPermission(context, model)) onExplain()
        }, Modifier.heightIn(min = 44.dp))
    } else ReminderOverrideSection(
        draft.reminderOverride, { value -> edit { it.copy(reminderOverride = value) } }, ReminderTarget(draft.kind.rawValue), onExplain,
    )
    AttachmentsSection(draft.attachments, { value -> edit { it.copy(attachments = value) } }, draft.taskID, editing = reordering && draft.subtasks.size > 1)
    if (!draft.isNew) {
        Section {
            ButtonRow(l10n("tasks.action.delete"), { confirmingDelete = true }, Modifier.heightIn(min = 44.dp), icon = "trash", destructive = true)
        }
    }
    if (confirmingDelete) {
        ConfirmationDialog(
            l10n("tasks.delete.title"), true, { confirmingDelete = false }, l10n("tasks.delete.message", draft.title),
            listOf(
                AlertAction(l10n("tasks.delete.confirm"), AlertAction.Role.Destructive) {
                    model.apply(DatabaseMutation.delete(draft.taskID))
                    dismiss()
                },
                AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
            ),
        )
    }
}

@Composable
private fun SubtaskEditRow(subtask: SubtaskDraft, onChange: (SubtaskDraft) -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            if (subtask.isDone) "checkmark.circle.fill" else "circle",
            l10n(if (subtask.isDone) "tasks.action.subtask.reopen" else "tasks.action.subtask.complete"),
            { onChange(subtask.copy(isDone = !subtask.isDone)) }, color = if (subtask.isDone) Color.ink else Color.secondary, font = Font.title3,
        )
        TextField(subtask.title, { onChange(subtask.copy(title = it)) }, l10n("tasks.editor.subtask.title"), Modifier.weight(1f), wraps = true)
    }

/** The inline validation messages of a section (icon + text), shown after the first edit or a save attempt. */
private fun issueFooter(issues: List<TaskDraft.Issue>): (@Composable () -> Unit)? = if (issues.isEmpty()) null else ({
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (issue in issues) ValidationMessage(l10n(issue.l10nKey), if (issue == TaskDraft.Issue.titleEmpty) ValidationSeverity.hint else ValidationSeverity.error)
    }
})
