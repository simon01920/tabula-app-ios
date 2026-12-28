package sk.simondev.tabula.tasks

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.editors.EditorScaffold
import sk.simondev.tabula.editors.EditorUnavailableView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.state.AppModel

// The quick-entry sheet behind the Tasks tab's "+" (route `tasks.quick-add`): a focused title, the subject (default: the current
// or next lesson's), the due (Next lesson (date) / Tomorrow / Pick a date…) and the type with a one-line description. "More
// options" opens the full task editor on the same draft. It edits a plain `TaskDraft` through `EditorScaffold`: model,
// validation, save merge and reminder planning are the task editor's; only the defaults live in `TaskQuickEntry`.

@Composable
fun TaskQuickEntrySheet(id: EntityID<TaskItem>) {
    val model = appModel
    val dismiss = LocalDismiss.current
    // Set by "More options": the current draft, now shown in the full editor.
    var expanded by remember { mutableStateOf<TaskDraft?>(null) }
    // Made once: a new draft on every change of the store would replace the baseline.
    val initial = remember(id, model.database == null) { if (model.database == null) null else initialDraft(id, model) }
    if (initial == null) {
        EditorUnavailableView(l10n("tasks.editor.unavailable"))
        return
    }
    EditorScaffold(
        title = l10n("tasks.editor.title.new"),
        initial = initial,
        canSave = { it.canSave },
        save = { draft -> saveTask(draft, model) },
        confirmTitle = l10n("tasks.quickAdd.add"),
    ) { draft, edit -> QuickForm(draft, edit) { expanded = it } }
    // The sheet "grows" into the editor: a large sheet on top; leaving it leaves the quick entry too.
    Sheet(expanded, { expanded = null; dismiss() }) { TaskEditorBody(it, startsDirty = it.title.isNotEmpty()) }
}

private fun initialDraft(id: EntityID<TaskItem>, model: AppModel): TaskDraft {
    val subjectID = TaskSupport.currentOrNextSubject(model)
    return TaskQuickEntry.initialDraft(id, model.today, model.activeTimetable?.id, subjectID, TaskSupport.nextLesson(subjectID, model))
}

@Composable
private fun QuickForm(draft: TaskDraft, edit: ((TaskDraft) -> TaskDraft) -> Unit, onMore: (TaskDraft) -> Unit) {
    val model = appModel
    val titleFocus = remember { FocusRequester() }
    // The user has not chosen the type / the due herself: they follow the subject.
    var followKind by remember { mutableStateOf(true) }
    var followDue by remember { mutableStateOf(true) }
    // The due option picked last; null = what the draft represents.
    var pickedDue by remember { mutableStateOf<QuickDue?>(null) }
    val timetableID = draft.timetableID ?: model.activeTimetable?.id
    val database = model.database
    val subjects = if (timetableID == null || database == null) emptyList() else SubjectOrder.live(database, timetableID, model.formatter.locale)
    val nextLesson = remember(draft.subjectID, database) { TaskSupport.nextLesson(draft.subjectID, model) }
    val options = TaskQuickEntry.options(nextLesson)
    val shownDue = pickedDue?.takeIf { it in options } ?: TaskQuickEntry.choice(draft, model.today)
    LaunchedEffect(Unit) { titleFocus.requestFocus() }

    Section {
        EditorTitleField(
            l10n("tasks.quick.prompt"), draft.title, { title -> edit { it.copy(title = title) } }, singleLine = false,
            missingHint = l10n(TaskDraft.Issue.titleEmpty.l10nKey), focus = titleFocus,
        )
    }
    Section {
        val none = l10n("tasks.subject.none")
        LongValuePicker(l10n("tasks.field.subject"), listOf<EntityID<Subject>?>(null) + subjects.map { it.id }, draft.subjectID, { id ->
            val lesson = TaskSupport.nextLesson(id, model)
            edit { it.quickChoosingSubject(id, lesson, model.today, followKind, followDue) }
            if (followDue) pickedDue = null
        }) { id -> subjects.firstOrNull { it.id == id }?.name ?: none }
        val tomorrow = l10n("tasks.quickAdd.due.tomorrow")
        val pick = l10n("tasks.quick.due.pick")
        val next = nextLesson?.let { l10n("tasks.quick.due.nextLesson", model.formatter.date(it.date, sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle.weekdayDayMonth)) }.orEmpty()
        MenuPicker(l10n("tasks.field.due"), options, shownDue, { choice ->
            followDue = false
            pickedDue = choice
            edit { it.quickApplying(choice, nextLesson, model.today) }
        }) { option ->
            when (option) {
                QuickDue.nextLesson -> next
                QuickDue.tomorrow -> tomorrow
                QuickDue.date -> pick
            }
        }
        if (shownDue == QuickDue.date) DateRow(l10n("tasks.field.date"), draft.dueDate, { date -> edit { it.copy(dueDate = date) } })
    }
    Section(header = l10n("tasks.field.kind"), footer = TaskL10nKeys.kindHint(draft.kind)?.let { l10n(it) }) {
        val titles = TaskQuickEntry.kinds.associateWith { kind -> TaskL10nKeys.kind(kind)?.let { l10n(it) } ?: kind.rawValue }
        AdaptiveSegmentedPicker(l10n("tasks.field.kind"), TaskQuickEntry.kinds, draft.kind, { kind ->
            followKind = false
            edit { it.quickChoosingKind(kind, nextLesson, model.today, followDue) }
            if (followDue) pickedDue = null
        }) { titles.getValue(it) }
    }
    Section {
        ButtonRow(l10n("tasks.quick.more"), { onMore(draft) }, Modifier.heightIn(min = 44.dp))
    }
}
