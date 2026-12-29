// Launch routes of the photo import (Phase 9 I2), all as sheets over the Timetable tab:
//   import.capture            the source choices
//   import.calendar-link      the calendar link page
//   import.calendar-preview   DEBUG: the import preview of a fixture calendar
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
            AppRoute("import.probe-root", .sheet(over: .timetable)) { LinkProbe(pushed: false) },
            AppRoute("import.probe-push", .sheet(over: .timetable)) { LinkProbe() },
            AppRoute("import.probe-late", .sheet(over: .timetable)) { LinkProbe(delay: 1) },
            AppRoute("import.probe-prompt", .sheet(over: .timetable)) { LinkProbe(prompt: "https://") },
            AppRoute("import.probe-plain", .sheet(over: .timetable)) { LinkProbe(types: false) },
            AppRoute("import.probe-nopaste", .sheet(over: .timetable)) { LinkProbe(paste: false) },
            AppRoute("import.probe-real-late", .sheet(over: .timetable)) { PhotoImportView(lateLink: true) },
            AppRoute("import.calendar-preview", .sheet(over: .timetable)) { CalendarPreviewRouteView() },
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
