package sk.simondev.tabula.exams

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.editors.EditorScaffold
import sk.simondev.tabula.editors.EditorUnavailableView
import sk.simondev.tabula.editors.TimeRow
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.EditorSaveMerge
import sk.simondev.tabula.logic.editors.EditorStoreMerge
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.logic.state.deleteExam
import sk.simondev.tabula.logic.state.saveExam
import sk.simondev.tabula.reminders.ReminderOverrideSection
import sk.simondev.tabula.reminders.ReminderPermissionSheetHost
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import java.util.UUID

// The exam editor (routes `exams.editor`, `exams.editor-new`): subject, title, type, date, when (during a lesson / custom time /
// all day), topics, more details (room, building, notes), the per-exam reminder override and delete. Cancel / Save with a discard
// confirmation come from `EditorScaffold`.

@Composable
fun ExamEditorView(target: ExamEditorTarget) {
    val model = appModel
    val newID = remember { EntityID<Exam>(UUID.randomUUID()) }
    val initial = remember(target, model.database == null) { makeDraft(target, newID, model) }
    if (initial == null) {
        EditorUnavailableView(l10n("exams.editor.unavailable"))
        return
    }
    var showsReminderExplainer by remember { mutableStateOf(false) }
    EditorScaffold(
        title = l10n(if (initial.isNew) "exams.editor.title.new" else "exams.editor.title.edit"),
        initial = initial,
        canSave = { it.canSave },
        save = { draft -> saveExam(draft, model) },
        presentations = { _, _ -> ReminderPermissionSheetHost(showsReminderExplainer) { showsReminderExplainer = false } },
    ) { draft, edit -> ExamFormContent(draft, edit) { showsReminderExplainer = true } }
}

/**
 * The draft with its "When" mode already matched to the lessons of the date, so opening the editor is not an edit (an
 * appear-time write would switch validation errors on).
 */
private fun makeDraft(target: ExamEditorTarget, newID: EntityID<Exam>, model: AppModel): ExamDraft? {
    val database = model.database ?: return null
    val draft = when (target) {
        is ExamEditorTarget.Existing -> ExamDraft.of(database.exams.firstOrNull { it.id == target.id && !it.isDeleted } ?: return null)
        ExamEditorTarget.New -> ExamDraft.new(newID, model.today, model.activeTimetable?.id)
    }
    val resolver = (draft.timetableID ?: model.activeTimetable?.id)?.let(model::resolver) ?: return draft
    return draft.syncingTimeMode(ExamLessonChoice.choices(resolver.day(draft.date).entries))
}

/** Merged with the exam as stored NOW: a "Mark as Done" meanwhile is kept, a deletion meanwhile is not undone. */
private fun saveExam(draft: ExamDraft, model: AppModel): ApplyResult? {
    val edited = draft.makeExam() ?: return null
    val stored = model.database?.exams?.firstOrNull { it.id == draft.examID }
    return when (val merged = EditorStoreMerge.exam(edited, draft.openedCompletedAt, stored, draft.isNew)) {
        is EditorSaveMerge.Save -> model.apply(DatabaseMutation.saveExam(merged.entity), ApplyOrigin.userSave)
        EditorSaveMerge.DeletedMeanwhile -> ApplyResult.Failed(MutationError.NotFound(EntityType.exam, draft.examID.uuid))
    }
}

