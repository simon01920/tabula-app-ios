import Foundation
import Testing
import TimetableCore
@testable import TimetableUI

// SCHOOL_SYNC §3–§5, SECURITY_REQUIREMENTS S2–S6, S10, S12, S13, S15: the EduPage transport rules and which request follows which
// answer, with fake answers. No network.

private func fixture(_ name: String) throws -> Data {
    var url = URL(fileURLWithPath: #filePath)
    for _ in 0..<4 { url.deleteLastPathComponent() }
    return try Data(contentsOf: url.appendingPathComponent("TimetableCore/Tests/Fixtures/edupage/\(name).json"))
}

private let today = LocalDate("2026-12-14")!
private func data(_ text: String) -> Data { Data(text.utf8) }

/// Answers by path (with the query, without the host) and records every request.
private final class FakeWire: EduPageWire, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [EduPageWireRequest] = []
    private let respond: @Sendable (EduPageWireRequest) throws -> EduPageAnswer

    init(_ respond: @escaping @Sendable (EduPageWireRequest) throws -> EduPageAnswer) { self.respond = respond }

    var requests: [EduPageWireRequest] { lock.withLock { log } }
    var paths: [String] { requests.map(FakeWire.route) }

    /// The request carries a signed-in session (not the cookie a visitor gets).
    static func hasSession(_ request: EduPageWireRequest) -> Bool {
        request.headers["Cookie"].map { $0 != "PHPSESSID=CANARY-cookie-1" } ?? false
    }

    static func route(_ request: EduPageWireRequest) -> String {
        let parts = URLComponents(url: request.url, resolvingAgainstBaseURL: false)
        return (parts?.percentEncodedPath ?? "") + (parts?.percentEncodedQuery.map { "?" + $0 } ?? "")
    }

    func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        lock.withLock { log.append(request) }
        try Task.checkCancellation()
        let answer = try respond(request)
        if answer.body.count > maxBytes { throw URLError(.dataLengthExceedsMaximum) }
        return answer
    }

    /// A published school: school-a's fixtures, a cookie on the first page.
    static func published(list: String = "school-a-list", extra: @escaping @Sendable (String) -> EduPageAnswer? = { _ in nil }) throws -> FakeWire {
        try published(list: list, request: { path, _ in extra(path) })
    }

    /// The same, with the request at hand (is a signed-in session in it?). A request that brings a cookie keeps it (no new one).
    static func published(list: String = "school-a-list", request extra: @escaping @Sendable (String, EduPageWireRequest) -> EduPageAnswer?) throws -> FakeWire {
        let listData = try fixture(list), timetable = try fixture("school-a-tt"), dated = try fixture("school-a-cur")
        return FakeWire { request in
            let path = route(request)
            if let answer = extra(path, request) { return answer }
            switch true {
            case path == "/timetable/":
                return EduPageAnswer(status: 200, cookies: request.headers["Cookie"] == nil ? ["PHPSESSID": EduPageSecret("CANARY-cookie-1")] : [:],
                                     body: data("<html>"))
            case path.contains("getTTViewerData"): return EduPageAnswer(status: 200, body: listData)
            case path.contains("regularttGetData"): return EduPageAnswer(status: 200, body: timetable)
            case path.contains("curentttGetData"): return EduPageAnswer(status: 200, body: dated)
            default: return EduPageAnswer(status: 404)
            }
        }
    }
}

private func connecting(_ wire: FakeWire, school: String = "school-a") -> EduPageConnecting {
    var steps = EduPageConnecting(wire: wire, pause: .zero)
    steps.flow.schoolInput = school
    return steps
}

/// The published connect flow up to the preview: class 1.A, first group in every division.
private func previewed(_ wire: FakeWire) async throws -> (EduPageConnecting, EduPageConnecting.Preview) {
    var steps = connecting(wire)
    try await steps.openSchool(today: today)
    steps.flow.chooseClass("c1")
    for division in steps.flow.divisions { steps.flow.setGroup(division.groups[0].id, in: division) }
    try await steps.confirmGroups(today: today)
    let preview = try #require(try await steps.preview(today: today))
    return (steps, preview)
}

@Suite("EduPage transport")
struct EduPageClientTests {
    let school = try! EduPageSchool(input: "school-a")

    @Test func cookiesStayWithTheirClientAndGoOnlyToTheSchool() async throws {
        let wire = try FakeWire.published()
        let client = EduPageClient(school: school, wire: wire, pause: .zero)
        _ = try await client.send(.timetablePage)
        _ = try await client.send(.timetableList(year: 2026))
        #expect(wire.requests.allSatisfy { $0.url.host == "school-a.edupage.org" && $0.url.scheme == "https" })
        #expect(wire.requests[0].headers["Cookie"] == nil && wire.requests[1].headers["Cookie"] == "PHPSESSID=CANARY-cookie-1")
        // Another client (another feature, another connection) starts without it (S6).
        let other = EduPageClient(school: school, wire: wire, pause: .zero)
        _ = try await other.send(.timetableList(year: 2026))
        #expect(wire.requests[2].headers["Cookie"] == nil)
        // The request prints without query and body (S12, S16).
        #expect(!"\(wire.requests[1]) \(String(reflecting: wire.requests[1]))".contains("__func") && "\(wire.requests[1])".hasPrefix("POST "))
    }

    @Test func redirectsGoOnlyToTheSchoolsOwnHost() async throws {
        for target in ["https://evil.example/timetable/", "http://school-a.edupage.org/timetable/", "https://school-a.edupage.org.evil.example/",
                       "https://user@school-a.edupage.org/", "https://school-a.edupage.org:8443/", "//evil.example/x"] {
            let wire = FakeWire { _ in EduPageAnswer(status: 302, location: target) }
            let client = EduPageClient(school: school, wire: wire, pause: .zero)
            await #expect(throws: EduPageError.schoolNotFound) { try await client.send(.timetablePage) }
            #expect(wire.requests.count == 1, "followed \(target)")
            let post = EduPageClient(school: school, wire: wire, pause: .zero)
            await #expect(throws: EduPageError.unreadable) { try await post.send(.timetableList(year: 2026)) }
            #expect(wire.requests.count == 2)
        }
        // Its own host: followed once, as a GET without the body (the password of a login never travels twice).
        let wire = FakeWire { request in
            request.url.path == "/login/mauth" ? EduPageAnswer(status: 302, location: "/login/done") : EduPageAnswer(status: 200, body: data("{}"))
        }
        let client = EduPageClient(school: school, wire: wire, pause: .zero)
        _ = try await client.send(.mobileLogin(school: school, name: "n", password: EduPageSecret("CANARY-password-1")))
        #expect(wire.requests.map(\.method) == ["POST", "GET"] && wire.requests[1].body == nil && wire.requests[1].url.path == "/login/done")
        // Endless redirects on the own host stop.
        let loop = FakeWire { _ in EduPageAnswer(status: 302, location: "/timetable/") }
        await #expect(throws: EduPageError.schoolNotFound) { try await EduPageClient(school: school, wire: loop, pause: .zero).send(.timetablePage) }
        #expect(loop.requests.count == 3)
    }

    @Test func sizeTimeAndStatusFailures() async throws {
        let big = FakeWire { _ in EduPageAnswer(status: 200, body: Data(count: EduPageClient.maxBytes + 1)) }
        await #expect(throws: EduPageError.tooLarge) { try await EduPageClient(school: school, wire: big, pause: .zero).send(.timetablePage) }
        for (code, first, later) in [(URLError.Code.timedOut, EduPageError.unreachable, EduPageError.unreachable),
                                     (.notConnectedToInternet, .unreachable, .unreachable), (.cannotFindHost, .schoolNotFound, .unreachable),
                                     (.dataLengthExceedsMaximum, .tooLarge, .tooLarge)] {
            let wire = FakeWire { _ in throw URLError(code) }
            await #expect(throws: first) { try await EduPageClient(school: school, wire: wire, pause: .zero).send(.timetablePage) }
            await #expect(throws: later) { try await EduPageClient(school: school, wire: wire, pause: .zero).send(.timetableList(year: 2026)) }
        }
        let cancelled = FakeWire { _ in throw URLError(.cancelled) }
        await #expect(throws: CancellationError.self) { try await EduPageClient(school: school, wire: cancelled, pause: .zero).send(.timetablePage) }
        for (status, error) in [(404, EduPageError.schoolNotFound), (503, .unreachable), (403, .unreadable)] {
            let wire = FakeWire { _ in EduPageAnswer(status: status) }
            await #expect(throws: error) { try await EduPageClient(school: school, wire: wire, pause: .zero).send(.timetablePage) }
        }
    }

    @Test func aDeadSessionIsReportedOnlyWhenSignedIn() async throws {
        let toLogin = FakeWire { _ in EduPageAnswer(status: 302, location: "https://school-a.edupage.org/login/") }
        let signed = EduPageClient(school: school, wire: toLogin, session: EduPageSecret("CANARY-session-1"), pause: .zero)
        await #expect(throws: EduPageError.sessionExpired) { try await signed.send(.grades(halfYear: "P1")) }
        #expect(toLogin.requests.count == 1)
        let notLogged = FakeWire { _ in EduPageAnswer(status: 200, body: data("notlogged")) }
        await #expect(throws: EduPageError.sessionExpired) {
            try await EduPageClient(school: school, wire: notLogged, session: EduPageSecret("s"), pause: .zero).send(.timetableList(year: 2026))
        }
    }
}

