// Launch routes of the EduPage connection (SCHOOL_SYNC §6), all DEBUG and network-free: the made-up school of
// `EduPageFixtureWire` drives the real steps to the state each screenshot shows.
//   edupage.school          the school field                 edupage.not-found      school field + "no such school"
//   edupage.offline         school field + "cannot reach"    edupage.private        "shows its timetable only to signed-in users"
//   edupage.nothing         nothing published                edupage.classes        the class list
//   edupage.groups          groups per division              edupage.week           which week of the cycle this is
//   edupage.preview         counts, Add as New / Replace     edupage.sign-in        name, password, Stay signed in
//   edupage.wrong-password  sign-in + "password not correct" edupage.captcha        sign-in + "sign in once on EduPage"
//   edupage.second-factor   confirm in the EduPage app / code edupage.accounts      several schools or children
//   edupage.parts           what to get (Beta)               edupage.preview-signed-in  preview with grades and homework
//   edupage.connected       Settings › School Connection › EduPage, signed in
//   edupage.connected-public  the same, published timetable only
//   edupage.problem-session / -groups / -private / -paused / -parts   the connected screen with that problem
//   edupage.signed-in-private  signed in, the school still private (own message)
//   edupage.lookup-found / -choose / -none   a school's own website typed: one, two or no EduPage names found
//   edupage.lookup-unconfirmed   one name only on the website, not confirmed by EduPage ("check that it is your school")
// Add entries here only; see Routing/RouteRegistry.swift.
import SwiftUI
import TimetableCore
import TimetableUI

enum EduPageRoutes: RouteProvider {
    @MainActor static var routes: [AppRoute] {
        #if DEBUG
        EduPageScenario.allCases.map { scenario in
            AppRoute(scenario.rawValue, scenario.isConnected ? .tabRoot(.settings) : .sheet(over: .settings)) {
                EduPageScenarioView(scenario: scenario)
            }
        }
        #else
        []
        #endif
    }
}

#if DEBUG
/// Raw value = the route id, written out so validate.sh checks it like every other id.
enum EduPageScenario: String, CaseIterable {
    case school = "edupage.school"
    case notFound = "edupage.not-found"
    case offline = "edupage.offline"
    case `private` = "edupage.private"
    case nothing = "edupage.nothing"
    case classes = "edupage.classes"
    case groups = "edupage.groups"
    case week = "edupage.week"
    case preview = "edupage.preview"
    case signIn = "edupage.sign-in"
    case wrongPassword = "edupage.wrong-password"
    case captcha = "edupage.captcha"
    case secondFactor = "edupage.second-factor"
    case accounts = "edupage.accounts"
    case parts = "edupage.parts"
    case previewSignedIn = "edupage.preview-signed-in"
    case connected = "edupage.connected"
    case connectedPublic = "edupage.connected-public"
    case problemSession = "edupage.problem-session"
    case problemGroups = "edupage.problem-groups"
    case problemPrivate = "edupage.problem-private"
    case problemPaused = "edupage.problem-paused"
    case problemParts = "edupage.problem-parts"
    case signedInPrivate = "edupage.signed-in-private"
    case lookupFound = "edupage.lookup-found"
    case lookupChoose = "edupage.lookup-choose"
    case lookupNone = "edupage.lookup-none"
    case lookupUnconfirmed = "edupage.lookup-unconfirmed"

    var isConnected: Bool { rawValue.hasPrefix("edupage.connected") || rawValue.hasPrefix("edupage.problem") }

    var mode: EduPageFixtureWire.Mode {
        switch self {
        case .notFound: .notFound
        case .offline: .offline
        case .private, .signedInPrivate: .privateSchool
        case .lookupFound: .ownSite
        case .lookupChoose: .ownSiteTwo
        case .lookupNone: .ownSiteNone
        case .nothing: .nothingPublished
        case .week: .noDatedWeeks
        case .wrongPassword: .wrongPassword
        case .captcha: .captcha
        case .secondFactor: .secondFactor
        case .accounts: .twoAccounts
        default: .published
        }
    }
}

private struct EduPageScenarioView: View {
    let scenario: EduPageScenario
    @Environment(EduPageSync.self) private var sync
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false

    private var isSeedRun: Bool {
        if case .seed = model.environment.dataSource { return true }
        return false
    }

    var body: some View {
        if !isSeedRun {
            // L6: these routes write the made-up school into the database; only with `-TabulaSeed`.
            ContentUnavailableView { Label { Text("edupage.name") } icon: { Image(systemName: "exclamationmark.triangle") } }
        } else if scenario.isConnected {
            NavigationStack { EduPageConnectionView() }
                .task { await seedConnection() }
        } else {
            EduPageConnectView(start: scenario == .signIn || scenario == .wrongPassword || scenario == .captcha ? .signInFirst : .new,
                               wire: EduPageFixtureWire(mode: scenario.mode), script: script) { _ in dismiss() }
        }
    }

