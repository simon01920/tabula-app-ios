package sk.simondev.tabula.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeTask
import sk.simondev.tabula.logic.tasks.TaskDetailModel
import sk.simondev.tabula.logic.tasks.TaskEdits
import sk.simondev.tabula.logic.tasks.TaskL10nKeys
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.SubjectBadge

// Read-only task detail (route `tasks.detail`, also the notification deep-link target): title and completion control, subject,
// kind, due date, priority, repetition, notes, subtasks that can be checked inline, an attachment count, and the actions
// Complete / Reopen, Edit and Delete. Empty fields are absent, never placeholders. If the task disappears the sheet closes.

/** Set when a detail is the split view's detail column: no Close button, and the tab presents the editor. */
class DetailPane(val close: () -> Unit, val edit: () -> Unit)

@Composable
fun TaskDetailView(taskID: EntityID<TaskItem>, pane: DetailPane? = null) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var editing by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val task = model.database?.tasks?.firstOrNull { it.id == taskID && !it.isDeleted }
    val leave = { if (pane != null) pane.close() else dismiss() }
    // Deleted in the editor above (or on another device) while the detail is open: close it.
    var existed by remember { mutableStateOf(task != null) }
    LaunchedEffect(task == null, editing) {
        if (task != null) existed = true
        else if (existed && !editing) leave()
    }

    NavigationStack {
        NavigationPage(
            l10n("tasks.detail.title"),
            leading = if (pane == null) ({ SheetCloseButton(dismiss) }) else null,
            trailing = if (task != null) ({
                ToolbarButton(null, l10n("tasks.action.edit"), { if (pane != null) pane.edit() else editing = true })
            }) else null,
        ) {
            if (task == null) ContentUnavailableView(l10n("tasks.detail.missing"), "questionmark.square.dashed")
            else DetailList(task) { confirmingDelete = true }
        }
    }
    Sheet(editing, { editing = false }) { TaskEditorView(TaskEditorMode.Edit(taskID)) }
    TaskDeleteDialog(if (confirmingDelete) task else null, { confirmingDelete = false }) {
        model.apply(DatabaseMutation.delete(it.id))
        leave()
    }
}

@Composable
private fun DetailList(task: TaskItem, onDelete: () -> Unit) {
    val model = appModel
    val subjects = model.database?.subjects.orEmpty().filter { !it.isDeleted }.asReversed().associateBy { it.id }
    val detail = TaskDetailModel.of(task, subjects, model.calendarContext.local(from = model.now))
    val row = detail.row
    fun toggle() {
        if (task.isCompleted) model.apply(DatabaseMutation.upsert(TaskEdits.reopened(task)))
        else model.apply(DatabaseMutation.completeTask(task.id, model.now))
    }
    Form {
        Section {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                TaskCompletionControl(row.isCompleted, ::toggle)
                Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
                    Text(row.title, font = Font.title3.semibold(), color = if (row.isCompleted) Color.secondary else Color.primary, strikethrough = row.isCompleted)
                    row.subject?.let { subject ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SubjectBadge(subject, size = 24.dp)
                            Text(subject.name, font = Font.subheadline, color = Color.secondary)
                        }
                    }
                    if (row.isCompleted) Label(l10n("tasks.detail.completed"), "checkmark.circle.fill", font = Font.subheadline, color = Color.secondary)
                }
            }
        }
        Section {
            LabeledContent(l10n("tasks.field.kind"), detail.kindKey?.let { model.renderer.string(it) } ?: detail.kindRawValue)
            row.due?.let { due ->
                LabeledContent(l10n("tasks.field.due")) {
                    // Only an overdue due is correction red, with its icon.
                    if (row.isOverdue) Label(due.text(model.renderer), AppSymbol.overdue, color = Color.correction)
                    else Text(due.text(model.renderer), color = Color.secondary)
                }
            }
            detail.linkedLessonDate?.let { date ->
                Label(l10n("tasks.detail.linkedLesson", model.formatter.contextualDate(date, model.today)), "calendar.badge.clock")
            }
            if (row.priority != TaskPriority.normal) LabeledContent(l10n("tasks.field.priority"), l10n(TaskL10nKeys.priority(row.priority)))
            detail.repeatSummary?.let { summary ->
                LabeledContent(l10n("tasks.field.repeat"), summary.line(model.renderer))
                summary.untilText(model.renderer)?.let { Text(it) }
            }
            if (row.attachmentCount > 0) Label(l10n("tasks.detail.attachments", row.attachmentCount), "paperclip")
        }
        detail.notes?.let { notes -> Section(header = l10n("tasks.field.notes")) { Text(notes) } }
        if (detail.subtasks.isNotEmpty()) {
            val title = l10n("tasks.field.subtasks")
            val spoken = l10n("a11y.task.subtasks", row.subtasksDone, row.subtasksTotal)
            Section(headerContent = {
                // "2 of 5 subtasks complete" for TalkBack; the visible "2/5" is the short form of the same fact.
                Row(Modifier.clearAndSetSemantics { contentDescription = title; stateDescription = spoken; heading() }) {
                    Text(title, Modifier.weight(1f))
                    Text(l10n("tasks.row.subtasks", row.subtasksDone, row.subtasksTotal))
                }
            }) {
                for (subtask in detail.subtasks) SubtaskCheckRow(subtask) {
                    TaskEdits.togglingSubtask(subtask.id, task, model.now)?.let { model.apply(DatabaseMutation.upsert(it)) }
                }
            }
        }
        Section {
            ButtonRow(
                l10n(if (task.isCompleted) "tasks.action.reopen" else "tasks.action.complete"), ::toggle,
                Modifier.heightIn(min = 44.dp), icon = if (task.isCompleted) "arrow.uturn.backward.circle" else "checkmark.circle.fill",
            )
            ButtonRow(l10n("tasks.action.delete"), onDelete, Modifier.heightIn(min = 44.dp), icon = "trash", destructive = true)
        }
    }
}

/** One checkable subtask line (the check shape differs between states). */
@Composable
private fun SubtaskCheckRow(subtask: Subtask, action: () -> Unit) {
    val done = subtask.completedAt != null
    val state = l10n(if (done) "tasks.a11y.subtask.done" else "tasks.a11y.subtask.open")
    TapRow(action, Modifier.clearAndSetSemantics { contentDescription = subtask.title; stateDescription = state; role = Role.Button; onClick { action(); true } }) {
        Row(Modifier.heightIn(min = 44.dp).wrapContentHeight(), Arrangement.spacedBy(10.dp), Alignment.Top) {
            Icon(if (done) "checkmark.circle.fill" else "circle", font = Font.title3, color = if (done) Color.ink else Color.secondary)
            Text(subtask.title, color = if (done) Color.secondary else Color.primary, strikethrough = done)
        }
    }
}
