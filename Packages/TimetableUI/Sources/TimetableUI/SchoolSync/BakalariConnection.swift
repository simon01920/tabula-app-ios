// The Bakaláři connection as the device keeps it (SCHOOL_SYNC_BAKALARI, SCHOOL_SYNC §5): the school, the class and its choices,
// the snapshot applied last and when it refreshes (the shared `SchoolRefreshStatus`: after 6 hours, 1 h / 3 h after failures,
// never after three failures in a row or a problem only the user can fix). A public page: no session, no password, no Keychain.
// Kept in a device-local file like EduPage's connection (not in the synced database).
import Foundation
import TimetableCore

public struct BakalariConnection: Codable, Hashable, Sendable {
    public static let source = "bakalari"

    /// Why the last refresh did not arrive. Keys: the matching `BakalariError` text where there is one.
    public enum Problem: String, SchoolRefreshProblem, CaseIterable, Error {
        case invalidAddress, notSecure, certificate, unreachable, moved, signInRequired, notPublished, empty, unreadable, tooLarge,
             classNotFound, groupsChanged
        /// The stored class shows another name, or its ID is gone: "Which class are you in now?" (`classSuggestions`).
        case classChanged
        /// The user deleted the connection's timetable.
        case timetableDeleted
        /// The data was read but the database refused the change.
        case refused

        public var l10nKey: String {
            switch self {
            case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
            case .refused: "bakalari.problem.refused"
            case .classChanged: "bakalari.problem.classChanged"
            default: BakalariError(rawValue: rawValue)?.l10nKey ?? BakalariError.unreadable.l10nKey
            }
        }

        /// Automatic refresh stops: only the user (or the school) can fix these. An empty week (holidays), a certificate, a
        /// time-out or a page that could not be read are tried again later.
        public var pausesRefresh: Bool {
            [.invalidAddress, .notSecure, .moved, .signInRequired, .notPublished, .classNotFound, .groupsChanged, .classChanged,
             .timetableDeleted].contains(self)
        }

        public init(_ error: BakalariError) { self = Problem(rawValue: error.rawValue) ?? .unreadable }
    }

    public typealias Status = SchoolRefreshStatus<Problem>

    public var school: BakalariSchool
    /// The finder's name of the school (or its host), only for showing.
    public var schoolName: String
    public var selection: BakalariTimetable.Selection
    /// The snapshot applied last (the planner's `previous`).
    public var previous: SchoolSnapshot?
    public var status: Status
    /// With `classChanged`: the classes to offer (the one the old ID shows now, the one with the old name); only the user's answer
    /// changes the stored class.
    public var classSuggestions: [BakalariPage.SchoolClass]?

    public init(school: BakalariSchool, schoolName: String, selection: BakalariTimetable.Selection, previous: SchoolSnapshot?, at date: Date) {
        self.school = school
        self.schoolName = schoolName
        self.selection = selection
        self.previous = previous
        status = Status(at: date)
    }

    public var scope: String { BakalariTimetable.scope(school: school, classID: selection.classID) }
    public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: Self.source, scope: scope) }

    /// A refresh that did not arrive. `false` = nothing recorded ("unreachable" while the app is not in front is iOS suspending it).
    /// An empty week is the school's holidays, not a failure: it is shown and tried again in 6 hours, never pausing (the
    /// connection would otherwise stop for the rest of the holidays).
    /// An open class question stays until it is answered or a refresh reads the stored class again: a failed (manual) refresh
    /// only notes the attempt; the caller shows the failure beside the question.
    @discardableResult
    public mutating func recordFailure(_ problem: Problem, appActive: Bool, at date: Date) -> Bool {
        if status.problem == .classChanged {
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

    /// The refresh found the class changed: nothing is applied, automatic refresh waits for the answer (the shared `asked`).
    public mutating func askClass(_ suggestions: [BakalariPage.SchoolClass], at date: Date) {
        status.asked(at: date)
        status.problem = .classChanged
        classSuggestions = suggestions
    }

    /// A refresh that arrived, applied with `applied`. `true` = ask about the much smaller answer (nothing changed yet).
    public mutating func recordRefresh(_ result: BakalariRefresh.Result, applied: CalendarLinkApply, at date: Date) -> Bool {
        switch applied {
        case .applied:
            status.succeeded(at: date)
            classSuggestions = nil
            previous = result.snapshot.keepingUnread(from: previous)
            selection = result.selection
        case .suspicious:
            status.asked(at: date)
            return true
        case .timetableDeleted:
            status.failed(.timetableDeleted, at: date)
        case .refused:
            status.failed(.refused, at: date)
        }
        return false
    }
}

/// The much smaller answer waiting for Apply Anyway. A newer answer (or a class question, Remove, a new connect) withdraws it;
/// Apply takes only the answer the user was asked about, once.
public typealias BakalariPendingAnswer = SchoolPendingAnswer<BakalariRefresh.Result>

/// Shared by Bakaláři and ПС-Розклад (`Result`: what Apply Anyway applies).
public struct SchoolPendingAnswer<Result: Sendable>: Sendable {
    public private(set) var id: UUID?
    public private(set) var result: Result?

    public init() {}

    public var isWaiting: Bool { id != nil }

    public mutating func ask(_ result: Result) {
        id = UUID()
        self.result = result
    }

    public mutating func withdraw() {
        id = nil
        result = nil
    }

    /// The answer asked about as `asked` (the ID when the user tapped), or `nil` when a newer one came in or none waits.
    public mutating func take(asked: UUID?) -> Result? {
        guard let id, id == asked, let result else { return nil }
        withdraw()
        return result
    }
}

extension BakalariConnection {
    /// Add as New / Replace from the preview (the user saw its counts: confirmed). With `replacing`, the automatic copy of the
    /// database comes first: `writeBackup()` failing stops everything (`nil`: nothing is replaced). Add writes no copy.
    public static func connectMutation(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: Timetable.ID?, today: LocalDate,
                                       writeBackup: () -> Bool) -> DatabaseMutation? {
        .connecting(replacing: replacing, writeBackup: writeBackup) {
            .applySchoolSync(previous: previous, current: current, replacing: replacing, confirmed: true, today: today)
        }
    }
}

/// One refresh of a connection: the school's three pages → the snapshot to apply.
public enum BakalariRefresh {
    public struct Result: Sendable {
        public var snapshot: SchoolSnapshot
        /// With the class ID and the week of the cycle checked again.
        public var selection: BakalariTimetable.Selection
    }

    /// Reads the permanent week, this week and next week again, checks the groups and the week, and makes the snapshot. Throws
    /// `BakalariConnection.Problem`, `BakalariClassChanged` (ask the user; nothing is applied) or `CancellationError`.
    public static func run(_ connection: BakalariConnection, wire: any BakalariWire, today: LocalDate) async throws -> Result {
        do {
            let read = try await BakalariConnecting.readClass(connection.school, id: connection.selection.classID,
                                                              name: connection.selection.className, wire: wire, offered: nil, today: today)
            var selection = connection.selection
            try read.timetable.check(selection)
            selection = read.timetable.refreshed(selection, dated: read.dated)
            let (snapshot, _) = try read.timetable.snapshot(school: connection.school, selection: selection, dated: read.dated, today: today)
            return Result(snapshot: snapshot, selection: selection)
        } catch let error as BakalariError {
            throw BakalariConnection.Problem(error)
        }
    }
}