@Suite("EduPage steps")
struct EduPageConnectingTests {
    @Test func publishedSchoolToPreviewWithChanges() async throws {
        let wire = try FakeWire.published()
        var steps = connecting(wire)
        try await steps.openSchool(today: today)
        #expect(steps.flow.step == .chooseClass && steps.error == nil)
        #expect(wire.paths.count == 3 && wire.paths[0] == "/timetable/")
        let (done, preview) = try await previewed(try FakeWire.published())
        #expect(done.flow.step == .preview && preview.snapshot.timetable?.lessons.isEmpty == false)
        #expect(preview.snapshot.changes != nil && preview.snapshot.grades == nil && preview.leftOutSignedIn == 0)
        _ = steps
    }

    @Test func invalidUnknownPrivateAndNothingPublished() async throws {
        var invalid = connecting(try FakeWire.published(), school: "not a school!")
        try await invalid.openSchool(today: today)
        #expect(invalid.error == .invalidSchool)
        let missing = FakeWire { _ in EduPageAnswer(status: 302, location: "https://www.edupage.org/") }
        var unknown = connecting(missing, school: "nope")
        try await unknown.openSchool(today: today)
        #expect(unknown.error == .schoolNotFound && missing.requests.count == 1)
        var closed = connecting(try FakeWire.published(list: "private-list"))
        try await closed.openSchool(today: today)
        #expect(closed.flow.step == .signInRequired && closed.error == nil)
        var hidden = connecting(try FakeWire.published(list: "hidden-list"))
        try await hidden.openSchool(today: today)
        #expect(hidden.flow.step == .nothingPublished)
    }

    @Test func aBrokenWeekOfChangesLeavesOnlyTheChangesOut() async throws {
        let wire = try FakeWire.published { path in path.contains("curentttGetData") ? EduPageAnswer(status: 503) : nil }
        let (_, preview) = try await previewed(wire)
        #expect(preview.snapshot.changes == nil && preview.snapshot.timetable?.lessons.isEmpty == false)
    }