    /// Drives the sheet like a user would, up to the screen of the scenario.
    private var script: @MainActor (EduPageConnectModel) async -> Void {
        let scenario = scenario
        return { @MainActor connect in
            let today = connect.today
            @MainActor func school() async {
                connect.steps.flow.schoolInput = EduPageFixtureWire.school
                await connect.run(from: nil) { try await $0.openSchool(today: today) }.value
            }
            @MainActor func signIn(_ from: EduPageFlow.Step?) async {
                connect.name = "alex"
                await connect.run(from: from) { try await $0.signIn(name: "alex", password: EduPageSecret("fixture")) }.value
            }
            @MainActor func groups() async {
                await school()
                connect.change(from: .chooseClass) { $0.chooseClass("c1") }
                for division in connect.steps.flow.divisions { connect.steps.flow.setGroup(division.groups[0].id, in: division) }
            }
            switch scenario {
            case .school: break
            case .notFound, .offline, .private, .nothing, .classes: await school()
            case .lookupFound, .lookupChoose, .lookupNone, .lookupUnconfirmed:
                // A school's own website typed: the EduPage name found from it (or not).
                connect.steps.flow.schoolInput = switch scenario {
                case .lookupFound: EduPageFixtureWire.ownSite
                case .lookupChoose: EduPageFixtureWire.groupSite
                case .lookupUnconfirmed: EduPageFixtureWire.unconfirmedSite
                default: EduPageFixtureWire.plainSite
                }
                await connect.run(from: nil) { try await $0.openSchool(today: today) }.value
            case .signedInPrivate:
                await school()
                connect.change(from: .signInRequired) { $0.startSignIn() }
                await signIn(.signIn)
                await connect.run(from: .chooseParts) { try await $0.confirmParts(today: today) }.value
            case .groups: await groups()
            case .week, .preview:
                await groups()
                await connect.run(from: .chooseGroups) { try await $0.confirmGroups(today: today) }.value
            case .signIn: connect.steps.flow.schoolInput = EduPageFixtureWire.school
            case .wrongPassword, .captcha:
                connect.steps.flow.schoolInput = EduPageFixtureWire.school
                await signIn(nil)
            case .secondFactor, .accounts, .parts:
                await school()
                connect.change(from: .chooseClass) { $0.startSignIn() }
                await signIn(.signIn)
            case .previewSignedIn:
                await school()
                connect.change(from: .chooseClass) { $0.startSignIn() }
                await signIn(.signIn)
                await connect.run(from: .chooseParts) { try await $0.confirmParts(today: today) }.value
                connect.change(from: .chooseClass) { $0.chooseClass("c2") }
            default: break
            }
        }
    }

    /// A connection to the made-up school applied into the seed timetable, then the scenario's problem.
    private func seedConnection() async {
        // L6: only a seed run (`-TabulaSeed`, in-memory store and database) is ever written to; live data is never touched.
        guard !ready, isSeedRun else { return }
        ready = true
        var steps = EduPageConnecting(wire: EduPageFixtureWire(delay: .zero), pause: .zero)
        steps.flow.schoolInput = EduPageFixtureWire.school
        let signedIn = scenario != .connectedPublic
        if signedIn {
            try? await steps.signIn(name: "alex", password: EduPageSecret("fixture"))
            try? await steps.confirmParts(today: model.today)
        } else {
            try? await steps.openSchool(today: model.today)
        }
        steps.flow.chooseClass("c1")
        for division in steps.flow.divisions { steps.flow.setGroup(division.groups[0].id, in: division) }
        try? await steps.confirmGroups(today: model.today)
        guard let preview = try? await steps.preview(today: model.today), let school = steps.flow.school,
              let selection = steps.flow.selection else { return }
        _ = await sync.connect(.init(school: school, selection: selection, account: steps.account, parts: steps.flow.parts,
                                     snapshot: preview.snapshot, session: await steps.session, login: nil, signedInNow: steps.hasSignedIn,
                                     staySignedIn: false),
                               replacing: nil)
        guard var connection = sync.connection else { return }
        switch scenario {
        case .problemSession: connection.failed(.sessionExpired, at: model.now)
        case .problemGroups: connection.failed(.groupsChanged, at: model.now)
        case .problemPrivate: connection.failed(.schoolPrivate, at: model.now)
        case .problemPaused:
            for _ in 0..<CalendarLinkPolicy.maxFailures { connection.failed(.unreachable, at: model.now) }
        case .problemParts: connection.failed(.signInForParts, at: model.now)
        default: return
        }
        sync.seedForScreenshots(connection)
    }
}
#endif
