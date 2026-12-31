// One EduPage connection as the device keeps it (SCHOOL_SYNC §5, SECURITY_REQUIREMENTS S13), when it refreshes (as calendar
// links do, CALENDAR_LINKS §3) and the refresh itself. The session and a saved password are never part of it: they live in the
// Keychain, and only the refresh gets them, as `EduPageSecret`.
import Foundation
import TimetableCore

public struct EduPageConnection: Codable, Hashable, Sendable {
    public static let source = "edupage"

    /// Why the last refresh did not arrive. Keys: the matching `EduPageError` text where there is one.
    public enum Problem: String, Codable, Hashable, Sendable, CaseIterable, Error {
        case unreachable, unreadable, tooLarge, classNotFound, groupsChanged, wrongChild
        /// The session ended and no saved password could renew it: Sign In again.
        case sessionExpired
        /// EduPage refused the saved password: Tabula stopped signing in by itself until the user signs in.
        case passwordRefused
        /// The school no longer publishes its timetable: sign in, or remove the connection.
        case schoolPrivate
        case nothingPublished
        case timetableDeleted
        /// The data was read but the database refused the change.
        case refused

        public var l10nKey: String {
            switch self {
            case .schoolPrivate, .nothingPublished, .passwordRefused: "edupage.problem." + rawValue
            case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
            case .refused: CalendarLinkProblem.refused.l10nKey
            default: EduPageError(rawValue: rawValue)?.l10nKey ?? EduPageError.unreadable.l10nKey
            }
        }

        /// Automatic refresh stops: only the user can fix these.
        public var pausesRefresh: Bool { ![.unreachable, .unreadable, .tooLarge, .refused, .wrongChild].contains(self) }

        public init(_ error: EduPageError) {
            switch error {
            case .wrongName, .wrongPassword, .captcha, .secondFactorExpired: self = .passwordRefused
            case .invalidSchool, .schoolNotFound: self = .nothingPublished
            default: self = Problem(rawValue: error.rawValue) ?? .unreadable
            }
        }
    }

    public var school: EduPageSchool
    public var selection: EduPageBase.Selection
    /// The signed-in account (names and role only; no session). `nil` = the published timetable only.
    public var account: EduPageAccount?
    public var parts: Set<EduPageFlow.Part>
    /// "Stay signed in" was on: the Keychain holds the name and password (S10).
    public var staySignedIn: Bool
    /// After EduPage refused the saved password, Tabula signs in by itself no more until the user signs in (S5).
    public var autoSignInBlocked: Bool
    public var lastSuccess: Date?
    public var lastAttempt: Date?
    public var failures: Int
    public var problem: Problem?
    /// The snapshot applied last (the planner's `previous`).
    public var previous: SchoolSnapshot?

    public init(school: EduPageSchool, selection: EduPageBase.Selection, account: EduPageAccount?, parts: Set<EduPageFlow.Part>,
                staySignedIn: Bool, previous: SchoolSnapshot?, at date: Date) {
        self.school = school
        self.selection = selection
        self.account = account
        self.parts = parts
        self.staySignedIn = staySignedIn
        autoSignInBlocked = false
        self.previous = previous
        lastSuccess = date
        lastAttempt = date
        failures = 0
    }

    public var scope: String { EduPageBase.scope(school: school, className: selection.className) }
    public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: Self.source, scope: scope) }

    /// Automatic refresh has stopped; a manual refresh still runs.
    public var isPaused: Bool { problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures }

    /// Opening the app (or the background task) refreshes after 6 hours, waits 1 h / 3 h after failures, and stops after three
    /// failures in a row or a problem only the user can fix (the same rules as calendar links). Never more often than every
    /// 30 minutes (SCHOOL_SYNC §5).
    public func isDue(now: Date) -> Bool {
        guard !isPaused else { return false }
        let tries = failures == 0 ? [lastSuccess, lastAttempt] : [lastSuccess]
        if let last = tries.compactMap(\.self).max(), now >= last, now.timeIntervalSince(last) < CalendarLinkPolicy.refreshAfter { return false }
        if failures > 0, let attempt = lastAttempt, now >= attempt,
           now.timeIntervalSince(attempt) < CalendarLinkPolicy.retryAfter[min(failures, CalendarLinkPolicy.retryAfter.count) - 1] {
            return false
        }
        return true
    }

    public mutating func succeeded(at date: Date, snapshot: SchoolSnapshot, selection: EduPageBase.Selection) {
        lastSuccess = date
        lastAttempt = date
        failures = 0
        problem = nil
        previous = snapshot
        self.selection = selection
    }

    /// A refresh that did not arrive. Problems that need the user are not failures to retry.
    public mutating func failed(_ problem: Problem, at date: Date) {
        lastAttempt = date
        self.problem = problem
        if !problem.pausesRefresh { failures += 1 }
        if problem == .passwordRefused { autoSignInBlocked = true }
    }

    /// The user signed in again: a saved password may be tried again, and the session problem is gone.
    public mutating func signedIn(_ account: EduPageAccount, staySignedIn: Bool) {
        self.account = account
        self.staySignedIn = staySignedIn
        autoSignInBlocked = false
        if problem == .sessionExpired || problem == .passwordRefused || problem == .schoolPrivate { problem = nil }
        failures = 0
    }

    /// Signed out: the published timetable only (when the school publishes it).
    public mutating func signedOut() {
        account = nil
        staySignedIn = false
        autoSignInBlocked = false
        parts = parts.intersection([.timetable, .changes])
        if problem == .sessionExpired || problem == .passwordRefused { problem = nil }
    }

    /// What Delete applies to `previous` (confirmed by the user): the same scope with nothing in it, so every lesson, change,
    /// grade, task and exam that came from EduPage goes, the past too; what the user made stays (planner rules).
    public static func emptied(_ previous: SchoolSnapshot) -> SchoolSnapshot {
        var empty = CalendarLinkFeed.emptied(previous)
        empty.changes = previous.changes.map { _ in SchoolPart(items: []) }
        empty.grades = previous.grades.map { _ in SchoolPart(items: []) }
        empty.tasks = previous.tasks.map { _ in SchoolPart(items: []) }
        return empty
    }

    /// Without the grades, homework and tests (Sign Out with Delete, or those parts turned off with Delete).
    public static func withoutSignedInParts(_ snapshot: SchoolSnapshot) -> SchoolSnapshot {
        var result = snapshot
        result.grades = snapshot.grades.map { _ in SchoolPart(items: []) }
        result.tasks = snapshot.tasks.map { _ in SchoolPart(items: []) }
        result.exams = snapshot.exams.map { _ in SchoolPart(items: []) }
        return result
    }
}

