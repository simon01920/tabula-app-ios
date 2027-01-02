// The Optivum connection as the device keeps it (SCHOOL_SYNC_OPTIVUM §4a; SCHOOL_SYNC §5): the plan's folder, the class by name
// and a group answer per divided subject, the snapshot applied last, the plan's own dates, and when it refreshes (the shared
// `SchoolRefreshStatus`: after 6 hours, 1 h / 3 h after failures, never after three failures in a row or a problem only the user
// can fix). A public page: no session, no password, no Keychain. Kept in a device-local file like Bakaláři's connection.
import Foundation
import TimetableCore

public struct OptivumConnection: Codable, Hashable, Sendable {
    public static let source = "optivum"

    /// Why the last refresh did not arrive. Keys: the matching `OptivumError` text where there is one.
    public enum Problem: String, SchoolRefreshProblem, CaseIterable, Error {
        case invalidAddress, notSecure, certificate, unreachable, moved, refused, notOptivum, notPublished, empty, unreadable, tooLarge
        /// The class is not in the list under its name any more, or twice: "Which class are you in now?" (Change Class).
        case classNotFound
        /// A newly divided subject, a vanished group or a changed `#` code: Choose Groups.
        case groupsChanged
        /// The user deleted the connection's timetable.
        case timetableDeleted
        /// The plan was read but the database refused the change (`refused` is the website's 401/403).
        case notApplied

        public var l10nKey: String {
            switch self {
            case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
            case .notApplied: "optivum.problem.notApplied"
            default: OptivumError(rawValue: rawValue)?.l10nKey ?? OptivumError.unreadable.l10nKey
            }
        }

        /// A question only the user answers (nothing is written until then).
        public var isQuestion: Bool { self == .classNotFound || self == .groupsChanged }

        /// Automatic refresh stops: only the user (or the school) can fix these. An empty plan (between versions), a certificate,
        /// a time-out, a changed or unreadable page are tried again later.
        public var pausesRefresh: Bool {
            [.invalidAddress, .notSecure, .moved, .refused, .notPublished, .classNotFound, .groupsChanged, .timetableDeleted].contains(self)
        }

        public init(_ error: OptivumError) { self = Problem(rawValue: error.rawValue) ?? .unreadable }
    }

    public typealias Status = SchoolRefreshStatus<Problem>

    /// The plan's own dates, shown (never used to date lessons: "Obowiązuje od" can be years wrong).
    public struct Plan: Codable, Hashable, Sendable {
        /// "Obowiązuje od" as written ("1.02.2027 r.").
        public var validityText: String?
        public var validFrom: LocalDate?
        /// "wygenerowano".
        public var generated: LocalDate?

        public init(_ page: OptivumClassPage) {
            validityText = page.validityText
            validFrom = page.validFrom
            generated = page.generated
        }

        /// The catalog key of "This plan starts on %@. Tabula shows it from now." (the date as the app formats it).
        public static let startsLaterKey = "optivum.preview.startsLater"

        /// The plan says it starts after `today`. It is applied at once anyway (OPT-4: the date can be years wrong), so the pupil
        /// is told that the lessons shown from now are the new plan's.
        public func startsLater(than today: LocalDate) -> Bool { validFrom.map { $0 > today } ?? false }
    }

    public var school: OptivumSchool
    public var selection: OptivumTimetable.Selection
    /// The snapshot applied last (the planner's `previous`).
    public var previous: SchoolSnapshot?
    public var status: Status
    public var plan: Plan
    /// The last refresh applied another plan version than the one before (other "valid from" or generation date).
    public var isNewPlan = false

    public init(school: OptivumSchool, selection: OptivumTimetable.Selection, previous: SchoolSnapshot?, plan: Plan, at date: Date) {
        self.school = school
        self.selection = selection
        self.previous = previous
        self.plan = plan
        status = Status(at: date)
    }

    public var scope: String { OptivumTimetable.scope(school: school, className: selection.className) }
    public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: Self.source, scope: scope) }

    /// A refresh that did not arrive. `false` = nothing recorded ("unreachable" while the app is not in front is iOS suspending
    /// it). An open class or group question stays until it is answered or another question replaces it: a failed refresh only
    /// notes the attempt; the caller shows the failure beside the question. An empty plan (between two versions) is shown and
    /// tried again in 6 hours, never counted (it would otherwise stop refreshing until the new plan).
    @discardableResult
    public mutating func recordFailure(_ problem: Problem, appActive: Bool, at date: Date) -> Bool {
        if status.problem?.isQuestion == true, !problem.isQuestion {
            guard problem != .unreachable || appActive else { return false }
            status.lastAttempt = date
            return true
        }
        if problem == .empty {
            status.asked(at: date)
            status.problem = .empty
            return true
        }
        return status.failed(problem, appActive: appActive, at: date)
    }

    /// A refresh that arrived, applied with `applied`. `true` = ask about the much smaller answer (nothing changed yet).
    public mutating func recordRefresh(_ result: OptivumRefresh.Result, applied: CalendarLinkApply, at date: Date) -> Bool {
        switch applied {
        case .applied:
            status.succeeded(at: date)
            previous = result.snapshot.keepingUnread(from: previous)
            isNewPlan = result.plan != plan
            plan = result.plan
        case .suspicious:
            status.asked(at: date)
            return true
        case .timetableDeleted:
            status.failed(.timetableDeleted, at: date)
        case .refused:
            status.failed(.notApplied, at: date)
        }
        return false
    }
}

/// The much smaller answer waiting for Apply Anyway (the shared `SchoolPendingAnswer`).
public typealias OptivumPendingAnswer = SchoolPendingAnswer<OptivumRefresh.Result>

/// One refresh of a connection: the class list → the class looked up by NAME → its page → the snapshot to apply.
public enum OptivumRefresh {
    public struct Result: Sendable {
        public var snapshot: SchoolSnapshot
        public var leftOut: OptivumTimetable.LeftOut
        public var plan: OptivumConnection.Plan
    }

    /// Throws `OptivumConnection.Problem` (`classNotFound`, `groupsChanged` are questions: nothing is applied) or
    /// `CancellationError`.
    public static func run(_ connection: OptivumConnection, wire: any OptivumWire) async throws -> Result {
        do {
            let entry = try await OptivumConnecting.readList(connection.school, wire: wire).entry(named: connection.selection.className)
            let timetable = try await OptivumConnecting.readClass(connection.school, entry, wire: wire)
            let (snapshot, leftOut) = try timetable.snapshot(school: connection.school, selection: connection.selection)
            return Result(snapshot: snapshot, leftOut: leftOut, plan: .init(timetable.page))
        } catch let error as OptivumError {
            throw OptivumConnection.Problem(error)
        }
    }
}