    @Test func wrongPasswordSendsOneRequestAndForgetsIt() async throws {
        let wire = FakeWire { _ in EduPageAnswer(status: 200, body: data(#"{"users":[]}"#)) }
        var steps = connecting(wire)
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(steps.error == .wrongPassword && wire.requests.count == 1 && steps.takeLogin() == nil)
        let captcha = FakeWire { _ in EduPageAnswer(status: 200, body: data(#"{"captcha":true}"#)) }
        var asked = connecting(captcha)
        try await asked.signIn(name: "pupil", password: EduPageSecret("x"))
        #expect(asked.error == .captcha && captcha.requests.count == 1)
    }

    @Test func signInWithSecondFactorConfirmedInTheApp() async throws {
        let polls = Counter()
        let wire = FakeWire { request in
            let path = FakeWire.route(request)
            switch true {
            case path == "/login/mauth":
                return EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"CANARY-session-1","typ":"Student","need2fa":"1"}]}"#))
            case path.contains("akcia=getToken"): return EduPageAnswer(status: 200, body: data(#"{"token":"CANARY-token-1"}"#))
            case path.contains("akcia=login") && polls.value == 0:
                return EduPageAnswer(status: 200, cookies: ["PHPSESSID": EduPageSecret("CANARY-session-2")], body: data(#"{"status":"OK","need2fa":"1"}"#))
            case path == "/login/twofactor": return EduPageAnswer(status: 200, body: data(#"<script>var props = {"deviceNames":["Phone"],"email":"p***@x.sk"};</script>"#))
            case path.contains("sendEmail"): return EduPageAnswer(status: 200, body: data(#"{"status":"OK"}"#))
            case path.contains("checkIfConfirmed"):
                polls.add()
                return EduPageAnswer(status: 200, body: data(polls.value < 3 ? #"{"status":"wait"}"# : #"{"status":"ok","data":"CANARY-2fa-1"}"#))
            case path.contains("akcia=login"): return EduPageAnswer(status: 200, body: data(#"{"status":"OK"}"#))
            default: return EduPageAnswer(status: 404)
            }
        }
        var steps = connecting(wire)
        steps.keepsLogin = true   // "Stay signed in" on: the password is handed over at the end
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(steps.flow.step == .secondFactor(EduPageSignIn.SecondFactor(deviceNames: ["Phone"], email: "p***@x.sk")))
        // The web login started without the mobile login's session.
        #expect(wire.requests[1].headers["Cookie"] == nil)
        // The code was asked, then Back and a new sign-in: the new page has no code field and waits for the app again.
        #expect(try await steps.sendEmailCode() == nil && steps.emailCodeSent)
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(!steps.emailCodeSent && steps.waitsForApp)
        try await steps.waitForConfirmation { _ in }
        #expect(steps.flow.step == .chooseParts && polls.value == 3 && steps.error == nil)
        #expect(await steps.session?.value == "CANARY-session-2")
        // The confirmation secret went only into the finishing request.
        let finish = try #require(wire.requests.last)
        #expect(String(decoding: finish.body ?? Data(), as: UTF8.self).contains("CANARY-2fa-1"))
        // S12: neither secret shows when the steps are printed.
        let printed = "\(steps) \(String(reflecting: steps)) \(Mirror(reflecting: steps).children.map { "\($0.value)" })"
        #expect(!printed.contains("CANARY"))
        let login = steps.takeLogin()
        #expect(login?.password.value == "CANARY-password-1" && steps.takeLogin() == nil)
    }

    @Test func secondFactorByEmailAndExpiry() async throws {
        let wire = FakeWire { request in
            let path = FakeWire.route(request)
            if path.contains("sendEmail") { return EduPageAnswer(status: 200, body: data(#"{"status":"wait","data":{"retryInSeconds":30}}"#)) }
            if path.contains("checkIfConfirmed") { return EduPageAnswer(status: 200, body: data(#"{"status":"wait"}"#)) }
            if path.contains("akcia=login") { return EduPageAnswer(status: 200, body: data(#"{"status":"OK","session":"CANARY-session-3"}"#)) }
            return EduPageAnswer(status: 404)
        }
        var steps = EduPageConnecting(wire: wire, flow: EduPageFlow(resuming: try EduPageSchool(input: "school-a"), selection: nil, parts: []),
                                      pause: .zero)
        #expect(try await steps.sendEmailCode() == 30 && !steps.emailCodeSent)
        try await steps.waitForConfirmation { _ in }
        #expect(steps.error == .secondFactorExpired && wire.paths.filter { $0.contains("checkIfConfirmed") }.count == 100)
        try await steps.confirm(code: " 123456 ")
        let body = String(decoding: wire.requests.last?.body ?? Data(), as: UTF8.self)
        #expect(body.contains("123456"))
    }

    /// The code field shows only after the code was really sent: not when the request failed.
    @Test func emailCodeFieldOnlyAfterTheCodeWasSent() async throws {
        let tries = Counter()
        let wire = FakeWire { request in
            guard FakeWire.route(request).contains("sendEmail") else { return EduPageAnswer(status: 404) }
            tries.add()   // the first answer is broken, the second sends the code
            return EduPageAnswer(status: 200, body: data(tries.value == 1 ? #"{"status":"error"}"# : #"{"status":"OK"}"#))
        }
        var steps = EduPageConnecting(wire: wire, flow: EduPageFlow(resuming: try EduPageSchool(input: "school-a"), selection: nil, parts: []),
                                      pause: .zero)
        #expect(try await steps.sendEmailCode() == nil && steps.error != nil && !steps.emailCodeSent)
        #expect(try await steps.sendEmailCode() == nil && steps.error == nil && steps.emailCodeSent)
    }

    @Test func cancellingStopsEveryStep() async throws {
        let wire = FakeWire { _ in throw URLError(.cancelled) }
        var steps = connecting(wire)
        await #expect(throws: CancellationError.self) { try await steps.openSchool(today: today) }
        await #expect(throws: CancellationError.self) { try await steps.signIn(name: "n", password: EduPageSecret("p")) }
        await #expect(throws: CancellationError.self) { try await steps.sendEmailCode() }
        await #expect(throws: CancellationError.self) { try await steps.confirm(code: "1") }
        await #expect(throws: CancellationError.self) { try await steps.readTimetable(today: today) }
        await #expect(throws: CancellationError.self) { try await steps.waitForConfirmation { _ in throw CancellationError() } }
        // Groups (dated weeks) and the preview after a published read.
        let published = try FakeWire.published()
        var groups = connecting(published)
        try await groups.openSchool(today: today)
        groups.flow.chooseClass("c1")
        let task = Task { [groups] in
            var copy = groups
            withUnsafeCurrentTask { $0?.cancel() }
            return try await copy.preview(today: today)
        }
        await #expect(throws: CancellationError.self) { try await task.value }
        #expect(steps.error == nil)
    }

    @Test func parentAccountsGetOnlyTheTimetable() async throws {
        let wire = try FakeWire.published { path in
            path == "/login/mauth" ? EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Rodic5","edupage":"school-a","esid":"s","typ":"Rodic"}]}"#)) : nil
        }
        var steps = connecting(wire)
        try await steps.signIn(name: "parent", password: EduPageSecret("p"))
        #expect(steps.isParent && steps.flow.step == .chooseParts)
        try await steps.confirmParts(today: today)
        #expect(steps.flow.parts.isDisjoint(with: [.grades, .homework, .exams]) && steps.flow.step == .chooseClass)
        #expect(!wire.paths.contains { $0.hasPrefix("/znamky") || $0.hasPrefix("/exam") || $0.contains("switchchild") })
    }
}

@Suite("EduPage refresh")
struct EduPageRefreshTests {
    func connection() async throws -> EduPageConnection {
        let (steps, preview) = try await previewed(try FakeWire.published())
        return EduPageConnection(school: try EduPageSchool(input: "school-a"), selection: try #require(steps.flow.selection), account: nil,
                                 parts: [.timetable, .changes], staySignedIn: false, previous: preview.snapshot, at: Date(timeIntervalSince1970: 0))
    }

    static let account = try! EduPageSignIn.accounts(answer: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"x","typ":"Student"}]}"#))[0].account

    @Test func refreshReadsTheSameScopeAgain() async throws {
        let connection = try await connection()
        let result = try await EduPageRefresh.run(connection, wire: try FakeWire.published(), session: nil, savedLogin: nil, today: today, pause: .zero)
        #expect(result.snapshot == connection.previous && result.newSession == nil && result.snapshot.scope == connection.scope)
    }

    @Test func refreshProblems() async throws {
        let connection = try await connection()
        await #expect(throws: EduPageConnection.Problem.schoolPrivate) {
            try await EduPageRefresh.run(connection, wire: try FakeWire.published(list: "private-list"), session: nil, savedLogin: nil, today: today, pause: .zero)
        }
        await #expect(throws: EduPageConnection.Problem.nothingPublished) {
            try await EduPageRefresh.run(connection, wire: try FakeWire.published(list: "hidden-list"), session: nil, savedLogin: nil, today: today, pause: .zero)
        }
        var gone = connection
        gone.selection.className = "9.Z"
        await #expect(throws: EduPageConnection.Problem.classNotFound) {
            try await EduPageRefresh.run(gone, wire: try FakeWire.published(), session: nil, savedLogin: nil, today: today, pause: .zero)
        }
        var renamed = connection
        renamed.selection.groups = renamed.selection.groups.mapValues { _ in "Group Z" }
        await #expect(throws: EduPageConnection.Problem.groupsChanged) {
            try await EduPageRefresh.run(renamed, wire: try FakeWire.published(), session: nil, savedLogin: nil, today: today, pause: .zero)
        }
        let offline = FakeWire { _ in throw URLError(.notConnectedToInternet) }
        await #expect(throws: EduPageConnection.Problem.unreachable) {
            try await EduPageRefresh.run(connection, wire: offline, session: nil, savedLogin: nil, today: today, pause: .zero)
        }
    }

    /// A dead session: one sign-in with the saved password, never more; none when EduPage refused it before (S5).
    @Test func deadSessionSignsInAtMostOnce() async throws {
        var connection = try await connection()
        connection.account = Self.account
        connection.staySignedIn = true
        let dead: @Sendable (String) -> EduPageAnswer? = { path in
            if path == "/login/mauth" { return EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"CANARY-session-new","typ":"Student"}]}"#)) }
            return nil
        }
        let expired = Counter()
        // The first list request finds the session dead; after the new sign-in everything works.
        let wire = try FakeWire.published { path in
            if let answer = dead(path) { return answer }
            if path.contains("getTTViewerData"), expired.value == 0 { expired.add(); return EduPageAnswer(status: 302, location: "/login/") }
            return nil
        }
        let login = (name: "pupil", password: EduPageSecret("CANARY-password-1"))
        let result = try await EduPageRefresh.run(connection, wire: wire, session: EduPageSecret("CANARY-session-old"), savedLogin: login,
                                                  today: today, pause: .zero)
        #expect(result.newSession?.value == "CANARY-session-new" && wire.paths.filter { $0 == "/login/mauth" }.count == 1)
        // Always dead with a session: exactly one sign-in; then the published timetable without it (H2).
        let sessionDead: @Sendable (String, EduPageWireRequest) -> EduPageAnswer? = { path, request in
            path.contains("getTTViewerData") && FakeWire.hasSession(request) ? EduPageAnswer(status: 302, location: "/login/") : nil
        }
        let always = try FakeWire.published(request: { path, request in dead(path) ?? sessionDead(path, request) })
        let fallback = try await EduPageRefresh.run(connection, wire: always, session: EduPageSecret("s"), savedLogin: login, today: today, pause: .zero)
        #expect(fallback.partsProblem == .signInForParts && fallback.newSession == nil && !fallback.passwordRefused)
        #expect(always.paths.filter { $0 == "/login/mauth" }.count == 1)
        // A refused password: one request, then nothing until the user signs in; the published timetable still comes.
        let refusing = try FakeWire.published(request: { path, request in
            path == "/login/mauth" ? EduPageAnswer(status: 200, body: data(#"{"users":[]}"#)) : sessionDead(path, request)
        })
        let refused = try await EduPageRefresh.run(connection, wire: refusing, session: EduPageSecret("s"), savedLogin: login, today: today, pause: .zero)
        #expect(refused.passwordRefused && refused.partsProblem == .signInForParts)
        _ = connection.recordRefresh(refused, applied: .applied, at: Date())
        #expect(connection.autoSignInBlocked && !connection.isPaused)
        _ = try await EduPageRefresh.run(connection, wire: refusing, session: EduPageSecret("s"), savedLogin: login, today: today, pause: .zero)
        #expect(refusing.paths.filter { $0 == "/login/mauth" }.count == 1)
        // A private school: no published timetable to fall back on, so "sign in again" (or the refused password) stands.
        let closedRefusing = try FakeWire.published(list: "private-list", request: { path, _ in
            path == "/login/mauth" ? EduPageAnswer(status: 200, body: data(#"{"users":[]}"#)) : nil
        })
        var fresh = try await self.connection()
        fresh.account = Self.account
        fresh.staySignedIn = true
        // The refusal travels with the error (the app deletes the password and stops signing in by itself).
        let failed = await #expect(throws: EduPageRefresh.FailedAfterSignIn.self) {
            try await EduPageRefresh.run(fresh, wire: closedRefusing, session: EduPageSecret("s"), savedLogin: login, today: today, pause: .zero)
        }
        #expect(failed?.problem == .passwordRefused && failed?.passwordRefused == true && failed?.stopAutoSignIn == true)
    }

    @Test func policyFileAndCanaries() async throws {
        var connection = try await connection()
        let start = Date(timeIntervalSince1970: 0)
        #expect(!connection.isDue(now: start.addingTimeInterval(5 * 3600)) && connection.isDue(now: start.addingTimeInterval(6 * 3600 + 1)))
        connection.failed(.unreachable, at: start.addingTimeInterval(7 * 3600))
        #expect(!connection.isDue(now: start.addingTimeInterval(7.5 * 3600)) && connection.isDue(now: start.addingTimeInterval(8 * 3600 + 1)))
        connection.failed(.unreachable, at: start)
        connection.failed(.unreachable, at: start)
        #expect(connection.isPaused && !connection.isDue(now: start.addingTimeInterval(100 * 3600)))
        connection.succeeded(at: start, snapshot: connection.previous!, selection: connection.selection)
        connection.failed(.groupsChanged, at: start)
        #expect(connection.isPaused && connection.failures == 0)
        // S13: the file holds its fixed keys and no secret.
        connection.account = Self.account
        let json = try JSONEncoder().encode(connection)
        let keys = Set(try #require(try JSONSerialization.jsonObject(with: json) as? [String: Any]).keys)
        #expect(keys == ["school", "selection", "account", "parts", "staySignedIn", "autoSignInBlocked", "lastSuccess", "lastAttempt",
                         "failures", "problem", "previous"])
        #expect(!String(decoding: json, as: UTF8.self).contains("CANARY") && !"\(connection)".contains("CANARY"))
        #expect(try JSONDecoder().decode(EduPageConnection.self, from: json) == connection)
        // Delete: nothing from EduPage stays in the snapshot that removes it.
        var full = try #require(connection.previous)
        full.grades = SchoolPart(items: [SchoolGrade(externalID: "g", subjectID: "Maths", title: "CANARY-grade", valueHundredths: 100,
                                                     weightHundredths: 100, date: today)])
        let emptied = EduPageConnection.emptied(full)
        #expect(emptied.timetable?.lessons.isEmpty == true && emptied.changes?.items.isEmpty == true && emptied.grades?.items.isEmpty == true)
        #expect(EduPageConnection.withoutSignedInParts(full).grades?.items.isEmpty == true)
        for problem in EduPageConnection.Problem.allCases { #expect(EnglishCatalog.values[problem.l10nKey] != nil, "\(problem)") }
    }
}

private final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    var value: Int { lock.withLock { count } }
    func add() { lock.withLock { count += 1 } }
}

/// The made-up school of the screenshot routes reaches every screen they show.
@Suite("EduPage fixture school")
struct EduPageFixtureTests {
    func steps(_ mode: EduPageFixtureWire.Mode) -> EduPageConnecting {
        var steps = EduPageConnecting(wire: EduPageFixtureWire(mode: mode, delay: .zero), pause: .zero)
        steps.flow.schoolInput = EduPageFixtureWire.school
        return steps
    }

    @Test func publishedToPreview() async throws {
        // A pasted full address works as well as the name alone.
        var pasted = steps(.published)
        pasted.flow.schoolInput = " https://\(EduPageFixtureWire.school).edupage.org/timetable/view.php?num=1#x "
        try await pasted.openSchool(today: today)
        #expect(pasted.flow.step == .chooseClass && pasted.flow.school?.subdomain == EduPageFixtureWire.school)
        var steps = steps(.published)
        try await steps.openSchool(today: today)
        #expect(steps.flow.step == .chooseClass && steps.flow.classes.count == 6)
        steps.flow.chooseClass("c1")
        #expect(steps.flow.step == .chooseGroups && steps.flow.divisions.count == 2)
        // Section titles: the subjects each split is about.
        #expect(steps.flow.divisions.map { steps.flow.subjects(of: $0) } == [["Chemistry"], ["English"]])
        for division in steps.flow.divisions { steps.flow.setGroup(division.groups[0].id, in: division) }
        try await steps.confirmGroups(today: today)
        #expect(steps.flow.step == .preview && steps.flow.selection?.weekAnchor != nil && steps.error == nil)
        let preview = try #require(try await steps.preview(today: today))
        #expect((preview.snapshot.timetable?.lessons.count ?? 0) > 20 && preview.snapshot.changes?.items.isEmpty == false)
        var week = self.steps(.noDatedWeeks)
        try await week.openSchool(today: today)
        week.flow.chooseClass("c1")
        try await week.confirmGroups(today: today)
        #expect(week.flow.step == .chooseWeek)
    }

    @Test func closedErrorsAndSignIn() async throws {
        for (mode, step) in [(EduPageFixtureWire.Mode.privateSchool, EduPageFlow.Step.signInRequired), (.nothingPublished, .nothingPublished)] {
            var closed = steps(mode)
            try await closed.openSchool(today: today)
            #expect(closed.flow.step == step)
        }
        for (mode, error) in [(EduPageFixtureWire.Mode.notFound, EduPageError.schoolNotFound), (.offline, .unreachable)] {
            var failing = steps(mode)
            try await failing.openSchool(today: today)
            #expect(failing.error == error)
        }
        for (mode, error) in [(EduPageFixtureWire.Mode.wrongPassword, EduPageError.wrongPassword), (.captcha, .captcha)] {
            var refused = steps(mode)
            try await refused.signIn(name: "alex", password: EduPageSecret("x"))
            #expect(refused.error == error)
        }
        var twoFactor = steps(.secondFactor)
        try await twoFactor.signIn(name: "alex", password: EduPageSecret("x"))
        #expect(twoFactor.flow.step == .secondFactor(EduPageSignIn.SecondFactor(deviceNames: ["iPhone"], email: "a***@example.org")))
        var two = steps(.twoAccounts)
        try await two.signIn(name: "alex", password: EduPageSecret("x"))
        #expect(two.flow.step == .chooseAccount && two.flow.accounts.count == 2)
        var one = steps(.published)
        try await one.signIn(name: "alex", password: EduPageSecret("x"))
        #expect(one.flow.step == .chooseParts)
        try await one.confirmParts(today: today)
        one.flow.chooseClass("c2")
        let preview = try #require(try await one.preview(today: today))
        #expect(preview.snapshot.grades?.items.count == 1 && preview.snapshot.tasks?.items.count == 1 && preview.snapshot.exams?.items.count == 1)
    }
}


/// The independent review's findings (2027-01-01), as tests.
@Suite("EduPage review findings")
struct EduPageReviewTests {
    static let account = try! EduPageSignIn.accounts(answer: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"x","typ":"Student"}]}"#))[0].account

    func connection(parts: Set<EduPageFlow.Part> = [.timetable, .changes]) async throws -> EduPageConnection {
        let (steps, preview) = try await previewed(try FakeWire.published())
        return EduPageConnection(school: try EduPageSchool(input: "school-a"), selection: try #require(steps.flow.selection), account: nil,
                                 parts: parts, staySignedIn: false, previous: preview.snapshot, at: Date(timeIntervalSince1970: 0))
    }

    /// M1: a name that does not resolve on a refresh is a network problem that is retried, not "nothing published" for good.
    @Test func dnsFailureOnRefreshIsUnreachable() async throws {
        let wire = FakeWire { _ in throw URLError(.cannotFindHost) }
        await #expect(throws: EduPageConnection.Problem.unreachable) {
            try await EduPageRefresh.run(try await connection(), wire: wire, session: nil, savedLogin: nil, today: today, pause: .zero)
        }
        #expect(!EduPageConnection.Problem.unreachable.pausesRefresh)
        var connect = connecting(FakeWire { _ in throw URLError(.cannotFindHost) })
        try await connect.openSchool(today: today)
        #expect(connect.error == .schoolNotFound)   // while connecting it is said
    }

    /// H2: a dead session on the grades page still brings the published timetable; grades stay as they are, and the problem
    /// does not pause refreshing.
    @Test func deadSessionOnGradesKeepsThePublishedTimetable() async throws {
        var connection = try await connection(parts: Set(EduPageFlow.Part.allCases))
        connection.account = Self.account
        let wire = try FakeWire.published { path in path.hasPrefix("/znamky") ? EduPageAnswer(status: 302, location: "/login/") : nil }
        let result = try await EduPageRefresh.run(connection, wire: wire, session: EduPageSecret("s"), savedLogin: nil, today: today, pause: .zero)
        #expect(result.partsProblem == .signInForParts && result.snapshot.grades == nil && result.snapshot.tasks == nil)
        #expect(result.snapshot.timetable?.lessons.isEmpty == false)
        #expect(wire.requests.last?.headers["Cookie"] != "PHPSESSID=s")   // the last reads went without the dead session
        _ = connection.recordRefresh(result, applied: .applied, at: Date())
        #expect(connection.problem == .signInForParts && !connection.isPaused && connection.isDue(now: Date().addingTimeInterval(7 * 3600)))
        // A private school cannot be read without the session: then it is "sign in again".
        await #expect(throws: EduPageConnection.Problem.sessionExpired) {
            try await EduPageRefresh.run(connection, wire: try FakeWire.published(list: "private-list"), session: EduPageSecret("s"),
                                         savedLogin: nil, today: today, pause: .zero)
        }
    }

    /// M4: signed in again and the school still says `asklogin`: this account has no timetable (an own message, no loop).
    @Test func signedInButStillPrivate() async throws {
        var connection = try await connection()
        connection.account = Self.account
        connection.staySignedIn = true
        let privateList = try fixture("private-list")
        let wire = try FakeWire.published { path in
            if path == "/login/mauth" { return EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"new","typ":"Student"}]}"#)) }
            return path.contains("getTTViewerData") ? EduPageAnswer(status: 200, body: privateList) : nil
        }
        // The fresh session comes along (it is kept, S5).
        let failed = await #expect(throws: EduPageRefresh.FailedAfterSignIn.self) {
            try await EduPageRefresh.run(connection, wire: wire, session: EduPageSecret("old"), savedLogin: ("pupil", EduPageSecret("pw")),
                                         today: today, pause: .zero)
        }
        #expect(failed?.problem == .accountNoTimetable && failed?.newSession?.value == "new")
        #expect(EduPageConnection.Problem.accountNoTimetable.pausesRefresh)
    }

    /// L3: another school after Back starts from the class list again; nothing of the old school stays.
    @Test func newSchoolStartsAgain() async throws {
        var steps = connecting(try FakeWire.published())
        try await steps.openSchool(today: today)
        steps.flow.chooseClass("c1")
        steps.flow.schoolInput = "school-b"
        try await steps.openSchool(today: today)
        #expect(steps.flow.step == .chooseClass && steps.flow.selection == nil && steps.flow.school?.subdomain == "school-b")
    }

    /// L4: a login answer for another school than the one typed is confirmed by the user before anything goes there.
    @Test func anotherSchoolIsConfirmedFirst() async throws {
        let wire = FakeWire { _ in
            EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-z","esid":"s","typ":"Student","need2fa":"1"}]}"#))
        }
        var steps = connecting(wire)
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(steps.flow.step == .chooseAccount && wire.requests.count == 1)
    }

    /// L1: without "Stay signed in" the password is gone as soon as the sign-in no longer needs it.
    @Test func passwordGoesAfterUse() async throws {
        let wire = FakeWire { _ in EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"s","typ":"Student"}]}"#)) }
        var steps = connecting(wire)
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(steps.flow.step == .chooseParts && steps.takeLogin() == nil)
        #expect(!"\(steps) \(String(reflecting: steps))".contains("CANARY"))
    }

    /// M2: Change Class never imports the same pupil's grades twice; a grade the user touched stays.
    @Test func changeClassRetiresTheOldGrades() throws {
        func snap(_ scope: String, grades: [String]) -> SchoolSnapshot {
            SchoolSnapshot(source: "edupage", scope: scope, name: scope, subjects: [SchoolSubject(externalID: "m", name: "Maths")],
                           timetable: SchoolTimetable(periods: [SchoolPeriod(externalID: "1", label: "1", start: LocalTime("08:00")!, end: LocalTime("08:45")!)],
                                                      days: Weekday.workweek,
                                                      lessons: [SchoolLesson(externalID: "a", subjectID: "m", weekday: .tuesday, periodID: "1", room: "R1")]),
                           grades: SchoolPart(items: grades.map { SchoolGrade(externalID: $0, subjectID: "m", title: "Test " + $0, valueHundredths: 100, date: today) }))
        }
        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5C)
        func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        let a = snap("school-a|class:1.A", grades: ["g1", "g2"]), b = snap("school-a|class:1.B", grades: ["g1", "g2"])
        try apply(.applySchoolSync(previous: nil, current: a, today: today))
        let count = { db.grades.filter { !$0.isDeleted && $0.title.hasPrefix("Test") }.count }
        #expect(count() == 2)
        // The user adds a note-like change to one grade (another weight): it stays when the school's copy goes.
        var touched = try #require(db.grades.first { !$0.isDeleted && $0.title == "Test g2" })
        touched.weightHundredths = 200
        try apply(.upsert(touched))
        let old = SchoolSyncPlanner.timetableID(source: "edupage", scope: a.scope)
        try apply(.applySchoolSync(previous: nil, current: b, retiring: a, replacing: old, confirmed: true, today: today))
        #expect(count() == 3, "two new ones plus the one the user touched, never four")
    }

    /// The decisions EduPageSync follows: secrets after a connect, secrets at launch, failures while in the background.
    @Test func syncDecisions() async throws {
        #expect(EduPageConnection.keptLogin(signedIn: false, finishedSignIn: true, staySignedIn: true) == .deleteAll)
        #expect(EduPageConnection.keptLogin(signedIn: true, finishedSignIn: false, staySignedIn: false) == .keepSession)
        #expect(EduPageConnection.keptLogin(signedIn: true, finishedSignIn: true, staySignedIn: true) == .saveLogin)
        #expect(EduPageConnection.keptLogin(signedIn: true, finishedSignIn: true, staySignedIn: false) == .deleteLogin)
        #expect(EduPageConnection.FileAtLaunch.missing.deletesSecrets && !EduPageConnection.FileAtLaunch.unreadable.deletesSecrets
                && !EduPageConnection.FileAtLaunch.present.deletesSecrets)
        var connection = try await connection()
        let background = connection.recordFailure(.unreachable, appActive: false, at: Date())
        #expect(!background && connection.failures == 0)
        let foreground = connection.recordFailure(.unreachable, appActive: true, at: Date())
        #expect(foreground && connection.failures == 1)
        let result = EduPageRefresh.Result(snapshot: connection.previous!, selection: connection.selection, newSession: nil)
        let asks = connection.recordRefresh(result, applied: .suspicious, at: Date())
        #expect(asks && connection.failures == 1)   // ask first, nothing recorded as success
        let asksAgain = connection.recordRefresh(result, applied: .applied, at: Date())
        #expect(!asksAgain && connection.failures == 0 && connection.problem == nil)
        var refused = result
        refused.passwordRefused = true
        _ = connection.recordRefresh(refused, applied: .applied, at: Date())
        #expect(connection.autoSignInBlocked)
    }
}

/// H1 (review): a refresh that could not read a part (a week of changes failed) keeps that part of `previous`, so a school change
/// the user deleted does not come back at the next full read.
@Suite("EduPage unread parts")
struct EduPageUnreadPartTests {
    @Test func aDeletedChangeStaysDeletedAcrossAnUnreadRefresh() throws {
        let scope = "school-a|class:c1"
        func snap(changes: SchoolPart<SchoolChange>?) -> SchoolSnapshot {
            SchoolSnapshot(source: "edupage", scope: scope, name: "1.A", subjects: [SchoolSubject(externalID: "m", name: "Maths")],
                           timetable: SchoolTimetable(periods: [SchoolPeriod(externalID: "1", label: "1", start: LocalTime("08:00")!, end: LocalTime("08:45")!)],
                                                      days: Weekday.workweek,
                                                      lessons: [SchoolLesson(externalID: "a", subjectID: "m", weekday: .tuesday, periodID: "1", room: "R1")]),
                           changes: changes)
        }
        let range = LocalDateRange(start: today, end: today.adding(days: 13))
        let withChange = snap(changes: SchoolPart(items: [SchoolChange(externalID: "x", date: today.adding(days: 1), kind: .cancel, lessonID: "a")], range: range))
        let unread = snap(changes: nil)
        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5C)
        func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        try apply(.applySchoolSync(previous: nil, current: withChange, today: today))
        let changeID: ScheduleOverride.ID = SchoolSyncPlanner.id("change", "x", source: "edupage", scope: scope)
        try apply(.delete(changeID))
        var connection = EduPageConnection(school: try EduPageSchool(input: "school-a"), selection: EduPageBase.Selection(className: "1.A"),
                                           account: nil, parts: [.timetable, .changes], staySignedIn: false, previous: withChange, at: Date())
        try apply(.applySchoolSync(previous: connection.previous, current: unread, today: today))
        connection.succeeded(at: Date(), snapshot: unread, selection: connection.selection)
        #expect(connection.previous?.changes == withChange.changes)
        try apply(.applySchoolSync(previous: connection.previous, current: withChange, today: today))
        #expect(db.overrides.first { $0.id == changeID }?.isDeleted == true, "the user's deletion stays")
    }
}

/// The second review round (2027-01-01): automatic sign-in, kept grades, a missing session.
@Suite("EduPage review round 2")
struct EduPageReviewRound2Tests {
    static let account = EduPageReviewTests.account

    func connection(parts: Set<EduPageFlow.Part>) async throws -> EduPageConnection {
        let (steps, preview) = try await previewed(try FakeWire.published())
        return EduPageConnection(school: try EduPageSchool(input: "school-a"), selection: try #require(steps.flow.selection),
                                 account: Self.account, parts: parts, staySignedIn: true, previous: preview.snapshot,
                                 at: Date(timeIntervalSince1970: 0))
    }

    /// S5: a second factor, an unknown account or a fresh session dead on the grades page stop the automatic sign-in until the
    /// user signs in; the published timetable still comes every 6 hours, the password goes once.
    @Test(arguments: [#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"n","typ":"Student","need2fa":"1"}]}"#,
                      #"{"users":[{"userid":"Other","edupage":"school-a","esid":"n","typ":"Student"}]}"#,
                      #"{"users":[{"userid":"Student1","edupage":"school-a","esid":"n","typ":"Student"}]}"#])
    func failedAutoSignInIsNotRepeated(answer: String) async throws {
        var connection = try await connection(parts: Set(EduPageFlow.Part.allCases))
        let wire = try FakeWire.published { path in
            if path == "/login/mauth" { return EduPageAnswer(status: 200, body: data(answer)) }
            return path.hasPrefix("/znamky") ? EduPageAnswer(status: 302, location: "/login/") : nil   // every session dead there
        }
        let login = (name: "pupil", password: EduPageSecret("CANARY-password-1"))
        var now = Date(timeIntervalSince1970: 0)
        for _ in 0..<3 {
            now = now.addingTimeInterval(7 * 3600)
            #expect(connection.isDue(now: now))
            let result = try await EduPageRefresh.run(connection, wire: wire, session: EduPageSecret("dead"), savedLogin: login,
                                                      today: today, pause: .zero)
            #expect(result.partsProblem == .signInForParts && result.snapshot.timetable?.lessons.isEmpty == false)
            _ = connection.recordRefresh(result, applied: .applied, at: now)
        }
        #expect(wire.paths.filter { $0 == "/login/mauth" }.count == 1 && connection.autoSignInBlocked && !connection.isPaused)
        connection.signedIn(Self.account, staySignedIn: true)
        #expect(!connection.autoSignInBlocked)
    }

    /// An unlocked phone whose session item is gone: the same way as a dead session (timetable goes on, signInForParts).
    @Test func missingSessionKeepsThePublishedTimetable() async throws {
        let connection = try await connection(parts: Set(EduPageFlow.Part.allCases))
        let wire = try FakeWire.published()
        let result = try await EduPageRefresh.run(connection, wire: wire, session: nil, savedLogin: nil, today: today, pause: .zero)
        #expect(result.partsProblem == .signInForParts && result.snapshot.grades == nil && !wire.requests.contains { FakeWire.hasSession($0) })
        // With a saved password: the one automatic sign-in.
        let signIn = try FakeWire.published { path in
            path == "/login/mauth" ? EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"CANARY-session-new","typ":"Student"}]}"#)) : nil
        }
        var published = connection
        published.parts = [.timetable, .changes]
        let renewed = try await EduPageRefresh.run(published, wire: signIn, session: nil, savedLogin: ("pupil", EduPageSecret("pw")),
                                                   today: today, pause: .zero)
        #expect(renewed.newSession?.value == "CANARY-session-new" && renewed.partsProblem == nil)
    }

    private func snap(_ scope: String, grades: Bool) -> SchoolSnapshot {
        SchoolSnapshot(source: "edupage", scope: scope, name: scope, subjects: [SchoolSubject(externalID: "m", name: "Maths")],
                       timetable: SchoolTimetable(periods: [SchoolPeriod(externalID: "1", label: "1", start: LocalTime("08:00")!, end: LocalTime("08:45")!)],
                                                  days: Weekday.workweek,
                                                  lessons: [SchoolLesson(externalID: "a", subjectID: "m", weekday: .tuesday, periodID: "1", room: "R1")]),
                       grades: grades ? SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "m", title: "Kept", valueHundredths: 100, date: today)]) : nil)
    }

    /// Change Class retires only what the new connection reads: grades it does not read (not signed in, parent, part off) stay.
    @Test func changeClassKeepsGradesItDoesNotRead() throws {
        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5C)
        func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        let old = snap("school-a|class:1.A", grades: true)
        try apply(.applySchoolSync(previous: nil, current: old, today: today))
        try apply(.applySchoolSync(previous: nil, current: snap("school-a|class:1.B", grades: false), retiring: old, confirmed: true, today: today))
        #expect(db.grades.filter { !$0.isDeleted && $0.title == "Kept" }.count == 1)
    }

    /// Sign Out with Keep: the grades, homework and tests are the user's own from then on, so the snapshot forgets them.
    @Test func signOutKeepForgetsTheSignedInParts() async throws {
        var connection = try await connection(parts: Set(EduPageFlow.Part.allCases))
        let scope = connection.scope
        connection.previous?.grades = snap(scope, grades: true).grades
        connection.signedOut()
        #expect(connection.previous?.grades == nil && connection.previous?.tasks == nil && connection.previous?.exams == nil)
        #expect(connection.previous?.timetable != nil && connection.account == nil)
    }
}

/// Found by the Android port (2027-01-01), read from the Swift code: each as a test.
@Suite("EduPage port findings")
struct EduPagePortFindingsTests {
    /// Records what goes to the fixture school (two hosts: demo-school and demo-college).
    private final class Recording: EduPageWire, @unchecked Sendable {
        let inner = EduPageFixtureWire(delay: .zero)
        private let lock = NSLock()
        private var log: [EduPageWireRequest] = []
        var requests: [EduPageWireRequest] { lock.withLock { log } }
        func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
            lock.withLock { log.append(request) }
            return try await inner.send(request, maxBytes: maxBytes)
        }
    }

    /// 5 (security): Back from a school that was opened, another one typed, straight to Sign In: the password goes only to the
    /// school typed last, which is the one the sign-in page shows.
    @Test func signInGoesToTheSchoolTypedLast() async throws {
        let wire = Recording()
        var steps = EduPageConnecting(wire: wire, pause: .zero)
        steps.flow.schoolInput = EduPageFixtureWire.school
        try await steps.openSchool(today: today)
        steps.flow.chooseClass("c1")
        steps.flow.schoolInput = "demo-college"
        #expect(steps.flow.school == nil)   // the sign-in page shows the field with what was typed, not the old school
        steps.flow.startSignIn()
        try await steps.signIn(name: "alex", password: EduPageSecret("CANARY-password-1"))
        let logins = wire.requests.filter { $0.url.path.hasPrefix("/login") }.map { $0.url.host ?? "" }
        #expect(logins == ["demo-college.edupage.org"], "\(logins)")
        #expect(steps.flow.selection == nil && steps.flow.school?.subdomain == "demo-college")
    }

    /// The same with a website typed over the opened school: it is looked up first, no password goes out.
    @Test func signInWithAWebsiteTypedOverAnOpenedSchoolSendsNoPassword() async throws {
        let wire = Recording()
        var steps = EduPageConnecting(wire: wire, pause: .zero)
        steps.flow.schoolInput = EduPageFixtureWire.school
        try await steps.openSchool(today: today)
        for typed in ["www.demo-site.example", "not a school", ""] {
            steps.flow.schoolInput = typed
            steps.flow.startSignIn()
            try await steps.signIn(name: "alex", password: EduPageSecret("CANARY-password-1"))
            #expect(!wire.requests.contains { $0.url.path.hasPrefix("/login") }, "\(typed)")
        }
    }

    // MARK: Delete (EduPage, calendar links; MAIS reuses it)

    private static let scope = "school-a|class:1.A"
    private static func snap(_ lessons: [String]) -> SchoolSnapshot {
        SchoolSnapshot(source: "edupage", scope: scope, name: "1.A", subjects: [SchoolSubject(externalID: "m", name: "Maths")],
                       timetable: SchoolTimetable(periods: [SchoolPeriod(externalID: "1", label: "1", start: LocalTime("08:00")!, end: LocalTime("08:45")!)],
                                                  days: Weekday.workweek,
                                                  lessons: lessons.map { SchoolLesson(externalID: $0, subjectID: "m", weekday: .tuesday, periodID: "1", room: $0) }))
    }

    private struct Store {
        var db = SampleScenarios.secondary().database
        var clock = HybridLogicalClock(node: 0x5C)
        mutating func apply(_ m: DatabaseMutation) throws {
            clock.receive(db.latestTimestamp, now: SampleScenarios.referenceNow)
            db = try m.apply(to: db, clock: &clock, now: SampleScenarios.referenceNow)
        }
        var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: "edupage", scope: EduPagePortFindingsTests.scope) }
        var liveLessons: [Lesson] { db.lessons.filter { !$0.isDeleted && $0.timetableID == timetableID } }
    }

    /// 1: Delete takes every lesson the school ever brought through this connection, the past ones and ones an older answer
    /// brought too; the user's own lesson and homework stay.
    @Test func deleteTakesEveryLessonTheSchoolBrought() throws {
        var store = Store()
        let first = Self.snap(["a"]), second = Self.snap(["b"])
        try store.apply(.applySchoolSync(previous: nil, current: first, today: today))
        try store.apply(.applySchoolSync(previous: first, current: second, confirmed: true, today: today))   // "a" only ends yesterday
        let template = try #require(store.liveLessons.first)
        let own = Lesson(id: Lesson.ID(UUID()), meta: .created(at: .zero), timetableID: template.timetableID, subjectID: template.subjectID,
                         occurrence: .every(.friday), slot: template.slot)
        try store.apply(.upsert(own))
        try store.apply(.deleteSchoolData(previous: second, today: today))
        #expect(store.liveLessons.map(\.id) == [own.id], "left: \(store.liveLessons.map(\.room))")
    }

    private func touch(_ store: inout Store, room: String, _ edit: (inout Lesson) -> Void) throws -> Lesson.ID {
        var lesson = try #require(store.liveLessons.first { $0.room == room })
        edit(&lesson)
        try store.apply(.upsert(lesson))
        return lesson.id
    }
    private func lesson(_ store: Store, _ id: Lesson.ID) -> Lesson? { store.db.lessons.first { $0.id == id && !$0.isDeleted } }
    private func endsYesterday(_ lesson: Lesson?) -> Bool {
        if case .range(let range)? = lesson?.validity { return range.end == today.adding(days: -1) }
        return false
    }

    /// The Delete rule (SCHOOL_SYNC §5): a lesson with something of the user's on it (a note, a bring list, the user's own change
    /// on a day) ends yesterday, so its past stays; untouched ones go; nothing stays in the coming weeks.
    @Test func deleteKeepsThePastOfTouchedLessons() throws {
        var store = Store()
        let answer = Self.snap(["a", "b", "c", "d"])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let noted = try touch(&store, room: "a") { $0.notes = "bring the atlas" }
        let packed = try touch(&store, room: "b") { $0.bringList = ["calculator"] }
        let changed = try #require(store.liveLessons.first { $0.room == "c" }).id
        try store.apply(.upsert(ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero), timetableID: store.timetableID,
                                                 date: today.adding(days: 8), change: .modifyLesson(changed, LessonPatch(room: "Lab")))))
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        #expect(endsYesterday(lesson(store, noted)) && lesson(store, noted)?.notes == "bring the atlas")
        #expect(endsYesterday(lesson(store, packed)) && endsYesterday(lesson(store, changed)))
        #expect(!store.liveLessons.contains { $0.room == "d" })   // untouched: gone, past too
    }

    /// A touched lesson that has not started yet goes (it has no past to keep).
    @Test func deleteTakesATouchedLessonThatHasNotStarted() throws {
        var store = Store()
        var answer = Self.snap(["a"])
        answer.timetable?.lessons[0].validity = LocalDateRange(start: today.adding(days: 7), end: today.adding(days: 60))
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let noted = try touch(&store, room: "a") { $0.notes = "new course" }
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        #expect(lesson(store, noted) == nil)
    }

    /// Touched, ended lessons do not hide a Delete: connecting again brings the lessons back (from today), the past with the
    /// note stays.
    @Test func connectingAgainAfterDeleteWithATouchedLesson() throws {
        var store = Store()
        let answer = Self.snap(["a", "b"])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let noted = try touch(&store, room: "a") { $0.notes = "oral exam" }
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        let previous = SchoolSnapshot.previousForConnecting(known: nil, current: answer, database: store.db, today: today)
        #expect(previous != nil)
        try store.apply(.applySchoolSync(previous: previous, current: answer, confirmed: true, today: today))
        #expect(endsYesterday(lesson(store, noted)))
        let current = store.liveLessons.filter { !endsYesterday($0) }
        #expect(current.compactMap(\.room).sorted() == ["a", "b"], "\(store.liveLessons.map { ($0.room, $0.validity) })")
    }

    /// A second device attaching to a connected timetable, and Keep then connecting again, never bring back a lesson the user
    /// deleted by hand.
    @Test func aHandDeletedLessonNeverComesBack() throws {
        var store = Store()
        let answer = Self.snap(["a", "b"])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let b = try #require(store.liveLessons.first { $0.room == "b" })
        try store.apply(.delete(b.id))
        // Second device (no connection file, the synced timetable) or Remove with Keep, then connect again: previous unknown.
        let previous = SchoolSnapshot.previousForConnecting(known: nil, current: answer, database: store.db, today: today)
        #expect(previous == nil)
        try store.apply(.applySchoolSync(previous: previous, current: answer, confirmed: true, today: today))
        #expect(store.liveLessons.map(\.room) == ["a"])
    }

    /// Decision (b): the user's own change on a future day of a lesson that ends goes with it; one in the past stays.
    @Test func deleteTakesTheUsersFutureChangesOfAnEndingLesson() throws {
        var store = Store()
        var answer = Self.snap(["a"])
        answer.changes = SchoolPart(items: [SchoolChange(externalID: "x", date: today.adding(days: -3), kind: .cancel, lessonID: "a")],
                                    range: LocalDateRange(start: today.adding(days: -7), end: today.adding(days: 13)))
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let schoolChange: ScheduleOverride.ID = SchoolSyncPlanner.id("change", "x", source: "edupage", scope: Self.scope)
        #expect(store.db.overrides.first { $0.id == schoolChange }?.isDeleted == false)
        let a = try #require(store.liveLessons.first).id
        func change(_ days: Int) -> ScheduleOverride {
            ScheduleOverride(id: ScheduleOverride.ID(UUID()), meta: .created(at: .zero), timetableID: store.timetableID,
                             date: today.adding(days: days), change: .modifyLesson(a, LessonPatch(room: "Lab")))
        }
        let past = change(-6), future = change(8)
        try store.apply(.upsert(past))
        try store.apply(.upsert(future))
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        #expect(endsYesterday(lesson(store, a)))
        #expect(store.db.overrides.first { $0.id == past.id }?.isDeleted == false)
        #expect(store.db.overrides.first { $0.id == future.id }?.isDeleted == true)
        // Review C: the school's past change on the kept lesson stays (its past is as it was).
        #expect(store.db.overrides.first { $0.id == schoolChange }?.isDeleted == false)
    }

    /// Decision (a): Keep with every school lesson touched but still running is no Delete: connecting again brings nothing back
    /// (a lesson deleted by hand stays deleted).
    @Test func keepWithTouchedRunningLessonsIsNoDelete() throws {
        var store = Store()
        let answer = Self.snap(["a", "b"])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        _ = try touch(&store, room: "a") { $0.notes = "mine" }
        let b = try #require(store.liveLessons.first { $0.room == "b" })
        try store.apply(.delete(b.id))
        let previous = SchoolSnapshot.previousForConnecting(known: nil, current: answer, database: store.db, today: today)
        try store.apply(.applySchoolSync(previous: previous, current: answer, confirmed: true, today: today))
        #expect(store.liveLessons.map(\.room) == ["a"])
    }

    /// 4: connecting again after Delete does not write over a grade the user changed and kept.
    @Test func connectingAgainKeepsTheUsersGrade() throws {
        var store = Store()
        var answer = Self.snap(["a"])
        answer.grades = SchoolPart(items: [SchoolGrade(externalID: "g1", subjectID: "m", title: "Test", valueHundredths: 100, date: today)])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        var grade = try #require(store.db.grades.first { !$0.isDeleted && $0.title == "Test" })
        grade.weightHundredths = 300
        try store.apply(.upsert(grade))
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        #expect(store.db.grades.first { $0.id == grade.id }?.isDeleted == false)   // touched: it stays
        let previous = SchoolSnapshot.previousForConnecting(known: nil, current: answer, database: store.db, today: today)
        try store.apply(.applySchoolSync(previous: previous, current: answer, confirmed: true, today: today))
        #expect(store.db.grades.first { $0.id == grade.id }?.weightHundredths == 300)
        #expect(Set(store.liveLessons.compactMap(\.room)) == ["a"])
    }

    /// 2: Delete, then connect the same class again: the lessons come back. A lesson the user deleted while connected stays
    /// deleted on a refresh.
    @Test func connectingAgainAfterDeleteBringsTheLessonsBack() throws {
        var store = Store()
        let answer = Self.snap(["a", "b"])
        try store.apply(.applySchoolSync(previous: nil, current: answer, today: today))
        let b = try #require(store.liveLessons.first { $0.room == "b" })
        try store.apply(.delete(b.id))
        try store.apply(.applySchoolSync(previous: answer, current: answer, today: today))
        #expect(store.liveLessons.map(\.room) == ["a"])   // the user's delete stays
        try store.apply(.deleteSchoolData(previous: answer, today: today))
        #expect(store.liveLessons.isEmpty)
        let previous = SchoolSnapshot.previousForConnecting(known: nil, current: answer, database: store.db, today: today)
        try store.apply(.applySchoolSync(previous: previous, current: answer, confirmed: true, today: today))
        #expect(Set(store.liveLessons.compactMap(\.room)) == ["a", "b"])
        // Known to this phone (the usual refresh): nothing changes.
        #expect(SchoolSnapshot.previousForConnecting(known: answer, current: answer, database: store.db, today: today) == answer)
    }
}


