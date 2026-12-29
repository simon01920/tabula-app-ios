package sk.simondev.tabula.grades

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.EditorSaveMerge
import sk.simondev.tabula.logic.editors.ValidationSeverity
import sk.simondev.tabula.logic.grades.GradeDraft
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import java.util.UUID

// The grade editor: subject, name, grade, weight, date. Cancel / Save with the discard confirmation come from `EditorScaffold`.
// Logic and validation: `GradeDraft`; decimal comma and point both work.

/** What the grade editor opens on. */
sealed interface GradeEditorTarget {
    /** A new grade, optionally for a subject or a finished exam. */
    data class New(val subject: EntityID<Subject>? = null, val exam: EntityID<Exam>? = null) : GradeEditorTarget
    data class Existing(val id: EntityID<Grade>) : GradeEditorTarget
}

@Composable
fun GradeEditorView(target: GradeEditorTarget) {
    val model = appModel
    // Made once: a later change of the store must not replace what the user is editing.
    val initial = remember(target, model.database == null) { makeDraft(target, model) }
    if (initial == null) EditorUnavailableView(l10n("grades.editor.unavailable"))
    else EditorScaffold(
        title = l10n(if (initial.isNew) "grades.editor.title.new" else "grades.editor.title.edit"),
        initial = initial,
        canSave = { it.canSave },
        save = { draft ->
            when (val merged = draft.gradeForSave(model.database?.grades?.firstOrNull { it.id == draft.gradeID })) {
                null -> null
                EditorSaveMerge.DeletedMeanwhile -> ApplyResult.Failed(MutationError.NotFound(EntityType.grade, draft.gradeID.uuid))
                is EditorSaveMerge.Save -> model.apply(DatabaseMutation.upsert(merged.entity), ApplyOrigin.userSave)
            }
        },
    ) { draft, edit -> GradeFormContent(draft, edit) }
}

private fun makeDraft(target: GradeEditorTarget, model: AppModel): GradeDraft? {
    val database = model.database ?: return null
    return when (target) {
        is GradeEditorTarget.Existing -> database.grades.firstOrNull { it.id == target.id && !it.isDeleted }?.let { GradeDraft.of(it, model.formatter) }
        is GradeEditorTarget.New -> {
            val exam = database.exams.firstOrNull { it.id == target.exam && !it.isDeleted }
            val subjectID = target.subject ?: exam?.subjectID
            val subject = database.subjects.firstOrNull { it.id == subjectID && !it.isDeleted }
            GradeDraft.new(model.today, subject, exam, EntityID(UUID.randomUUID()))
        }
    }
}

@Composable
private fun GradeFormContent(draft: GradeDraft, edit: ((GradeDraft) -> GradeDraft) -> Unit) {
    val model = appModel
    val dismiss = LocalDismiss.current
    var confirmingDelete by remember { mutableStateOf(false) }
    val timetableID = draft.timetableID ?: model.activeTimetable?.id
    val subjects = SubjectOrder.sorted(
        model.database?.subjects.orEmpty().filter { !it.isDeleted && (it.timetableID == timetableID || it.id == draft.subjectID) },
        listOfNotNull(timetableID) + model.timetables.map { it.id }, model.formatter.locale,
    )
    val none = l10n("grades.editor.subject.none")
    Section(footerContent = if (GradeDraft.Issue.noSubject !in draft.issues) null else ({
        ValidationMessage(l10n(GradeDraft.Issue.noSubject.l10nKey), ValidationSeverity.hint)
    })) {
        // "None" only until a subject is chosen: the draft cannot go back to it.
        val options = (if (draft.subjectID == null) listOf<EntityID<Subject>?>(null) else emptyList()) + subjects.map { it.id }
        LongValuePicker(l10n("grades.editor.subject"), options, draft.subjectID, { id ->
            subjects.firstOrNull { it.id == id }?.let { subject -> edit { it.withSubject(subject) } }
        }) { id -> subjects.firstOrNull { it.id == id }?.name ?: none }
        EditorHintField(l10n("grades.editor.name.prompt"), l10n("grades.editor.name"), draft.title, { title -> edit { it.copy(title = title) } })
    }
    val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done)
    Section(footerContent = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (GradeDraft.Issue.value in draft.issues) ValidationMessage(
                l10n(GradeDraft.Issue.value.l10nKey), if (draft.valueText.isEmpty()) ValidationSeverity.hint else ValidationSeverity.error,
            )
            if (GradeDraft.Issue.weight in draft.issues) ValidationMessage(l10n(GradeDraft.Issue.weight.l10nKey))
            Text(l10n("grades.editor.weight.footer"))
        }
    }) {
        LabeledTextField(l10n("grades.editor.value"), draft.valueText, { text -> edit { it.copy(valueText = text) } }, keyboard = decimal)
        LabeledTextField(l10n("grades.editor.weight"), draft.weightText, { text -> edit { it.copy(weightText = text) } }, keyboard = decimal)
        DateRow(l10n("grades.editor.date"), draft.date, { date -> edit { it.copy(date = date) } })
    }
    if (!draft.isNew) Section { DestructiveRow(l10n("grades.editor.delete")) { confirmingDelete = true } }
    if (confirmingDelete) ConfirmationDialog(
        l10n("grades.editor.delete.title"), true, { confirmingDelete = false }, null,
        listOf(
            AlertAction(l10n("editor.common.delete"), AlertAction.Role.Destructive) {
                if (model.apply(DatabaseMutation.delete(draft.gradeID)) is ApplyResult.Applied) dismiss()
            },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}
