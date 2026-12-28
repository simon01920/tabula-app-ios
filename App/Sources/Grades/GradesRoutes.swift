// Launch routes of the grades (STUDENT_TOOLS "Screenshot routes"). Id prefix `grades`.
//   grades           → the Exams tab with the Grades page open
//   grades.subject   → the first subject with grades
//   grades.editor    → sheet: the editor for that subject's newest grade (a new grade when the seed has none)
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
        ]
    }
}

/// The first subject with grades of the active timetable.
@MainActor
private func sampleSubject(in model: AppModel) -> (subject: Subject, period: GradePeriod)? {
    guard let database = model.database, let timetable = model.activeTimetable else { return nil }
    let grades = GradesModel.make(database: database, timetableID: timetable.id, today: model.today, renderer: model.renderer)
    guard let id = grades.rows.first?.id, let subject = database.subjects.first(where: { $0.id == id }) else { return nil }
    return (subject, grades.period)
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