/// Port findings 3, 4, 6: what a finished connect keeps.
@Suite("EduPage port findings: connect")
struct EduPagePortConnectTests {
    static let account = EduPageReviewTests.account
    private func signedIn(stay: Bool) async throws -> EduPageConnecting {
        let wire = try FakeWire.published { path in
            path == "/login/mauth" ? EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"s","typ":"Student"}]}"#)) : nil
        }
        var steps = EduPageConnecting(wire: wire, pause: .zero)
        steps.flow.schoolInput = "school-a"
        steps.keepsLogin = stay
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        return steps
    }
    private func before(stay: Bool, blocked: Bool) async throws -> EduPageConnection {
        var c = try await EduPageReviewTests().connection()
        c.account = Self.account
        c.staySignedIn = stay
        c.autoSignInBlocked = blocked
        return c
    }
    private func connect(_ steps: EduPageConnecting, before: EduPageConnection?, account: EduPageAccount?, stay: Bool) -> (connection: EduPageConnection, kept: EduPageConnection.KeptLogin) {
        EduPageConnection.connected(before: before, school: try! EduPageSchool(input: "school-a"), selection: EduPageBase.Selection(className: "1.A"),
                                    account: account, parts: [.timetable, .changes], snapshot: before!.previous!, previous: before?.previous,
                                    signedInNow: steps.hasSignedIn, hasLogin: steps.loginForConnect != nil, staySignedIn: stay, at: Date())
    }

    /// 3: Signing in again with "Stay signed in" off deletes an older saved password.
    @Test func signingInWithoutStayDeletesTheSavedPassword() async throws {
        let steps = try await signedIn(stay: false)
        let result = connect(steps, before: try await before(stay: true, blocked: false), account: Self.account, stay: false)
        #expect(result.kept == .deleteLogin && !result.connection.staySignedIn)
    }

    /// 4: Add failed once: the second Add still has the name and password for "Stay signed in".
    @Test func aSecondAddKeepsStaySignedIn() async throws {
        let steps = try await signedIn(stay: true)
        #expect(steps.loginForConnect?.password.value == "CANARY-password-1" && steps.loginForConnect != nil)   // read, not taken
        let result = connect(steps, before: try await before(stay: false, blocked: false), account: Self.account, stay: true)
        #expect(result.kept == .saveLogin && result.connection.staySignedIn)
    }

    /// 10: Change Class or Choose Groups while the session cannot be read (locked Keychain, missing item): the account and the
    /// saved login stay; nothing signs the user out.
    @Test func changeClassWithoutAReadableSessionKeepsTheSignIn() async throws {
        let old = try await before(stay: true, blocked: false)
        let steps = EduPageConnecting(wire: try FakeWire.published(), flow: EduPageFlow(resuming: old.school, selection: nil, parts: old.parts),
                                      session: nil, account: old.account, pause: .zero)
        #expect(steps.account == nil)   // the sheet cannot read grades without the session
        let result = connect(steps, before: old, account: steps.account, stay: false)
        #expect(result.kept == .keepSession && result.connection.account == old.account && result.connection.staySignedIn)
    }

    /// 6: Change Class (no new sign-in) keeps the stop of the automatic sign-in and the saved login.
    @Test func changeClassKeepsTheStopOfTheAutomaticSignIn() async throws {
        let steps = EduPageConnecting(wire: try FakeWire.published(), pause: .zero)   // Change Class: the stored session, no sign-in
        let old = try await before(stay: true, blocked: true)
        let result = connect(steps, before: old, account: Self.account, stay: false)
        #expect(result.kept == .keepSession && result.connection.staySignedIn && result.connection.autoSignInBlocked)
        // Signing in lifts it.
        let signed = connect(try await signedIn(stay: true), before: old, account: Self.account, stay: true)
        #expect(!signed.connection.autoSignInBlocked)
    }
}