/// One refresh of a connection: the school's answers → the snapshot to apply.
public enum EduPageRefresh {
    public struct Result: Sendable {
        public var snapshot: SchoolSnapshot
        /// With the week of the cycle checked again.
        public var selection: EduPageBase.Selection
        /// A new session when the saved password signed in again: the app stores it.
        public var newSession: EduPageSecret?
    }

    /// Reads the connection again. `session`: the Keychain's (`nil` = published only). `savedLogin`: with "Stay signed in", at
    /// most one new sign-in when the session ended (S5); never after EduPage refused it, and never with a second factor.
    /// Throws `EduPageConnection.Problem` or `CancellationError`.
    public static func run(_ connection: EduPageConnection, wire: any EduPageWire, session: EduPageSecret?,
                           savedLogin: (name: String, password: EduPageSecret)?, today: LocalDate,
                           pause: Duration = .milliseconds(250)) async throws -> Result {
        do {
            return try await read(connection, wire: wire, session: session, today: today, pause: pause)
        } catch EduPageConnection.Problem.sessionExpired {
            guard let savedLogin, connection.staySignedIn, !connection.autoSignInBlocked, let account = connection.account else {
                throw EduPageConnection.Problem.sessionExpired
            }
            let fresh = try await signInAgain(account, login: savedLogin, wire: wire, pause: pause)
            var result = try await read(connection, wire: wire, session: fresh, today: today, pause: pause)
            result.newSession = fresh
            return result
        }
    }

    static func read(_ connection: EduPageConnection, wire: any EduPageWire, session: EduPageSecret?, today: LocalDate,
                     pause: Duration) async throws -> Result {
        let flow = EduPageFlow(resuming: connection.school, selection: connection.selection, parts: connection.parts)
        var steps = EduPageConnecting(wire: wire, flow: flow, session: session, account: connection.account, pause: pause)
        try await steps.readTimetable(today: today)
        if let error = steps.error { throw EduPageConnection.Problem(error) }
        switch steps.flow.step {
        case .signInRequired: throw session == nil ? EduPageConnection.Problem.schoolPrivate : EduPageConnection.Problem.sessionExpired
        case .nothingPublished: throw EduPageConnection.Problem.nothingPublished
        default: break
        }
        guard steps.flow.selection != nil else { throw EduPageConnection.Problem.classNotFound }
        guard let preview = try await steps.preview(today: today), let selection = steps.flow.selection else {
            throw EduPageConnection.Problem(steps.error ?? .unreadable)
        }
        if let error = steps.error { throw EduPageConnection.Problem(error) }
        return Result(snapshot: preview.snapshot, selection: selection, newSession: nil)
    }

    /// The one automatic sign-in: the account of the connection, without a second factor.
    static func signInAgain(_ account: EduPageAccount, login: (name: String, password: EduPageSecret), wire: any EduPageWire,
                            pause: Duration) async throws -> EduPageSecret {
        let client = EduPageClient(school: account.school, wire: wire, pause: pause)
        let accounts: [EduPageSignedIn]
        do {
            accounts = try EduPageSignIn.accounts(answer: try await client.send(.mobileLogin(school: account.school, name: login.name,
                                                                                              password: login.password)))
        } catch let error as EduPageError {
            throw EduPageConnection.Problem(error)
        }
        guard let found = accounts.first(where: { $0.account.userID == account.userID && $0.account.school == account.school }),
              !found.account.needsSecondFactor else { throw EduPageConnection.Problem.sessionExpired }
        return found.session
    }
}
