// Launch routes of the ПС-Розклад connection (SCHOOL_SYNC_ROZKLAD §4a), all DEBUG and network-free: the invented server of
// `RozkladFixtureWire` drives the real steps (instantly, before the sheet opens) to the state each screenshot shows.
//   rozklad.address        the university's address, typed           rozklad.group      the group list with its search
//   rozklad.subgroups      subgroups to hide                          rozklad.preview    lessons per day, notices, Add / Replace
//   rozklad.problem        the address has no public export (photo or calendar file instead)
//   rozklad.connected      Settings › School Connection › ПС-Розклад
//   rozklad.group-changed  the same, asking about the group's new name (never a silent switch)
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum RozkladRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        RozkladScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isConnected ? .tabRoot(.settings) : .sheet(over: .settings)) {
                RozkladScenarioView(scenario: scenario)
            }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum RozkladScenario: String, CaseIterable {
    case address = "rozklad.address"
    case group = "rozklad.group"
    case subgroups = "rozklad.subgroups"
    case preview = "rozklad.preview"
    case problem = "rozklad.problem"
    case connected = "rozklad.connected"
    case groupChanged = "rozklad.group-changed"

    var isConnected: Bool { self == .connected || self == .groupChanged }
    var mode: RozkladFixtureWire.Mode { self == .problem ? .notPublished : .published }
}

private struct RozkladScenarioView: View {
    let scenario: RozkladScenario
    @Environment(RozkladSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false
    /// The steps of the scenario, taken before the sheet shows, so the picture never catches a page still loading or pushing.
    @State private var prepared: (steps: RozkladConnecting, path: [RozkladConnecting.Step])?

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            // These routes write the invented university into the database; only with `-TabulaSeed`.
            ContentUnavailableView { Label { Text("rozklad.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isConnected {
            NavigationStack { RozkladConnectionView() }
                .task { await seedConnection() }
        } else if let prepared {
            RozkladConnectView(start: .prepared(prepared.steps, path: prepared.path), wire: RozkladFixtureWire(mode: scenario.mode)) { _ in dismiss() }
        } else {
            ProgressView().task { prepared = await prepare() }
        }
    }

    /// Takes the steps a user would, up to the page of the scenario, with an instant fixture (no network, no delay).
    private func prepare() async -> (steps: RozkladConnecting, path: [RozkladConnecting.Step]) {
        var steps = RozkladConnecting(wire: RozkladFixtureWire(mode: scenario.mode, delay: .zero))
        var path: [RozkladConnecting.Step] = []
        func reached() { if steps.step != .address, steps.step != path.last { path.append(steps.step) } }
        steps.address = RozkladFixtureWire.address
        guard scenario != .address else { return (steps, path) }
        try? await steps.openAddress()
        reached()
        guard scenario != .group, scenario != .problem, let group = steps.groups.first(where: { $0.id == RozkladFixtureWire.groupID }) else {
            return (steps, path)
        }
        try? await steps.chooseGroup(group, now: model.now)
        reached()
        guard scenario != .subgroups else { return (steps, path) }
        steps.setHidden("підгр. 2", true)
        steps.confirmSubgroups()
        reached()
        return (steps, path)
    }

    /// A connection to the invented university applied into the seed database, then the scenario's question.
    private func seedConnection() async {
        // Only a seed run (`-TabulaSeed`, in-memory store and database) is ever written to; live data is never touched.
        guard !ready, isSeedRun else { return }
        ready = true
        var steps = RozkladConnecting(wire: RozkladFixtureWire(delay: .zero))
        steps.address = RozkladFixtureWire.address
        try? await steps.openAddress()
        guard let group = steps.groups.first(where: { $0.id == RozkladFixtureWire.groupID }) else { return }
        try? await steps.chooseGroup(group, now: model.now)
        steps.setHidden("підгр. 2", true)
        steps.confirmSubgroups()
        guard let university = steps.university, let selection = steps.selection, let fetched = steps.fetched else { return }
        _ = await sync.connect(.init(university: university, selection: selection, fetched: fetched), replacing: nil)
        guard scenario == .groupChanged, var connection = sync.connection else { return }
        connection.askRename(RozkladFixtureWire.renamedName, at: model.now)
        sync.seedForScreenshots(connection)
    }
}
#endif
