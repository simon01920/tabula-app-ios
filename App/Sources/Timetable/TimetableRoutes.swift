// Launch routes of the Timetable feature (owned by stage B2). Add entries here only; see Routing/RouteRegistry.swift.
//   timetable                 → the tab with the timetable's remembered view
//   timetable.grid|week|day|tiles → the tab forced to that view (not persisted)
//   timetable.grid-next-week  → the grid one week ahead (shows the "Today" button and the other rotation week) (U4)
//   timetable.grid-legend     → the grid with the one-time symbol legend forced visible (TipKit test mode) (U4)
//   timetable.grid-periods    → the grid in the periods × days layout (the Settings option), setting unchanged
//   timetable.lesson-detail   → sheet: a changed lesson of the shown week (else the first lesson)
//   timetable.lesson-absent   → sheet: the latest occurrence marked absent (A2; `-TabulaSeed university`)
//   timetable.grid-selected   → the grid with that sample lesson open (inspector beside the grid when wide, else sheet)
//   timetable.quick-add       → sheet: the subject picker for the first free slot of the shown week
//   export.sheet              → sheet: Export (type, view, range) (Phase 8 E2)
//   export.preview            → DEBUG only: sheet showing the exported grid image of the current week
// Sheets pick their subject from the `-TabulaSeed` data; with no matching data they show an empty state.
import SwiftUI
import TimetableCore
import TimetableUI

enum TimetableRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        var routes = [
            AppRoute("timetable", .tabRoot(.timetable)) { TimetableRootView() },
            AppRoute("timetable.grid", .tabRoot(.timetable)) { TimetableRootView(initialView: .grid) },
            AppRoute("timetable.week", .tabRoot(.timetable)) { TimetableRootView(initialView: .timeBlocks) },
            AppRoute("timetable.day", .tabRoot(.timetable)) { TimetableRootView(initialView: .day) },
            AppRoute("timetable.tiles", .tabRoot(.timetable)) { TimetableRootView(initialView: .tiles) },
            AppRoute("timetable.grid-next-week", .tabRoot(.timetable)) { TimetableRootView(initialView: .grid, weekOffset: 1) },
            AppRoute("timetable.grid-legend", .tabRoot(.timetable)) {
                TimetableRootView(initialView: .grid, forcesLegendTip: true)
            },
            AppRoute("timetable.grid-periods", .tabRoot(.timetable)) {
                TimetableRootView(initialView: .grid).environment(\.gridLayoutOverride, .periodsAsRows)
            },
            AppRoute("timetable.lesson-detail", .sheet(over: .timetable)) { LessonDetailRouteView() },
            AppRoute("timetable.lesson-absent", .sheet(over: .timetable)) { LessonDetailRouteView(absent: true) },
            AppRoute("timetable.grid-selected", .tabRoot(.timetable)) {
                TimetableRootView(initialView: .grid, opensSampleLesson: true)
            },
            AppRoute("timetable.quick-add", .sheet(over: .timetable)) { QuickAddRouteView() },
            AppRoute("export.sheet", .sheet(over: .timetable)) { ExportSheet() },
        ]
        #if DEBUG
        routes.append(AppRoute("export.preview", .sheet(over: .timetable)) { ExportPreviewRouteView() })
        #endif
        return routes
    }
}

/// Picks a sample occurrence for the lesson-detail route.
private struct LessonDetailRouteView: View {
    var absent = false
    @Environment(AppModel.self) private var model

    var body: some View {
        if let target = absent ? LessonDetailTarget.absentSample(in: model) : LessonDetailTarget.sample(in: model) {
            LessonDetailView(target: target)
        } else {
            RouteEmptyView()
        }
    }
}

extension LessonDetailTarget {
    /// A changed lesson of the shown week, else the first lesson (`timetable.lesson-detail`, `timetable.grid-selected`).
    @MainActor static func sample(in model: AppModel) -> LessonDetailTarget? {
        guard let timetable = model.activeTimetable, let resolver = model.resolver(for: timetable.id) else { return nil }
        let start = TimetableCore.GridLayout.displayWeekStart(today: model.today, resolver: resolver)
        let entries = (0..<7).flatMap { resolver.day(start.adding(days: $0)).entries }
        let pick = entries.first { $0.status == .modified } ?? entries.first { $0.status != .scheduled }
            ?? resolver.day(model.today).entries.first ?? entries.first
        return pick.map(LessonDetailTarget.init)
    }
}

/// Picks the first free slot of the shown week for the quick-add route.
private struct QuickAddRouteView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let target {
            QuickAddSheet(target: target)
        } else {
            RouteEmptyView()
        }
    }

    private var target: QuickAddTarget? {
        guard let timetable = model.activeTimetable, let resolver = model.resolver(for: timetable.id) else { return nil }
        let start = TimetableCore.GridLayout.displayWeekStart(today: model.today, resolver: resolver)
        let layout = TimetableCore.GridLayout.week(containing: start, resolver: resolver)
        return layout.emptySlots.lazy.compactMap {
            QuickAddTarget.make(layout: layout, column: $0.column, row: $0.row, timetable: timetable)
        }.first
    }
}

/// Shown by a sheet route when the seed has nothing to show.
private struct RouteEmptyView: View {
    var body: some View {
        ContentUnavailableView {
            Label { Text("timetable.route.nothingToShow") } icon: { Image(systemName: "tray") }
        } description: {
            EmptyView()
        } actions: {
            EmptyView()
        }
    }
}
