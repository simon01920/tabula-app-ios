// Launch routes of absence tracking (A2). Settings › Absences is `settings.absences` (SettingsRoutes) and the lesson
// detail of a marked occurrence is `timetable.lesson-absent` (TimetableRoutes); this provider owns
//   absences.summary      → a course page (the most urgent course of the active timetable), pushed in Settings
//   absences.add-missed   → sheet: Add Missed Lesson for that course
// Use with `-TabulaSeed university` (its sample has missed lessons; elsewhere the pages show the course with no
// absences, or the empty state).
import SwiftUI
import TimetableCore
import TimetableUI

enum AbsencesRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        [
            AppRoute("absences.summary", .tabRoot(.settings)) {
                AbsenceSampleRoute { group, timetableID in
                    NavigationStack { AbsenceGroupView(group: group, timetableID: timetableID) }
                }
            },
            AppRoute("absences.add-missed", .sheet(over: .settings)) {
                AbsenceSampleRoute { group, timetableID in AddMissedLessonSheet(group: group, timetableID: timetableID) }
            },
        ]
    }
}

/// Picks the most urgent course of the active timetable for a route.
private struct AbsenceSampleRoute<Content: View>: View {
    @ViewBuilder let content: (AbsenceGroup, Timetable.ID) -> Content
    @Environment(AppModel.self) private var model

    var body: some View {
        if let sample {
            content(sample.0, sample.1)
        } else {
            ContentUnavailableView {
                Label { Text("timetable.route.nothingToShow") } icon: { Image(systemName: "tray") }
            } description: {
                EmptyView()
            } actions: {
                EmptyView()
            }
        }
    }

    private var sample: (AbsenceGroup, Timetable.ID)? {
        guard let database = model.database, let timetable = model.activeTimetable else { return nil }
        let summary = AbsenceCounter.summary(of: timetable.id, in: database, today: model.today,
                                             context: model.calendarContext)
        let subjects = Dictionary(database.subjects.filter { !$0.isDeleted }.map { ($0.id, $0) },
                                  uniquingKeysWith: { first, _ in first })
        return AbsencePresentation.sortedByUrgency(summary.groups, subjects: subjects, locale: model.formatter.locale).first.map { ($0.group, timetable.id) }
    }
}

extension LessonDetailTarget {
    /// The latest marked occurrence of the active timetable (`timetable.lesson-absent`).
    @MainActor static func absentSample(in model: AppModel) -> LessonDetailTarget? {
        guard let database = model.database, let timetable = model.activeTimetable else { return nil }
        let records = database.absences.filter { !$0.isDeleted && $0.timetableID == timetable.id && $0.date <= model.today }
        return records.max { ($0.date, $0.lessonID) < ($1.date, $1.lessonID) }
            .map { LessonDetailTarget(timetableID: timetable.id, lessonID: $0.lessonID, date: $0.date) }
    }
}
