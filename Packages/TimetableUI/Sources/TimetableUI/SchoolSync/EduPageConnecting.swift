// Which EduPage request follows which answer (docs/specs/SCHOOL_SYNC.md §3, §4): the connect flow and the refresh, on top of
// `EduPageFlow` (the decisions) and `EduPageClient` (the transport rules). Pure and Linux-tested with fake answers; the app
// copies the value out, awaits a step and copies it back.
// The password lives here only while a sign-in runs (second factor included) and goes with `takeLogin()` (S10).
import Foundation
import TimetableCore

public struct EduPageConnecting: Sendable {
    public var flow: EduPageFlow
    public private(set) var client: EduPageClient?
    /// A transport or sign-in error of the last step (the flow's own decoding errors are in `flow.error`).
    public private(set) var thrown: EduPageError?
    /// Change Class, Sign In on a connection, groups gone: the class is chosen again by this name when it is still there.
    public var resumeClass: String?
    /// The signed-in account (the flow's after a sign-in, the connection's on a refresh with a session).
    public private(set) var account: EduPageAccount?
    private let wire: any EduPageWire
    private let pause: Duration
    private var login: Login?
    /// The school's own website was typed: the EduPage names found from it (`[]` = none). The page shows them; the user picks
    /// one (`choose`), so nothing is sent to a school the user did not confirm.
    public private(set) var found: [EduPageSchool]?
    /// The only name on the website, not confirmed by EduPage: the row asks the user to check it is their school.
    public private(set) var foundUnconfirmed = false
    /// "Stay signed in": the name and password stay (for `takeLogin()`) after the sign-in; otherwise they go as soon as the
    /// sign-in no longer needs them (after the login, or after the second factor's web login).
    public var keepsLogin = false

    struct Login: Sendable {
        var name: String
        var password: EduPageSecret
    }

    /// `session` and `account`: a refresh or a Sign In on an existing connection; `pause`: between requests (tests: zero).
    public init(wire: any EduPageWire, flow: EduPageFlow = EduPageFlow(), session: EduPageSecret? = nil, account: EduPageAccount? = nil,
                pause: Duration = .milliseconds(250)) {
        self.wire = wire
        self.flow = flow
        self.pause = pause
        self.account = session == nil ? nil : account
        if let school = flow.school { client = EduPageClient(school: school, wire: wire, session: session, pause: pause) }
    }

    /// What to show: the last error of either kind.
    public var error: EduPageError? { thrown ?? flow.error }

    public var isSignedIn: Bool { account != nil }

    /// A parent account: which child's grades a page holds cannot be checked yet (the child list is not known), so only the
    /// timetable is read (S15: another child's data is never stored).
    public var isParent: Bool { Self.isParent(account) }

    /// EduPage names a parent account "Rodic…" (SCHOOL_SYNC §4).
    public static func isParent(_ account: EduPageAccount?) -> Bool {
        guard let role = account?.role.lowercased() else { return false }
        return role.contains("rodic") || role.contains("parent")
    }

    // MARK: Published timetable

    /// The school page's Continue: the list, then the timetable. Afterwards the step is chooseClass, chooseGroups, preview,
    /// signInRequired or nothingPublished, or `error` is set.
    public mutating func openSchool(today: LocalDate) async throws {
        thrown = nil
        if try await lookUpWebsite() { return }
        forgetAnotherSchool()
        guard flow.submitSchool() != nil, let school = flow.school else { return }
        if client?.school != school { client = EduPageClient(school: school, wire: wire, pause: pause) }
        try await readTimetable(today: today)
    }

    /// Another school than the one opened before (Back, a new name): nothing of the old one stays (class, groups, account,
    /// session, password).
    mutating func forgetAnotherSchool() {
        guard let typed = try? EduPageSchool(input: flow.schoolInput), let before = client?.school, typed != before else { return }
        let step = flow.step
        var fresh = EduPageFlow()
        fresh.schoolInput = flow.schoolInput
        if step == .signIn { fresh.startSignIn() }
        flow = fresh
        account = nil
        login = nil
        client = nil
        resumeClass = nil
    }

    /// The user picked a found name on the sign-in page (the field now holds it).
    public mutating func clearFound() {
        found = nil
        foundUnconfirmed = false
    }

    /// A found (or typed) EduPage name confirmed by the user: on to its timetable.
    public mutating func choose(_ school: EduPageSchool, today: LocalDate) async throws {
        flow.schoolInput = school.subdomain
        try await openSchool(today: today)
    }

