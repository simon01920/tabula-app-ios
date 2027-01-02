// Launch routes of the AIS connection (SCHOOL_SYNC_AIS), all DEBUG and network-free: the made-up universities and students of
// `AISFixtureWire` drive the real steps to the state each screenshot shows. Only with `-TabulaSeed`.
//   ais.page / .page-uis           Settings › AIS, nothing connected (AiS2 / UIS university chosen)
//   ais.sign-in / .confirm / .confirm-studies / .parts / .weeks / .subjects / .preview / .preview-uncertain   the sheet at that step
//   ais.unreadable / .report       an answer Tabula cannot read: the message, then the Report
//   ais.connected / .connected-uis  connected
//   ais.problem-session / .problem-new-study / .problem-weeks / .problem-unreadable   a problem with its way out at the top
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum AISRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        AISScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isSheet ? .sheet(over: .settings) : .tabRoot(.settings)) { AISScenarioView(scenario: scenario) }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum AISScenario: String, CaseIterable {
    case page = "ais.page"
    case pageUIS = "ais.page-uis"
    case signIn = "ais.sign-in"
    case confirm = "ais.confirm"
    case confirmStudies = "ais.confirm-studies"
    case parts = "ais.parts"
    case weeks = "ais.weeks"
    case subjects = "ais.subjects"
    case preview = "ais.preview"
    case previewUncertain = "ais.preview-uncertain"
    case unreadable = "ais.unreadable"
    case report = "ais.report"
    case connected = "ais.connected"
    case connectedUIS = "ais.connected-uis"
    case problemSession = "ais.problem-session"
    case problemNewStudy = "ais.problem-new-study"
    case problemWeeks = "ais.problem-weeks"
    case problemUnreadable = "ais.problem-unreadable"

    var isSheet: Bool {
        [.signIn, .confirm, .confirmStudies, .parts, .weeks, .subjects, .preview, .previewUncertain, .unreadable, .report].contains(self)
    }

    var university: AISUniversity { [.pageUIS, .connectedUIS].contains(self) ? AISFixtureWire.uis : AISFixtureWire.ais2 }

    var mode: AISFixtureWire.Mode {
        switch self {
        case .confirmStudies: .twoStudies
        case .weeks: .oddWeeks
        case .previewUncertain: .uncertain
        case .unreadable, .report: .unknownField
        default: .normal
        }
    }
}

private struct AISScenarioView: View {
    let scenario: AISScenario
    @Environment(AISSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            ContentUnavailableView { Label { Text("ais.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isSheet {
            AISConnectSheet(university: scenario.university, again: false,
                            client: AISClient(university: scenario.university,
                                              wire: AISFixtureWire(mode: scenario.mode, today: model.today, delay: .zero)),
                            script: script) { dismiss() }
        } else {
            NavigationStack { AISConnectionView(chosen: scenario.university) }
                .task { await seedConnection() }
        }
    }

    private var script: @MainActor (AISConnectModel) async -> Void {
        let scenario = scenario, sync = sync, database = model.database, active = model.activeTimetable?.id
        return { @MainActor sheet in
            guard scenario != .signIn else { return }
            await sheet.offer([AISFixtureWire.cookie(scenario.university)], sync: sync, onFinish: {})?.value
            guard ![.confirm, .confirmStudies].contains(scenario) else { return }
            sheet.path.append(.parts)
            if scenario == .subjects, let active { sheet.into = .own(active) }
            guard scenario != .parts else { return }
            await sheet.read(database: database).value
            guard scenario == .report else { return }
            // The unreadable answer's alert blocks a sheet: close it first, let it go, then show the Report (as its button does).
            sheet.problemKey = nil
            try? await Task.sleep(for: .milliseconds(700))
            sheet.report = AISReport.text(scenario.university, fields: sheet.reportFields)
        }
    }

    /// A connection to the made-up university applied into the seed database, then the scenario's problem.
    private func seedConnection() async {
        guard !ready, isSeedRun, ![.page, .pageUIS].contains(scenario) else { return }
        ready = true
        let university = scenario.university, parts = Set(AISPart.offered(by: university.product))
        let client = sync.client(for: university)
        var steps = AISConnecting(client: client)
        guard (try? await steps.signedIn(cookies: [AISFixtureWire.cookie(university)])) == true,
              (try? await steps.read(parts, today: model.today)) != nil,
              let result = try? steps.result(parts: parts, weeks: nil, today: model.today), let study = steps.study,
              let session = await client.cookie else { return }
        _ = await sync.connect(.init(university: university, study: study, name: steps.name, staySignedIn: false, parts: parts, weeks: nil,
                                     timetable: result.timetable, replacing: nil,
                                     student: result.student.map { AISConnection.filtered($0, parts: parts, skipped: []) }, into: nil,
                                     matches: [:], skipped: [], corrected: [], session: session))
        guard var connection = sync.connection else { return }
        switch scenario {
        case .problemSession: connection.status.failed(.sessionExpired, at: model.now)
        case .problemNewStudy: connection.status.failed(.wrongPerson, at: model.now)
        case .problemWeeks: connection.status.failed(.weekParityNeeded, at: model.now)
        case .problemUnreadable:
            connection.status.failed(.unexpectedAnswer, at: model.now)
            connection.reportFields = ["(root).novyZoznam", "data[].pravidelnost"]
        default: return
        }
        sync.seedForScreenshots(connection, session: scenario == .problemUnreadable || scenario == .problemWeeks ? session : nil)
    }
}
#endif
