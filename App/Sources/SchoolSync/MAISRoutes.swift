// Launch routes of the MAIS connection (SCHOOL_SYNC_MAIS), all DEBUG and network-free: the made-up university and student of
// `MAISFixtureWire` drive the real steps to the state each screenshot shows. Only with `-TabulaSeed` (they write the made-up
// data into the seed database).
//   mais.page               Settings › MAIS, nothing connected, the made-up university chosen
//   mais.page-sign-in-only  a university without a public timetable (grades only)
//   mais.faculty / .groups / .file-groups / .preview   the timetable sheet at that step
//   mais.offline            the timetable sheet, no connection ("Try Again" and the alert)
//   mais.sign-in / .confirm / .target / .subjects / .student-preview   the sign-in sheet at that step (made-up sign-in page)
//   mais.connected          both parts connected
//   mais.connected-student  grades and exam dates only
//   mais.problem-session    the sign-in ended (Sign In offered, the timetable goes on)
//   mais.problem-paused     the portal changed three times in a row: automatic updates paused
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum MAISRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        MAISScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isSheet ? .sheet(over: .settings) : .tabRoot(.settings)) {
                MAISScenarioView(scenario: scenario)
            }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum MAISScenario: String, CaseIterable {
    case page = "mais.page"
    case pageSignInOnly = "mais.page-sign-in-only"
    case faculty = "mais.faculty"
    case groups = "mais.groups"
    case fileGroups = "mais.file-groups"
    case preview = "mais.preview"
    case offline = "mais.offline"
    case signIn = "mais.sign-in"
    case confirm = "mais.confirm"
    case target = "mais.target"
    case subjects = "mais.subjects"
    case studentPreview = "mais.student-preview"
    case connected = "mais.connected"
    case connectedStudent = "mais.connected-student"
    case problemSession = "mais.problem-session"
    case problemPaused = "mais.problem-paused"

    var isSheet: Bool { ![.page, .pageSignInOnly, .connected, .connectedStudent, .problemSession, .problemPaused].contains(self) }
    var isStudentSheet: Bool { [.signIn, .confirm, .target, .subjects, .studentPreview].contains(self) }
}

private struct MAISScenarioView: View {
    let scenario: MAISScenario
    @Environment(MAISSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            ContentUnavailableView { Label { Text("mais.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isStudentSheet {
            // No delay: the route opens the page of its scenario itself, not a page still loading.
            MAISStudentSheet(university: MAISFixtureWire.university, again: false,
                             wire: MAISFixtureWire(today: model.today, delay: .zero), script: studentScript) { dismiss() }
        } else if scenario.isSheet {
            MAISTimetableSheet(university: MAISFixtureWire.university,
                               wire: MAISFixtureWire(mode: scenario == .offline ? .offline : .normal, today: model.today, delay: .zero),
                               script: timetableScript) { dismiss() }
        } else {
            NavigationStack {
                MAISConnectionView(chosen: scenario == .pageSignInOnly ? MAISFixtureWire.signInOnly : MAISFixtureWire.university)
            }
            .task { await seedConnection() }
        }
    }

    private var timetableScript: @MainActor (MAISTimetableModel) async -> Void {
        let scenario = scenario
        return { @MainActor sheet in
            @MainActor func choose(_ step: MAISStep, _ values: [String]) async {
                await sheet.run(from: sheet.steps.page) { try await $0.choose(step, values) }.value
            }
            guard [.groups, .fileGroups, .preview].contains(scenario) else { return }
            await choose(.faculty, ["1"])
            await choose(.term, ["105"])
            await choose(.programme, ["777"])
            await choose(.year, ["PRVY"])
            guard scenario != .groups else { return }
            await choose(.groups, [])
            guard scenario == .preview else { return }
            sheet.change(from: .fileGroups) {
                $0.fileGroups = ["1. skupina"]
                $0.confirmFileGroups()
            }
        }
    }

    private var studentScript: @MainActor (MAISStudentModel) async -> Void {
        let scenario = scenario
        let database = model.database
        let sync = sync
        return { @MainActor sheet in
            guard scenario != .signIn else { return }
            await sheet.offer([MAISFixtureWire.cookie], sync: sync, onFinish: {})?.value
            guard sheet.path == [.confirm], scenario != .confirm else { return }
            sheet.path.append(.target)
            guard scenario != .target else { return }
            await sheet.readAndPlan(database: database).value
            guard scenario != .subjects else { return }
            sheet.path.append(.preview)
        }
    }

    /// Connections to the made-up university applied into the seed database, then the scenario's problem.
    private func seedConnection() async {
        guard !ready, isSeedRun, [.connected, .connectedStudent, .problemSession, .problemPaused].contains(scenario) else { return }
        ready = true
        let wire = MAISFixtureWire(today: model.today, delay: .zero)
        let university = MAISFixtureWire.university
        if scenario != .connectedStudent {
            var steps = MAISTimetableConnecting(university: university, wire: wire, pause: .zero)
            try? await steps.start()
            for (step, values) in [(MAISStep.faculty, ["1"]), (.term, ["105"]), (.programme, ["777"]), (.year, ["PRVY"]), (.groups, [])] {
                try? await steps.choose(step, values)
            }
            steps.fileGroups = ["1. skupina"]
            if let result = try? steps.preview(name: steps.name, today: model.today, database: model.database) {
                _ = await sync.connectTimetable(.init(university: university, choice: steps.choice,
                                                      labels: MAISStep.allCases.compactMap { steps.labels[$0] }, name: steps.name,
                                                      snapshot: result.snapshot, plannerPrevious: result.plannerPrevious), replacing: nil)
            }
        }
        var student = MAISStudentConnecting(university: university, wire: wire, pause: .zero)
        let into = scenario == .connectedStudent ? model.activeTimetable?.id : sync.connection.timetable?.timetableID
        if (try? await student.signedIn(cookies: [MAISFixtureWire.cookie])) == true, let owner = student.owner, let session = student.session,
           let into, let read = try? await MAISRefresh.student(university: university, owner: owner, previous: nil, wire: wire,
                                                               session: session, today: model.today, pause: .zero) {
            _ = await sync.connectStudent(.init(university: university, owner: owner, parts: Set(MAISConnection.Part.allCases),
                                                staySignedIn: false, into: into, matches: [:], skipped: [], snapshot: read.snapshot,
                                                session: session))
        }
        var connection = sync.connection
        switch scenario {
        case .problemSession: connection.student?.status.failed(.sessionExpired, at: model.now)
        case .problemPaused:
            for _ in 0..<CalendarLinkPolicy.maxFailures { connection.timetable?.status.failed(.pageChanged, at: model.now) }
        default: return
        }
        sync.seedForScreenshots(connection, session: nil)
    }
}
#endif
