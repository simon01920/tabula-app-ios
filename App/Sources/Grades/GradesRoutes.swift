// Launch routes of the grades (STUDENT_TOOLS "Screenshot routes"). Id prefix `grades`.
//   grades           → the Exams tab with the Grades page open
//   grades.subject   → the subject with the most grades (the first of them)
//   grades.editor    → sheet: the editor for that subject's newest grade (a new grade when the seed has none)
//   grades.subject-editor → sheet: that subject's editor (the credits row is its last section before Delete)
// The seeds `secondary` and `university` have grades.
import SwiftUI
import TimetableCore
import TimetableUI

enum GradesRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        [
            AppRoute("grades", .tabRoot(.exams)) { ExamsRootView(initialPath: [.grades]) },
            AppRoute("grades.subject", .tabRoot(.exams)) { GradeSubjectRouteView() },
            AppRoute("grades.editor", .sheet(over: .exams)) { GradeEditorRouteView() },
            AppRoute("grades.subject-editor", .sheet(over: .exams)) { GradeSubjectEditorRouteView() },
        ]
    }
}

/// The subject of the active timetable with the most grades in the shown period (the first of them).
@MainActor
private func sampleSubject(in model: AppModel) -> (subject: Subject, period: GradePeriod)? {
    guard let database = model.database, let timetable = model.activeTimetable else { return nil }
    let grades = GradesModel.make(database: database, timetableID: timetable.id, today: model.today, renderer: model.renderer)
    let samples = grades.rows.compactMap { row in database.subjects.first { $0.id == row.id } }.map { subject in
        (subject: subject, count: SubjectGradesModel.make(database: database, subject: subject, period: grades.period,
                                                          today: model.today, renderer: model.renderer).rows.count)
    }
    guard let most = samples.map(\.count).max(), let sample = samples.first(where: { $0.count == most }) else { return nil }
    return (sample.subject, grades.period)
}

private struct GradeSubjectRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let sample = sampleSubject(in: model) {
            ExamsRootView(initialPath: [.grades, .gradeSubject(sample.subject.id, sample.period)])
        } else {
            ExamsRootView(initialPath: [.grades])
        }
    }
}

private struct GradeEditorRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let database = model.database, let sample = sampleSubject(in: model),
           let grade = SubjectGradesModel.make(database: database, subject: sample.subject, period: sample.period,
                                               today: model.today, renderer: model.renderer).rows.first {
            GradeEditorView(target: .existing(grade.id))
        } else {
            GradeEditorView(target: .new(subject: nil, exam: nil))
        }
    }
}

private struct GradeSubjectEditorRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        SubjectEditorView(subjectID: sampleSubject(in: model)?.subject.id)
    }
}