    /// The field holds a school's own website, not an EduPage name: look the name up (`found`) instead of connecting. `true`
    /// when it did.
    mutating func lookUpWebsite() async throws -> Bool {
        found = nil
        foundUnconfirmed = false
        guard (try? EduPageSchool(input: flow.schoolInput)) == nil, let site = EduPageSiteLookup.site(flow.schoolInput) else { return false }
        var result: (schools: [EduPageSchool], confirmed: Bool)?
        let failure = try await Self.catching { result = try await EduPageSiteLookup.find(site, wire: wire) }
        note(failure)
        found = result?.schools
        foundUnconfirmed = result.map { !$0.confirmed && !$0.schools.isEmpty } ?? false
        return true
    }

    /// Reads the school's list and timetable with the client as it is (signed in or not).
    public mutating func readTimetable(today: LocalDate) async throws {
        thrown = nil
        guard let client else { return }
        let failure = try await Self.catching {
            _ = try await client.send(.timetablePage)   // the answer's cookie is what counts
            let list = try await client.send(flow.listRequest(today: today))
            if let request = flow.received(list: list, today: today) { flow.received(timetable: try await client.send(request)) }
        }
        note(failure)
        if flow.step == .chooseClass, let name = resumeClass, let id = flow.classes.first(where: { $0.name == name })?.id {
            flow.chooseClass(id)
        }
    }

    /// The groups' Continue: the dated weeks when the cycle week must be found.
    public mutating func confirmGroups(today: LocalDate) async throws {
        thrown = nil
        let requests = flow.confirmGroups(today: today)
        guard !requests.isEmpty, let client else { return }
        let failure = try await Self.catching { flow.received(dated: try await client.send(requests), today: today) }
        note(failure)
    }

    public struct Preview: Sendable {
        public var snapshot: SchoolSnapshot
        public var leftOut: EduPageBase.LeftOut
        /// Grades, homework and tests not imported (words, unknown types, …).
        public var leftOutSignedIn: Int
    }

    /// Everything the connection brings now: the weekly timetable, the changes of today + 13 days when asked for, and the
    /// signed-in parts. A week of changes that cannot be read leaves the changes out this time; anything else is an error.
    public mutating func preview(today: LocalDate) async throws -> Preview? {
        thrown = nil
        guard let client else { return nil }
        var result: Preview?
        let failure = try await Self.catching {
            var dated: [Data] = []
            if flow.parts.contains(.changes) {
                do { dated = try await client.send(flow.datedRequests(today: today)) } catch let error as EduPageError where error != .sessionExpired {
                    dated = []
                }
            }
            if !dated.isEmpty { flow.refreshWeek(dated: dated, today: today) }
            var (snapshot, leftOut) = try flow.snapshot(today: today, dated: dated)
            var leftOutSignedIn = 0
            let wantsGrades = flow.parts.contains(.grades)
            let wantsHomework = flow.parts.contains(.homework) || flow.parts.contains(.exams)
            if isSignedIn, !isParent, wantsGrades || wantsHomework {
                let grades = wantsGrades ? try await client.send([.grades(halfYear: "P1"), .grades(halfYear: "P2")]) : []
                let range = EduPageFlow.homeworkRange(today: today)
                let homework = wantsHomework ? try await client.send(.homework(from: range.start, to: range.end)) : nil
                (snapshot, leftOutSignedIn) = try flow.adding(gradePages: grades, homeworkPage: homework, to: snapshot, today: today)
            }
            result = Preview(snapshot: snapshot, leftOut: leftOut, leftOutSignedIn: leftOutSignedIn)
        }
        note(failure)
        return result
    }

    // MARK: Sign-in

    /// Sign In: exactly one login request. A wrong name or password forgets the password at once.
    public mutating func signIn(name: String, password: EduPageSecret) async throws {
        thrown = nil
        // A website in the school field: first the user confirms the EduPage name; the password goes nowhere before that.
        if flow.school == nil, try await lookUpWebsite() { return }
        forgetAnotherSchool()   // S2: the password goes only to the school the page shows (the one typed last)
        guard let request = flow.signIn(name: name, password: password), let school = flow.school else { return }
        let client = EduPageClient(school: school, wire: wire, pause: pause)
        self.client = client
        let failure = try await Self.catching { flow.received(login: try await client.send(request)) }
        note(failure)
        guard error == nil else { return }
        login = Login(name: name, password: password)
        try await afterAccount()
    }

    /// The school/child picker.
    public mutating func chooseAccount(_ account: EduPageAccount) async throws {
        thrown = nil
        flow.chooseAccount(account)
        try await afterAccount()
    }

