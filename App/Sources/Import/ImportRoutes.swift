// Launch routes of the photo import (Phase 9 I2), all as sheets over the Timetable tab:
//   import.capture            the source choices
//   import.calendar-link      the calendar link page
//   import.calendar-preview   DEBUG: the import preview of a fixture calendar
//   import.calendar-exams     DEBUG: the same with one-time events (exams, a "zápočet", a lecture, an exam day)
//   import.processing         DEBUG: the fixture picture, "Finding the table" running
//   import.review             DEBUG: the parsed Slovak aSc fixture, scrolled to the grid
//   import.review-questions   DEBUG: the same, at the top (counts and Questions)
//   import.review-week        DEBUG: a university week whose lessons keep their own, overlapping times
//   import.edit               DEBUG: the lesson editor on a double lesson of the aSc fixture
// `settings.import-model` is in SettingsRoutes. Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI

enum ImportRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        var routes = [
            AppRoute("import.capture", .sheet(over: .timetable)) { PhotoImportView() },
            AppRoute("import.calendar-link", .sheet(over: .timetable)) { PhotoImportView(enteringLink: true) },
        ]
        #if DEBUG
        routes += [
            AppRoute("import.calendar-preview", .sheet(over: .timetable)) { CalendarPreviewRouteView() },
            AppRoute("import.calendar-exams", .sheet(over: .timetable)) { CalendarPreviewRouteView(fixture: StudentToolsFixtures.examCalendar) },
            AppRoute("import.processing", .sheet(over: .timetable)) {
                PhotoImportView(flow: ImportFixtures.model(stage: .processing, step: .finding))
            },
            AppRoute("import.review", .sheet(over: .timetable)) {
                PhotoImportView(flow: ImportFixtures.model(stage: .review, anchor: "grid"))
            },
            AppRoute("import.review-questions", .sheet(over: .timetable)) {
                PhotoImportView(flow: ImportFixtures.model(stage: .review))
            },
            AppRoute("import.review-week", .sheet(over: .timetable)) {
                PhotoImportView(flow: ImportFixtures.week)
            },
            AppRoute("import.edit", .sheet(over: .timetable)) {
                ImportLessonEditor(lesson: ImportFixtures.review.lessons.first { $0.subject == "SAL" && $0.span == 2 } ?? ImportFixtures.review.lessons[0],
                                   periods: ImportFixtures.review.periods, identicalCount: 1) { _ in }
            },
        ]
        #endif
        return routes
    }
}
