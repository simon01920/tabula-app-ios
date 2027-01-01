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
        /// The session ended: the published timetable is still updated, grades, homework and tests are not (does not pause).
        case signInForParts
        /// Signed in, the school still shows its timetable only to others: an own message, no Sign In loop.
        case accountNoTimetable

        public var l10nKey: String {
            switch self {
            case .schoolPrivate, .nothingPublished, .passwordRefused, .refused, .signInForParts, .accountNoTimetable: "edupage.problem." + rawValue
            case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
            default: EduPageError(rawValue: rawValue)?.l10nKey ?? EduPageError.unreadable.l10nKey
            }
        }

        /// Automatic refresh stops: only the user can fix these.
        public var pausesRefresh: Bool { ![.unreachable, .unreadable, .tooLarge, .refused, .wrongChild, .signInForParts].contains(self) }

        public init(_ error: EduPageError) {
            switch error {
            case .wrongName, .wrongPassword, .captcha, .secondFactorExpired: self = .passwordRefused
            // On a refresh a name that does not resolve is a network problem (DNS), not a school that is gone: "no such
            // school" is only said while connecting.
            case .invalidSchool, .schoolNotFound: self = .unreachable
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
        previous = snapshot.keepingUnread(from: previous)   // H1: a part not read this time keeps what the planner knew
        self.selection = selection
    }

    /// A refresh that did not arrive. Problems that need the user are not failures to retry.
    public mutating func failed(_ problem: Problem, at date: Date) {
        lastAttempt = date
        self.problem = problem
        if !problem.pausesRefresh { failures += 1 }
        if problem == .passwordRefused { autoSignInBlocked = true }
    }

    /// Nothing arrived after the automatic sign-in: recorded whether the app is in front or not (the app stores the fresh
    /// session and deletes a refused password); cancelled, only the attempt counts. `stopsAutoSignIn`: no working session
    /// came, the password was refused, or the fresh session could not be kept.
    public mutating func recordFailedAfterSignIn(_ problem: Problem?, stopsAutoSignIn: Bool = false, at date: Date) {
        if stopsAutoSignIn { autoSignInBlocked = true }
        guard let problem else {
            lastAttempt = date
            return
        }
        failed(problem, at: date)
    }

    // MARK: What the app does after a refresh (EduPageSync applies and writes; the decisions are here, tested)

    /// A refresh that did not arrive. `false` = nothing recorded: "unreachable" while the app was not in front is iOS suspending
    /// it mid-request, not a failure (as for calendar links).
    public mutating func recordFailure(_ problem: Problem, appActive: Bool, at date: Date) -> Bool {
        if problem == .unreachable, !appActive { return false }
        failed(problem, at: date)
        return true
    }

    /// A refresh that arrived, applied with `applied`. `true` = ask about the much smaller answer (nothing changed yet).
    /// `sessionKept == false`: the fresh session of the automatic sign-in could not be stored (Keychain), so the next refresh
    /// would sign in again: stop after this one (S5).
    public mutating func recordRefresh(_ result: EduPageRefresh.Result, applied: CalendarLinkApply, sessionKept: Bool = true,
                                       at date: Date) -> Bool {
        // The sign-in failed whatever the database did with the answer (S5: the password is not sent again by itself).
        if result.passwordRefused || result.stopAutoSignIn || (result.newSession != nil && !sessionKept) { autoSignInBlocked = true }
        switch applied {
        case .applied:
            succeeded(at: date, snapshot: result.snapshot, selection: result.selection)
            problem = result.partsProblem
        case .suspicious:
            lastAttempt = date
            return true
        case .timetableDeleted:
            failed(.timetableDeleted, at: date)
        case .refused:
            failed(.refused, at: date)
        }
        return false
    }

    /// Which Keychain items a finished connect leaves (S10): no account → none; a sign-in that just finished brings name and
    /// password, kept only with "Stay signed in"; Change Class and the groups question bring none and keep what is saved.
    public enum KeptLogin: Hashable, Sendable { case deleteAll, keepSession, saveLogin, deleteLogin }

    public static func keptLogin(signedIn: Bool, finishedSignIn: Bool, staySignedIn: Bool) -> KeptLogin {
        guard signedIn else { return .deleteAll }
        guard finishedSignIn else { return .keepSession }
        return staySignedIn ? .saveLogin : .deleteLogin
    }

    /// What a finished connect leaves: the connection, and what of the sign-in the Keychain keeps (S10). `signedInNow`: the
    /// user signed in in this sheet; `hasLogin`: its name and password are at hand. Change Class and the groups question (no new
    /// sign-in) keep the saved login and the stop of the automatic sign-in (S5: only the user's own sign-in lifts it).
    public static func connected(before: EduPageConnection?, school: EduPageSchool, selection: EduPageBase.Selection, account: EduPageAccount?,
                                 parts: Set<EduPageFlow.Part>, snapshot: SchoolSnapshot, previous: SchoolSnapshot?, signedInNow: Bool,
                                 hasLogin: Bool, staySignedIn: Bool, at date: Date) -> (connection: EduPageConnection, kept: KeptLogin) {
        // Change Class / Choose Groups without a readable session (locked Keychain, missing item): the sheet has no account, yet
        // the user is still signed in at the same school; the refresh copes with the session later.
        let account = account ?? (signedInNow ? nil : before?.account.flatMap { $0.school == school ? $0 : nil })
        var kept = keptLogin(signedIn: account != nil, finishedSignIn: signedInNow, staySignedIn: staySignedIn)
        if kept == .saveLogin, !hasLogin { kept = .deleteLogin }   // nothing to save: never an older password instead
        let stay = kept == .keepSession ? before?.staySignedIn ?? false : kept == .saveLogin
        var made = EduPageConnection(school: school, selection: selection, account: account, parts: parts, staySignedIn: stay,
                                     previous: snapshot.keepingUnread(from: previous), at: date)
        if signedInNow, let account {
            made.signedIn(account, staySignedIn: stay)
        } else {
            made.autoSignInBlocked = account != nil && before?.autoSignInBlocked == true
        }
        return (made, kept)
    }

    /// The connection file at launch: without one, Keychain items left by an earlier installation go (S11); a file that
    /// cannot be read now (locked device) changes nothing.
    public enum FileAtLaunch: Hashable, Sendable {
        case missing, unreadable, present
        public var deletesSecrets: Bool { self == .missing }
    }

    /// The user signed in again: a saved password may be tried again, and the session problem is gone.
    public mutating func signedIn(_ account: EduPageAccount, staySignedIn: Bool) {
        self.account = account
        self.staySignedIn = staySignedIn
        autoSignInBlocked = false
        if [.sessionExpired, .passwordRefused, .schoolPrivate, .signInForParts, .accountNoTimetable].contains(problem) { problem = nil }
        failures = 0
    }

    /// Signed out: the published timetable only (when the school publishes it). The grades, homework and tests that stay (Keep)
    /// are the user's own from then on: the snapshot forgets them, so no later sync (Change Class, a new sign-in) removes them.
    public mutating func signedOut() {
        account = nil
        staySignedIn = false
        autoSignInBlocked = false
        parts = parts.intersection([.timetable, .changes])
        previous?.grades = nil
        previous?.tasks = nil
        previous?.exams = nil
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
        /// Applied, but with this problem to show (`signInForParts`: the session ended, only the published timetable was read).
        public var partsProblem: EduPageConnection.Problem?
        /// EduPage refused the saved password on the way: the app deletes it and signs in by itself no more (S5).
        public var passwordRefused = false
        /// The automatic sign-in brought no working session (a second factor, an unknown account, a fresh session dead on a
        /// page): no further automatic sign-in until the user signs in, else the password would go every 6 hours (S5).
        public var stopAutoSignIn = false
    }

    /// Nothing to apply, after the one automatic sign-in was tried (S5): its outcome travels with the error and is recorded also
    /// in the background, so a school that answers nothing afterwards never gets the password at every wake-up.
    /// `newSession`: the sign-in worked, only the read did not (timeout, 5xx, 429): the app keeps it. `passwordRefused`: the
    /// app deletes the password. `stopAutoSignIn`: no working session came (no answer, a refusal, a second factor …): no
    /// further automatic sign-in until the user signs in. `problem == nil`: cancelled (background time ran out).
    public struct FailedAfterSignIn: Error, Sendable {
        public var problem: EduPageConnection.Problem?
        public var newSession: EduPageSecret?
        public var passwordRefused = false
        public var stopAutoSignIn = false
    }

    /// The refresh may sign in with the saved password (the app writes `lastAttempt` to the file first: a process killed
    /// between the login and storing its session costs one login per 6 hours, not one per wake-up).
    public static func maySignIn(_ connection: EduPageConnection, hasSavedLogin: Bool) -> Bool {
        hasSavedLogin && connection.staySignedIn && !connection.autoSignInBlocked && connection.account != nil
    }

    /// Reads the connection again. `session`: the Keychain's (`nil` with an account = the item is gone, read as an ended
    /// session). `savedLogin`: with "Stay signed in", at most one new sign-in when the session ended (S5); never after it
    /// failed before (`autoSignInBlocked`), and never with a second factor. Throws `EduPageConnection.Problem`, `FailedAfterSignIn`
    /// (keep its session) or `CancellationError`.
    public static func run(_ connection: EduPageConnection, wire: any EduPageWire, session: EduPageSecret?,
                           savedLogin: (name: String, password: EduPageSecret)?, today: LocalDate,
                           pause: Duration = .milliseconds(250)) async throws -> Result {
        if session != nil || connection.account == nil {
            do {
                return try await read(connection, wire: wire, session: session, today: today, pause: pause)
            } catch EduPageConnection.Problem.sessionExpired where session != nil {
                // on to one new sign-in, else the published timetable
            }
        }
        // The session ended, or its item is gone.
        var refused = false, tried = false
        if let savedLogin, maySignIn(connection, hasSavedLogin: true), let account = connection.account {
            tried = true
            var fresh: EduPageSecret?
            do {
                fresh = try await signInAgain(account, login: savedLogin, wire: wire, pause: pause)
                var result = try await read(connection, wire: wire, session: fresh, today: today, pause: pause,
                                            privateWithSession: .accountNoTimetable)
                result.newSession = fresh
                return result
            } catch let problem as EduPageConnection.Problem {
                // The sign-in worked, only the reading did not: the next refresh goes on with this session.
                if let fresh, problem != .sessionExpired { throw FailedAfterSignIn(problem: problem, newSession: fresh) }
                // Refused, a second factor, the account is gone, the fresh session is dead too, or no answer (the password may
                // have arrived): on to the published timetable, and no further sign-in without the user.
                refused = problem == .passwordRefused
            } catch is CancellationError {
                throw FailedAfterSignIn(problem: nil, newSession: fresh, stopAutoSignIn: fresh == nil)
            }
        }
        // The published timetable without the session; grades, homework and tests are not read, so they stay as they are.
        var published = connection
        published.parts.subtract([.grades, .homework, .exams])
        do {
            var result = try await read(published, wire: wire, session: nil, today: today, pause: pause)
            result.partsProblem = .signInForParts
            result.passwordRefused = refused
            result.stopAutoSignIn = tried
            return result
        } catch let problem as EduPageConnection.Problem {
            let problem = problem != .schoolPrivate ? problem : refused ? .passwordRefused : .sessionExpired
            guard tried else { throw problem }
            throw FailedAfterSignIn(problem: problem, passwordRefused: refused, stopAutoSignIn: true)
        } catch is CancellationError where tried {
            throw FailedAfterSignIn(problem: nil, passwordRefused: refused, stopAutoSignIn: true)
        }
    }

    /// `privateWithSession`: what a session that still gets `asklogin` means (right after a new sign-in: the account has no
    /// access; otherwise the session probably ended).
    static func read(_ connection: EduPageConnection, wire: any EduPageWire, session: EduPageSecret?, today: LocalDate,
                     pause: Duration, privateWithSession: EduPageConnection.Problem = .sessionExpired) async throws -> Result {
        let flow = EduPageFlow(resuming: connection.school, selection: connection.selection, parts: connection.parts)
        var steps = EduPageConnecting(wire: wire, flow: flow, session: session, account: connection.account, pause: pause)
        try await steps.readTimetable(today: today)
        if let error = steps.error { throw EduPageConnection.Problem(error) }
        switch steps.flow.step {
        case .signInRequired: throw session == nil ? EduPageConnection.Problem.schoolPrivate : privateWithSession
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
