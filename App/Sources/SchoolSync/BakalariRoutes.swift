// Launch routes of the Bakaláři connection (SCHOOL_SYNC_BAKALARI), all DEBUG and network-free: the invented finder and school of
// `BakalariFixtureWire` drive the real steps to the state each screenshot shows.
//   bakalari.town           towns of the finder, search          bakalari.school        the schools of a town
//   bakalari.address        the school typed by address          bakalari.class         the class list
//   bakalari.groups         groups per split                     bakalari.week          which week of the cycle this is
//   bakalari.preview        lessons per day, Add as New / Replace
//   bakalari.not-published  the school publishes no timetable (photo or calendar file instead)
//   bakalari.connected      Settings › School Connection › Bakaláři
//   bakalari.problem        the same, with a problem only the user can fix (groups changed)
//   bakalari.class-changed  the same, asking "Which class are you in now?" (a new school year renamed the class)
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum BakalariRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        BakalariScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isConnected ? .tabRoot(.settings) : .sheet(over: .settings)) {
                BakalariScenarioView(scenario: scenario)
            }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum BakalariScenario: String, CaseIterable {
    case town = "bakalari.town"
    case school = "bakalari.school"
    case address = "bakalari.address"
    case classes = "bakalari.class"
    case groups = "bakalari.groups"
    case week = "bakalari.week"
    case preview = "bakalari.preview"
    case notPublished = "bakalari.not-published"
    case connected = "bakalari.connected"
    case problem = "bakalari.problem"
    case classChanged = "bakalari.class-changed"

    var isConnected: Bool { self == .connected || self == .problem || self == .classChanged }

    var mode: BakalariFixtureWire.Mode {
        switch self {
        case .week: .noDatedWeeks
        case .notPublished: .notPublished
        default: .published
        }
    }
}

private struct BakalariScenarioView: View {
    let scenario: BakalariScenario
    @Environment(BakalariSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            // These routes write the invented school into the database; only with `-TabulaSeed`.
            ContentUnavailableView { Label { Text("bakalari.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isConnected {
            NavigationStack { BakalariConnectionView() }
                .task { await seedConnection() }
        } else {
            BakalariConnectView(wire: BakalariFixtureWire(mode: scenario.mode, today: model.today), script: script) { _ in dismiss() }
        }
    }

    /// Drives the sheet like a user would, up to the screen of the scenario.
    private var script: @MainActor (BakalariConnectModel) async -> Void {
        let scenario = scenario
        return { @MainActor connect in
            let today = connect.today
            guard scenario != .town else { return }
            if scenario == .address {
                connect.change(from: nil) { $0.startAddress() }
                connect.steps.address = "bakalari.gymnazium-vzorove.example"
                return
            }
            await connect.run(from: nil) { try await $0.chooseTown(BakalariFixtureWire.town) }.value
            guard scenario != .school, let school = connect.steps.schools.first(where: { $0.name == BakalariFixtureWire.schoolName }) else { return }
            await connect.run(from: .school) { try await $0.chooseSchool(school, today: today) }.value
            guard scenario != .classes, scenario != .notPublished else { return }
            await connect.run(from: .chooseClass) { try await $0.chooseClass("ZB", today: today) }.value
            guard scenario != .groups, let division = connect.steps.timetable?.divisions.first else { return }
            connect.steps.setGroup(division.groups.first, in: division)
            connect.change(from: .chooseGroups) { $0.confirmGroups() }
        }
    }

    /// A connection to the invented school applied into the seed database, then the scenario's problem.
    private func seedConnection() async {
        // Only a seed run (`-TabulaSeed`, in-memory store and database) is ever written to; live data is never touched.
        guard !ready, isSeedRun else { return }
        ready = true
        var steps = BakalariConnecting(wire: BakalariFixtureWire(today: model.today, delay: .zero))
        try? await steps.chooseTown(BakalariFixtureWire.town)
        guard let found = steps.schools.first(where: { $0.name == BakalariFixtureWire.schoolName }) else { return }
        try? await steps.chooseSchool(found, today: model.today)
        try? await steps.chooseClass("ZB", today: model.today)
        if let division = steps.timetable?.divisions.first { steps.setGroup(division.groups.first, in: division) }
        steps.confirmGroups()
        guard let preview = try? steps.preview(today: model.today), let school = steps.school, let selection = steps.selection else { return }
        _ = await sync.connect(.init(school: school, schoolName: found.name, selection: selection, snapshot: preview.snapshot), replacing: nil)
        guard var connection = sync.connection else { return }
        switch scenario {
        case .problem: connection.recordFailure(.groupsChanged, appActive: true, at: model.now)
        case .classChanged: connection.askClass([BakalariPage.SchoolClass(id: "ZB", name: "3.A"), BakalariPage.SchoolClass(id: "ZC", name: "2.A")],
                                                at: model.now)
        default: return
        }
        sync.seedForScreenshots(connection)
    }
}
#endif