@Composable
private fun ExamFormContent(draft: ExamDraft, edit: ((ExamDraft) -> ExamDraft) -> Unit, onExplain: () -> Unit) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var confirmingDelete by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }
    var reordering by remember { mutableStateOf(false) }
    // null = not toggled by the user: open when the exam already has a room, building or notes.
    var detailsExpanded by remember { mutableStateOf<Boolean?>(null) }
    val texts = ExamTexts(model.renderer)
    val timetableID = draft.timetableID ?: model.activeTimetable?.id
    // The lessons of the exam's date in its timetable: what "During a lesson" can pick from.
    val choices = remember(timetableID, draft.date, model.resolvers) {
        timetableID?.let(model::resolver)?.let { ExamLessonChoice.choices(it.day(draft.date).entries) }.orEmpty()
    }
    LaunchedEffect(draft.date) {
        val synced = draft.syncingTimeMode(choices)
        if (synced.timeMode != draft.timeMode || synced.chosenLessonID != draft.chosenLessonID) edit { it.syncingTimeMode(choices) }
    }
    val subjects = SubjectOrder.sorted(
        model.database?.subjects.orEmpty().filter { !it.isDeleted && (it.timetableID == timetableID || it.id == draft.subjectID) },
        listOfNotNull(timetableID) + model.timetables.map { it.id }, model.formatter.locale,
    )

    Section {
        val none = l10n("exams.editor.subject.none")
        val names = subjects.associate { subject ->
            val symbol = subject.symbol
            subject.id to if (symbol is SubjectSymbol.Emoji) l10n("editor.subject.emojiName", symbol.value, subject.name) else subject.name
        }
        LongValuePicker(l10n("exams.editor.subject"), listOf<EntityID<Subject>?>(null) + subjects.map { it.id }, draft.subjectID, { id ->
            edit { it.copy(subjectID = id) }
        }) { id -> names[id] ?: none }
        EditorTitleField(
            l10n("exams.editor.name.prompt"), draft.title, { title -> edit { it.copy(title = title) } },
            missingHint = l10n(ExamDraft.Issue.noTitle.l10nKey),
        )
        val kinds = draft.kindChoices
        val kindTitles = kinds.associate { it.rawValue to texts.kind(it) }
        MenuPicker(l10n("exams.editor.kind"), kinds.map { it.rawValue }, draft.kindRaw, { raw -> edit { it.copy(kindRaw = raw) } }) { kindTitles[it] ?: it }
        DateRow(l10n("exams.editor.date"), draft.date, { date -> edit { it.copy(date = date) } })
    }

    // "When" = During a lesson / Custom time / All day, mapped onto the stored start and end.
    val noLessons = choices.isEmpty() && draft.timeMode != ExamTimeMode.lesson
    val endError = ExamDraft.Issue.endNotAfterStart in draft.issues
    Section(footerContent = if (!noLessons && !endError) null else ({
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (noLessons) Text(l10n("exams.editor.when.noLessons"))
            // The missing-title hint sits under the title field; this footer keeps the time errors.
            if (endError) ValidationMessage(l10n(ExamDraft.Issue.endNotAfterStart.l10nKey))
        }
    })) {
        val modes = draft.availableTimeModes(choices)
        val modeTitles = modes.associateWith { l10n(it.l10nKey) }
        MenuPicker(l10n("exams.editor.when"), modes, draft.timeMode, { mode -> edit { it.withTimeMode(mode, choices) } }) { modeTitles[it].orEmpty() }
        when (draft.timeMode) {
            ExamTimeMode.lesson -> {
                val lessonTitles = choices.associate { it.id to l10n("editor.period.withTimes", it.subject.name, model.formatter.timeRange(it.start, it.end)) }
                LongValuePicker(l10n("exams.editor.when.lessonPick"), choices.map { it.id as OccurrenceID? }, draft.chosenLessonID, { id ->
                    choices.firstOrNull { it.id == id }?.let { choice -> edit { it.choosingLesson(choice) } }
                }) { lessonTitles[it].orEmpty() }
            }
            ExamTimeMode.custom -> {
                TimeRow(l10n("exams.editor.start"), draft.start, { time -> edit { it.copy(start = time) } })
                Toggle(l10n("exams.editor.hasEnd"), draft.hasEnd, { on -> edit { it.withHasEnd(on) } })
                if (draft.hasEnd) TimeRow(l10n("exams.editor.end"), draft.end, { time -> edit { it.copy(end = time) } })
            }
            ExamTimeMode.allDay -> {}
        }
    }

    // Swipe to delete, and "Edit" for the drag handles (no permanent edit mode).
    Section(headerContent = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l10n("exams.editor.topics"), Modifier.weight(1f))
            if (draft.topics.size > 1) Button(l10n(if (reordering) "tasks.editor.subtask.doneReordering" else "editor.common.edit"), { reordering = !reordering })
        }
    }) {
        val label = l10n("exams.editor.topic")
        val row: @Composable (ExamDraft.Topic) -> Unit = { topic ->
            TextField(
                topic.text, { text -> edit { d -> d.copy(topics = d.topics.map { if (it.id == topic.id) it.copy(text = text) else it }) } }, label,
                Modifier.fillMaxWidth().heightIn(min = 44.dp).wrapContentHeight(),
            )
        }
        if (reordering && draft.topics.size > 1) {
            ReorderableRows(
                draft.topics, { it.id }, editing = true,
                onMove = { from, to -> edit { it.movingTopics(setOf(from), if (to > from) to + 1 else to) } },
                onDelete = { index -> edit { it.removingTopics(setOf(index)) } },
                row = row,
            )
        } else {
            val delete = l10n("system.delete")
            for ((index, topic) in draft.topics.withIndex()) key(topic.id) {
                SwipeActions(
                    trailing = listOf(SwipeAction(delete, "trash", Color.red) { edit { it.removingTopics(setOf(index)) } }),
                    trailingFullSwipe = true, padded = true,
                ) { row(topic) }
            }
        }
        ButtonRow(l10n("exams.editor.topics.add"), { edit { it.addingTopic() } }, icon = "plus.circle.fill")
    }

    // Room, building and notes are always offered, under "More details" (open when they have content).
    Section {
        val hasDetails = listOf(draft.room, draft.building, draft.notes).any { EditorText.trimmedOrNil(it) != null }
        DisclosureGroup(detailsExpanded ?: hasDetails, { detailsExpanded = it }, { Text(l10n("exams.editor.moreDetails")) }) {
            LabeledTextField(l10n("exams.editor.room"), draft.room, { text -> edit { it.copy(room = text) } })
            LabeledTextField(l10n("exams.editor.building"), draft.building, { text -> edit { it.copy(building = text) } })
            LabeledTextField(l10n("exams.editor.notes"), draft.notes, { text -> edit { it.copy(notes = text) } }, keepsLineBreaks = true)
        }
    }

    ReminderOverrideSection(draft.reminderOverride, { value -> edit { it.copy(reminderOverride = value) } }, ReminderTarget.exam, onExplain)

    if (!draft.isNew) {
        Section(footerContent = if (deleteFailed) ({ Text(l10n("editor.error.failed"), color = Color.red) }) else null) {
            ButtonRow(l10n("exams.editor.delete"), { confirmingDelete = true }, Modifier.heightIn(min = 44.dp), destructive = true, centered = true)
        }
    }
    val sessions = model.database?.let { StudySessions.open(draft.examID, it).size } ?: 0
    ConfirmationDialog(
        l10n("exams.editor.delete.title"), confirmingDelete, { confirmingDelete = false },
        if (sessions > 0) model.renderer.format("editor.impact.sessions", sessions) else null,
        listOf(
            AlertAction(l10n("exams.editor.delete.confirm"), AlertAction.Role.Destructive) {
                if (model.apply(DatabaseMutation.deleteExam(draft.examID)) is ApplyResult.Applied) dismiss() else deleteFailed = true
            },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}
