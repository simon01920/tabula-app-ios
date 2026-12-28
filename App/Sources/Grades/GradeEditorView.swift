// The grade editor (STUDENT_TOOLS §5): subject, name, grade, weight, date. Cancel / Save with the discard confirmation come
// from `EditorScaffold`. Logic and validation: `GradeDraft` (TimetableUI, Linux-tested); decimal comma and point both work.
import SwiftUI
import TimetableCore
import TimetableUI

/// What the grade editor opens on.
enum GradeEditorTarget: Hashable {
    /// A new grade, optionally for a subject or a finished exam.
    case new(subject: Subject.ID?, exam: Exam.ID?)
    case existing(Grade.ID)
}

struct GradeEditorView: View {
    let target: GradeEditorTarget
    @Environment(AppModel.self) private var model
    @State private var newID = Grade.ID(UUID())

    var body: some View {
        if let draft = makeDraft() {
            EditorScaffold(
                titleKey: draft.isNew ? "grades.editor.title.new" : "grades.editor.title.edit",
                initial: draft,
                canSave: { $0.canSave },
                save: { draft in
                    let stored = model.database?.grades.first { $0.id == draft.gradeID }
                    switch draft.gradeForSave(stored: stored) {
                    case nil: return nil
                    case .deletedMeanwhile?: return .failed(.notFound(.grade, draft.gradeID.uuid))
                    case .save(let grade)?: return model.apply(.upsert(grade), origin: .userSave)
                    }
                },
                content: { GradeFormContent(draft: $0) })
        } else {
            EditorUnavailableView(messageKey: "grades.editor.unavailable")
        }
    }

    private func makeDraft() -> GradeDraft? {
        guard let database = model.database else { return nil }
        switch target {
        case .existing(let id):
            guard let grade = database.grades.first(where: { $0.id == id && !$0.isDeleted }) else { return nil }
            return GradeDraft(grade: grade, formatter: model.formatter)
        case .new(let subjectID, let examID):
            let exam = examID.flatMap { id in database.exams.first { $0.id == id && !$0.isDeleted } }
            let subject = (subjectID ?? exam?.subjectID).flatMap { id in
                database.subjects.first { $0.id == id && !$0.isDeleted }
            }
            return GradeDraft(newOn: model.today, subject: subject, exam: exam, id: newID)
        }
    }
}

private struct GradeFormContent: View {
    @Binding var draft: GradeDraft
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var confirmingDelete = false

    private var subjects: [Subject] {
        let timetableID = draft.timetableID ?? model.activeTimetable?.id
        let candidates = (model.database?.subjects ?? []).filter {
            !$0.isDeleted && ($0.timetableID == timetableID || $0.id == draft.subjectID)
        }
        return SubjectOrder.sorted(candidates, timetableOrder: [timetableID].compactMap { $0 } + model.timetables.map(\.id),
                                   locale: model.formatter.locale)
    }

    var body: some View {
        let subjects = subjects
        Section {
            Picker(selection: Binding(get: { draft.subjectID }, set: { id in
                if let subject = subjects.first(where: { $0.id == id }) { draft.setSubject(subject) }
            })) {
                // Only until a subject is chosen: the draft cannot go back to none.
                if draft.subjectID == nil { Text("grades.editor.subject.none").tag(Subject.ID?.none) }
                ForEach(subjects) { Text(verbatim: $0.name).tag(Subject.ID?.some($0.id)) }
            } label: {
                Text("grades.editor.subject")
            }
            .longValuePicker()
            EditorHintField(promptKey: "grades.editor.name.prompt", labelKey: "grades.editor.name", text: $draft.title)
        } footer: {
            if draft.issues.contains(.noSubject) {
                ValidationMessage(key: GradeDraft.Issue.noSubject.l10nKey, severity: .hint)
            }
        }
        Section {
            LabeledTextField(titleKey: "grades.editor.value", text: $draft.valueText)
                .keyboardType(.decimalPad)
            LabeledTextField(titleKey: "grades.editor.weight", text: $draft.weightText)
                .keyboardType(.decimalPad)
            DateRow(titleKey: "grades.editor.date", date: $draft.date)
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                if draft.issues.contains(.value) {
                    ValidationMessage(key: GradeDraft.Issue.value.l10nKey,
                                      severity: draft.valueText.isEmpty ? .hint : .error)
                }
                if draft.issues.contains(.weight) {
                    ValidationMessage(key: GradeDraft.Issue.weight.l10nKey)
                }
                Text("grades.editor.weight.footer")
            }
        }
        if !draft.isNew {
            Section {
                Button(role: .destructive) { confirmingDelete = true } label: {
                    Text("grades.editor.delete").frame(maxWidth: .infinity, minHeight: 44)
                }
                .confirmationDialog("grades.editor.delete.title", isPresented: $confirmingDelete, titleVisibility: .visible) {
                    Button("editor.common.delete", role: .destructive) {
                        if case .applied = model.apply(.delete(draft.gradeID)) { dismiss() }
                    }
                    Button("editor.common.cancel", role: .cancel) {}
                }
            }
        }
    }
}