    /// The chosen account: its session; with a second factor the web login and the second-factor page.
    mutating func afterAccount() async throws {
        emailCodeSent = false   // a new sign-in: a new second-factor page, no code asked yet
        guard let account = flow.account, let session = flow.session else { return }
        self.account = account
        guard case .secondFactor = flow.step, let login else {
            client = EduPageClient(school: account.school, wire: wire, session: session, pause: pause)
            if !keepsLogin { self.login = nil }
            return
        }
        defer { if !keepsLogin { self.login = nil } }   // the web login below is the last use
        // The web login starts without the mobile login's session; its own cookie becomes the session.
        let client = EduPageClient(school: account.school, wire: wire, pause: pause)
        self.client = client
        let failure = try await Self.catching {
            let token = try EduPageSignIn.token(answer: try await client.send(.webLoginToken(school: account.school, name: login.name)))
            let answer = try await client.send(.webLogin(school: account.school, name: login.name, password: login.password, token: token))
            switch try EduPageSignIn.webLogin(answer: answer) {
            case .signedIn(let session):
                await client.setSession(session)
                flow.received(secondFactorDone: answer)
            case .secondFactor(let session):
                await client.setSession(session)
                flow.received(secondFactorPage: try await client.send(.twoFactorPage))
            }
        }
        note(failure)
    }

    /// Waits while the user confirms in the EduPage app: one poll every 3 s, at most 5 minutes (`secondFactorExpired`).
    /// Cancelling the task (Back, Cancel) stops it.
    public mutating func waitForConfirmation(sleep: @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) async throws {
        thrown = nil
        guard let client else { return }
        for _ in 0..<100 {
            try await sleep(.seconds(3))
            var finish: EduPageRequest?
            let failure = try await Self.catching { finish = flow.received(poll: try await client.send(.twoFactorPoll)) }
            note(failure)
            if let finish { return try await complete(finish) }
            if error != nil { return }
        }
        thrown = .secondFactorExpired
    }

    /// The second factor can be confirmed in the EduPage app: the page waits for it (also after EduPage asked to wait before it
    /// sends an e-mail code).
    public var waitsForApp: Bool {
        if case .secondFactor(let factor) = flow.step { return !factor.deviceNames.isEmpty }
        return false
    }

    /// The e-mail code was really sent: only then the page shows the code field.
    public private(set) var emailCodeSent = false

    /// "Send a Code by E-mail": a number = EduPage wants this many seconds of waiting first; `nil` = sent (`emailCodeSent`) or
    /// failed (`error`).
    public mutating func sendEmailCode() async throws -> Int? {
        thrown = nil
        guard let client else { return nil }
        var wait: Int?
        let failure = try await Self.catching { wait = try EduPageSignIn.emailCode(answer: try await client.send(.twoFactorSendEmail)) }
        note(failure)
        if failure == nil && wait == nil { emailCodeSent = true }
        return wait
    }

    /// The typed e-mail code (never stored).
    public mutating func confirm(code: String) async throws {
        thrown = nil
        try await complete(.twoFactorComplete(secret: EduPageSecret(code.trimmingCharacters(in: .whitespacesAndNewlines))))
    }

    mutating func complete(_ request: EduPageRequest) async throws {
        guard let client else { return }
        let failure = try await Self.catching {
            let answer = try await client.send(request)
            if case .signedIn(let session?)? = try? EduPageSignIn.webLogin(answer: answer) { await client.setSession(session) }
            flow.received(secondFactorDone: answer)
        }
        note(failure)
    }

    /// "What to get": the school's timetable through the signed-in session.
    public mutating func confirmParts(today: LocalDate) async throws {
        if isParent { flow.parts.subtract([.grades, .homework, .exams]) }
        try await readTimetable(today: today)
    }

    /// The user signed in in this sheet (Change Class and the groups question go on with the stored session instead).
    /// (The login itself is no sign of it: without "Stay signed in" it is gone right after the sign-in.)
    public var hasSignedIn: Bool { flow.account != nil }

    /// The name and password of the sign-in that just finished, for Add (kept for a second try when Add fails; gone with
    /// the sheet or `takeLogin()`).
    public var loginForConnect: (name: String, password: EduPageSecret)? { login.map { ($0.name, $0.password) } }

    /// The name and password of the sign-in that just finished, once: the app keeps them in the Keychain only with "Stay
    /// signed in", else they are dropped here.
    public mutating func takeLogin() -> (name: String, password: EduPageSecret)? {
        defer { login = nil }
        return login.map { ($0.name, $0.password) }
    }

    /// The session to keep (the client's cookie: after a web login it is newer than the mobile login's).
    public var session: EduPageSecret? {
        get async { await client?.session }
    }

    /// Transport and sign-in errors become `thrown`; cancellation goes on. Static, so the step may change `self` inside.
    private static func catching(_ body: () async throws -> Void) async throws -> EduPageError? {
        do {
            try await body()
            return nil
        } catch let error as EduPageError {
            return error
        }
    }

    private mutating func note(_ failure: EduPageError?) {
        guard let failure else { return }
        thrown = failure
        if failure == .wrongName || failure == .wrongPassword || failure == .captcha { login = nil }
    }
}
