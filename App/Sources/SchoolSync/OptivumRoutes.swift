// Launch routes of the Optivum connection (SCHOOL_SYNC_OPTIVUM §4a), all DEBUG and network-free: the invented plan of
// `OptivumFixtureWire` drives the real steps (instantly, before the sheet opens) to the state each screenshot shows.
//   optivum.address         the plan's address, typed                  optivum.class     the class list with its search
//   optivum.groups          one group question per divided subject     optivum.preview   lessons per day, notices, Add / Replace
//   optivum.not-optivum     the address is not an Optivum plan (photo or calendar file instead)
//   optivum.connected       Settings › School Connection › Optivum
//   optivum.groups-changed  the same, asking for the groups again (a newly divided subject; nothing was written)
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum OptivumRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        OptivumScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isConnected ? .tabRoot(.settings) : .sheet(over: .settings)) {
                OptivumScenarioView(scenario: scenario)
            }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum OptivumScenario: String, CaseIterable {
    case address = "optivum.address"
    case chooseClass = "optivum.class"
    case groups = "optivum.groups"
    case preview = "optivum.preview"
    case notOptivum = "optivum.not-optivum"
    case connected = "optivum.connected"
    case groupsChanged = "optivum.groups-changed"

    var isConnected: Bool { self == .connected || self == .groupsChanged }
    var mode: OptivumFixtureWire.Mode { self == .notOptivum ? .notOptivum : .published }
}

private struct OptivumScenarioView: View {
    let scenario: OptivumScenario
    @Environment(OptivumSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false
    /// The steps of the scenario, taken before the sheet shows, so the picture never catches a page still loading or pushing.
    @State private var prepared: (steps: OptivumConnecting, path: [OptivumConnecting.Step])?

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            // These routes write the invented school into the database; only with `-TabulaSeed`.
            ContentUnavailableView { Label { Text("optivum.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isConnected {
            NavigationStack { OptivumConnectionView() }
                .task { await seedConnection() }
        } else if let prepared {
            OptivumConnectView(start: .prepared(prepared.steps, path: prepared.path), wire: OptivumFixtureWire(mode: scenario.mode)) { _ in dismiss() }
        } else {
            ProgressView().task { prepared = await prepare() }
        }
    }

    /// The pupil's answers in the invented class 2A.
    static let answers = ["j.angielski": "1/2", "wf": "2/2", "religia": "r", "wf dz.": ""]

    /// Takes the steps a user would, up to the page of the scenario, with an instant fixture (no network, no delay).
    private func prepare() async -> (steps: OptivumConnecting, path: [OptivumConnecting.Step]) {
        var steps = OptivumConnecting(wire: OptivumFixtureWire(mode: scenario.mode, delay: .zero))
        var path: [OptivumConnecting.Step] = []
        func reached() { if steps.step != .address, steps.step != path.last { path.append(steps.step) } }
        steps.address = OptivumFixtureWire.address
        guard scenario != .address else { return (steps, path) }
        try? await steps.openAddress()
        reached()
        guard scenario != .chooseClass, scenario != .notOptivum,
              let entry = steps.classes.first(where: { $0.name == OptivumFixtureWire.className }) else { return (steps, path) }
        try? await steps.chooseClass(entry)
        reached()
        for division in steps.timetable?.divisions ?? [] where scenario == .preview { steps.setGroup(Self.answers[division.key], in: division) }
        guard scenario == .preview else { return (steps, path) }
        steps.confirmGroups()
        reached()
        return (steps, path)
    }

    /// A connection to the invented plan applied into the seed database, then the scenario's question.
    private func seedConnection() async {
        // Only a seed run (`-TabulaSeed`, in-memory store and database) is ever written to; live data is never touched.
        guard !ready, isSeedRun else { return }
        ready = true
        var steps = OptivumConnecting(wire: OptivumFixtureWire(delay: .zero))
        steps.address = OptivumFixtureWire.address
        try? await steps.openAddress()
        guard let entry = steps.classes.first(where: { $0.name == OptivumFixtureWire.className }) else { return }
        try? await steps.chooseClass(entry)
        for division in steps.timetable?.divisions ?? [] { steps.setGroup(Self.answers[division.key], in: division) }
        steps.confirmGroups()
        guard let preview = try? steps.preview(), let school = steps.school, let selection = steps.selection else { return }
        _ = await sync.connect(.init(school: school, selection: selection, snapshot: preview.snapshot, plan: preview.plan), replacing: nil)
        guard scenario == .groupsChanged, var connection = sync.connection else { return }
        connection.recordFailure(.groupsChanged, appActive: true, at: model.now)
        sync.seedForScreenshots(connection)
    }
}
#endif