/// Port finding 7: EduPage asks to wait before it sends the e-mail code; the confirmation in the EduPage app still counts.
@Suite("EduPage port findings: second factor")
struct EduPagePortSecondFactorTests {
    @Test func afterAWaitTheAppConfirmationStillCounts() async throws {
        let polls = Counter()
        let wire = FakeWire { request in
            let path = FakeWire.route(request)
            switch true {
            case path == "/login/mauth":
                return EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"CANARY-session-1","typ":"Student","need2fa":"1"}]}"#))
            case path.contains("akcia=getToken"): return EduPageAnswer(status: 200, body: data(#"{"token":"CANARY-token-1"}"#))
            case path.contains("akcia=login") && polls.value == 0:
                return EduPageAnswer(status: 200, cookies: ["PHPSESSID": EduPageSecret("CANARY-session-2")], body: data(#"{"status":"OK","need2fa":"1"}"#))
            case path == "/login/twofactor": return EduPageAnswer(status: 200, body: data(#"<script>var props = {"deviceNames":["Phone"],"email":"p***@x.example"};</script>"#))
            case path.contains("sendEmail"): return EduPageAnswer(status: 200, body: data(#"{"status":"wait","data":{"retryInSeconds":30}}"#))
            case path.contains("checkIfConfirmed"):
                polls.add()
                return EduPageAnswer(status: 200, body: data(polls.value < 2 ? #"{"status":"wait"}"# : #"{"status":"ok","data":"CANARY-2fa-1"}"#))
            case path.contains("akcia=login"): return EduPageAnswer(status: 200, body: data(#"{"status":"OK"}"#))
            default: return EduPageAnswer(status: 404)
            }
        }
        var steps = EduPageConnecting(wire: wire, pause: .zero)
        steps.flow.schoolInput = "school-a"
        try await steps.signIn(name: "pupil", password: EduPageSecret("CANARY-password-1"))
        #expect(steps.waitsForApp)
        #expect(try await steps.sendEmailCode() == 30 && steps.waitsForApp)   // still the page that waits for the app
        try await steps.waitForConfirmation { _ in }
        #expect(steps.error == nil && steps.flow.step == .chooseParts)
    }
}

/// Review of the port (S5): an automatic sign-in that gets no answer, or is refused while the published page then fails too,
/// is recorded; no second automatic sign-in follows.
@Suite("EduPage port findings: sign-in without an answer")
final class EduPagePortSignInOnceTests {
    private var passwordDeleted = false
    private func run(_ wire: FakeWire, times: Int) async throws -> (EduPageConnection, Int) {
        var connection = try await EduPageReviewTests().connection()
        connection.account = EduPageReviewTests.account
        connection.staySignedIn = true
        var now = Date(timeIntervalSince1970: 0)
        for _ in 0..<times {
            now = now.addingTimeInterval(7 * 3600)
            do {
                let result = try await EduPageRefresh.run(connection, wire: wire, session: EduPageSecret("dead"),
                                                          savedLogin: ("pupil", EduPageSecret("CANARY-password-1")), today: today, pause: .zero)
                _ = connection.recordRefresh(result, applied: .applied, at: now)
            } catch let failed as EduPageRefresh.FailedAfterSignIn {
                if failed.passwordRefused { passwordDeleted = true }   // what the app does
                connection.recordFailedAfterSignIn(failed.problem, stopsAutoSignIn: failed.stopAutoSignIn || failed.passwordRefused, at: now)
            } catch let problem as EduPageConnection.Problem {
                _ = connection.recordFailure(problem, appActive: false, at: now)   // in the background
            }
        }
        return (connection, wire.paths.filter { $0 == "/login/mauth" }.count)
    }

    @Test func aSignInWithoutAnAnswerIsNotRepeated() async throws {
        let list = try fixture("school-a-list"), timetable = try fixture("school-a-tt"), dated = try fixture("school-a-cur")
        let wire = FakeWire { request in
            let path = FakeWire.route(request)
            let dead = request.headers["Cookie"]?.contains("dead") == true
            switch true {
            case path == "/login/mauth": throw URLError(.timedOut)   // no answer: the password may have arrived
            case path == "/timetable/": return EduPageAnswer(status: 200, body: data("<html>"))
            case path.contains("getTTViewerData"): return dead ? EduPageAnswer(status: 302, location: "/login/") : EduPageAnswer(status: 200, body: list)
            case path.contains("regularttGetData"): return EduPageAnswer(status: 200, body: timetable)
            case path.contains("curentttGetData"): return EduPageAnswer(status: 200, body: dated)
            default: return EduPageAnswer(status: 404)
            }
        }
        let (connection, logins) = try await run(wire, times: 3)
        #expect(logins == 1 && connection.autoSignInBlocked)
    }

    @Test func aRefusedSignInWithAFailingPublishedPageIsNotRepeated() async throws {
        let wire = try FakeWire.published(request: { path, request in
            if path == "/login/mauth" { return EduPageAnswer(status: 200, body: data(#"{"users":[]}"#)) }
            guard path.contains("getTTViewerData") else { return nil }
            return request.headers["Cookie"]?.contains("dead") == true ? EduPageAnswer(status: 302, location: "/login/") : EduPageAnswer(status: 503)
        })
        let (connection, logins) = try await run(wire, times: 4)
        #expect(logins == 1 && connection.autoSignInBlocked && passwordDeleted)   // review A: refused, then 503
    }

    /// 3: the fresh session cannot be stored (Keychain): one sign-in, then no more.
    @Test func aFreshSessionThatCannotBeKeptStopsTheAutomaticSignIn() async throws {
        var connection = try await EduPageReviewTests().connection()
        let result = EduPageRefresh.Result(snapshot: connection.previous!, selection: connection.selection, newSession: EduPageSecret("CANARY-fresh"))
        _ = connection.recordRefresh(result, applied: .applied, sessionKept: true, at: Date())
        #expect(!connection.autoSignInBlocked)
        _ = connection.recordRefresh(result, applied: .applied, sessionKept: false, at: Date())
        #expect(connection.autoSignInBlocked)
        var failedOne = try await EduPageReviewTests().connection()
        failedOne.recordFailedAfterSignIn(.unreachable, stopsAutoSignIn: true, at: Date())
        #expect(failedOne.autoSignInBlocked)
    }

    /// Review D: the attempt is written before the automatic sign-in, so a process killed after the login waits 6 hours.
    @Test func theAttemptIsWrittenBeforeTheSignIn() async throws {
        var connection = try await EduPageReviewTests().connection()
        connection.account = EduPageReviewTests.account
        connection.staySignedIn = true
        let now = Date(timeIntervalSince1970: 7 * 3600)
        #expect(connection.isDue(now: now) && EduPageRefresh.maySignIn(connection, hasSavedLogin: true))
        connection.lastAttempt = now   // what the app writes to the file first; then the process dies
        #expect(!connection.isDue(now: now.addingTimeInterval(3600)) && connection.isDue(now: now.addingTimeInterval(6 * 3600 + 1)))
        connection.autoSignInBlocked = true
        #expect(!EduPageRefresh.maySignIn(connection, hasSavedLogin: true))
    }
}

/// Port finding 9 (S5): the read after the automatic sign-in fails (503): the fresh session is kept, the password goes once.
@Suite("EduPage port findings: failed read after the sign-in")
struct EduPagePortFailedReadTests {
    @Test func aFailedReadAfterTheSignInSendsThePasswordOnce() async throws {
        var connection = try await EduPageReviewTests().connection()
        connection.account = EduPageReviewTests.account
        connection.staySignedIn = true
        let wire = try FakeWire.published(request: { path, request in
            if path == "/login/mauth" {
                return EduPageAnswer(status: 200, body: data(#"{"users":[{"userid":"Student1","edupage":"school-a","esid":"CANARY-fresh","typ":"Student"}]}"#))
            }
            guard path.contains("getTTViewerData") else { return nil }
            return request.headers["Cookie"]?.contains("dead") == true ? EduPageAnswer(status: 302, location: "/login/") : EduPageAnswer(status: 503)
        })
        var session = EduPageSecret("dead")
        var now = Date(timeIntervalSince1970: 0)
        for _ in 0..<4 {
            now = now.addingTimeInterval(7 * 3600)
            do {
                _ = try await EduPageRefresh.run(connection, wire: wire, session: session, savedLogin: ("pupil", EduPageSecret("CANARY-password-1")),
                                                 today: today, pause: .zero)
            } catch let failed as EduPageRefresh.FailedAfterSignIn {
                session = failed.newSession ?? session   // what the app keeps
                connection.recordFailedAfterSignIn(failed.problem, at: now)
            } catch let problem as EduPageConnection.Problem {
                _ = connection.recordFailure(problem, appActive: false, at: now)   // in the background
            }
        }
        #expect(wire.paths.filter { $0 == "/login/mauth" }.count == 1)
        #expect(session.value == "CANARY-fresh" && connection.lastAttempt != nil)
    }
}
