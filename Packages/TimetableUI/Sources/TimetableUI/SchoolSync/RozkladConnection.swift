// The ПС-Розклад connection as the device keeps it (SCHOOL_SYNC_ROZKLAD §4, §4a; SCHOOL_SYNC §5): the university, the group and
// its hidden subgroups, the snapshot applied last and when it refreshes (the shared `SchoolRefreshStatus`: after 6 hours, 1 h / 3 h
// after failures, never after three failures in a row or a problem only the user can fix). A public timetable: no session, no
// password, no Keychain. Kept in a device-local file like Bakaláři's connection (not in the synced database).
// Planning goes only through `RozkladTimetable.plan` (§4), with the stored snapshot the app loads from the file right before.
import Foundation
import TimetableCore

public struct RozkladConnection: Codable, Hashable, Sendable {
    public static let source = RozkladTimetable.source

    /// Why the last refresh did not arrive. Keys: the matching `RozkladError` text where there is one.
    public enum Problem: String, SchoolRefreshProblem, CaseIterable, Error {
        case invalidAddress, notSecure, certificate, unreachable, moved, notPublished, notReady, busy, unreadable, tooLarge,
             groupNotFound
        /// The server names the group differently now: "Use the new name" or Choose Group (`renamedTo`).
        case groupRenamed
        /// The user deleted the connection's timetable.
        case timetableDeleted
        /// The data was read but the database refused the change (or the app asked wrongly: nothing was written).
        case refused

        public var l10nKey: String {
            switch self {
            case .timetableDeleted: SchoolSyncError.timetableDeleted.l10nKey
            case .refused: "rozklad.problem.refused"
            default: RozkladError(rawValue: rawValue)?.l10nKey ?? RozkladError.unreadable.l10nKey
            }
        }

        /// Automatic refresh stops: only the user (or the university) can fix these. Maintenance, a timetable not released yet,
        /// a certificate, a time-out or an answer that could not be read are tried again later.
        public var pausesRefresh: Bool {
            [.invalidAddress, .notSecure, .moved, .notPublished, .groupNotFound, .groupRenamed, .timetableDeleted].contains(self)
        }

        public init(_ error: RozkladError) { self = Problem(rawValue: error.rawValue) ?? .unreadable }
    }

    public typealias Status = SchoolRefreshStatus<Problem>

    public var university: RozkladUniversity
    public var selection: RozkladTimetable.Selection
    /// The snapshot applied last (`stored` of the next plan, read from the file right before it).
    public var previous: SchoolSnapshot?
    public var status: Status
    /// With `groupRenamed`: the name the server gives the group now. Only the user's answer changes the stored name.
    public var renamedTo: String?
    /// The last answer had no lesson from today on (holidays): nothing was written, refresh goes on.
    public var noLessonsInPeriod: Bool

    public init(university: RozkladUniversity, selection: RozkladTimetable.Selection, previous: SchoolSnapshot?, at date: Date) {
        self.university = university
        self.selection = selection
        self.previous = previous
        status = Status(at: date)
        noLessonsInPeriod = false
    }

    /// The core's scope (`host[:port]|group:<ID>`): the ID, so a rename the user confirms keeps the timetable.
    public static func scope(_ university: RozkladUniversity, groupID: String) -> String { university.key + "|group:" + groupID }
    public var scope: String { Self.scope(university, groupID: selection.groupID) }
    public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: Self.source, scope: scope) }

    /// A refresh that did not arrive. `false` = nothing recorded ("unreachable" while the app is not in front is iOS suspending
    /// it). An open rename question stays until it is answered or a refresh reads the group again: a failed refresh only notes
    /// the attempt; the caller shows the failure beside the question.
    @discardableResult
    public mutating func recordFailure(_ problem: Problem, appActive: Bool, at date: Date) -> Bool {
        if status.problem == .groupRenamed {
            guard problem != .unreachable || appActive else { return false }
            status.lastAttempt = date
            return true
        }
        return status.failed(problem, appActive: appActive, at: date)
    }

    /// The server names the group `name` now: nothing is applied, automatic refresh waits for the answer.
    public mutating func askRename(_ name: String, at date: Date) {
        status.asked(at: date)
        status.problem = .groupRenamed
        renamedTo = name
    }

    /// "Use the New Name": the same group ID under the server's new name (same scope, same timetable). `false` when no rename
    /// is asked (the name comes cleaned from the core). The next refresh (Refresh Now) reads it.
    public mutating func acceptRename() -> Bool {
        guard status.problem == .groupRenamed, let name = renamedTo, !name.isEmpty else { return false }
        selection.groupName = name
        renamedTo = nil
        status.problem = nil
        return true
    }

    /// Holidays: the server answered, nothing was written; shown as the status, refresh goes on as usual.
    public mutating func recordHolidays(at date: Date) {
        status.succeeded(at: date)
        renamedTo = nil
        noLessonsInPeriod = true
    }

    /// A refresh that arrived, applied with `applied`. `true` = ask about the much smaller answer (nothing changed yet).
    public mutating func recordRefresh(_ sync: RozkladTimetable.Sync, applied: CalendarLinkApply, at date: Date) -> Bool {
        switch applied {
        case .applied:
            status.succeeded(at: date)
            renamedTo = nil
            noLessonsInPeriod = false
            previous = sync.snapshot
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

/// One refresh: the lessons of the group for the default range, then what to do with them (pure: the app passes the stored
/// connection it just loaded from the file and its database).
public enum RozkladRefresh {
    /// A lessons answer and the request it answers (`RozkladTimetable.plan` takes the dates from the request).
    public struct Fetched: Hashable, Sendable {
        public var request: RozkladRequest
        public var lessons: RozkladLessons

        public init(request: RozkladRequest, lessons: RozkladLessons) {
            self.request = request
            self.lessons = lessons
        }
    }

    /// The group's lessons for last week and the next five (today in Kyiv). Throws `RozkladConnection.Problem` or
    /// `CancellationError`.
    public static func fetch(_ university: RozkladUniversity, groupID: String, wire: any RozkladWire, now: Date) async throws -> Fetched {
        do {
            let request = try RozkladRequest.lessons(university, groupID: groupID, range: RozkladRequest.defaultRange(today: RozkladRequest.today(at: now)))
            return Fetched(request: request, lessons: try RozkladLessons(answer: try await RozkladClient.send(request, wire: wire)))
        } catch let error as RozkladError {
            throw RozkladConnection.Problem(error)
        }
    }

    public enum Decision: Sendable {
        /// Apply `DatabaseMutation.applyRozklad` with the same arguments; store `snapshot` once it is applied.
        case apply(RozkladTimetable.Sync)
        /// Holidays: nothing is written (`recordHolidays`).
        case holidays
        /// A much smaller answer (or no lessons on a first connect): ask; `confirmed: true` applies it.
        case ask
        /// The server names the group differently now: ask (`askRename`).
        case renamed(String)
        case failed(RozkladConnection.Problem)
        /// A programming error (`RozkladTimetable.Misuse`): nothing is written; the app asserts in debug builds.
        case misuse
    }

    /// What `fetched` means for `connection` (the one just loaded from the file) and `database`. Never writes.
    public static func decide(_ fetched: Fetched, connection: RozkladConnection, database: TabulaDatabase, now: Date,
                              confirmed: Bool = false) -> Decision {
        do {
            let sync = try RozkladTimetable.plan(stored: connection.previous, answer: fetched.lessons, request: fetched.request,
                                                 selection: connection.selection, now: now, database: database,
                                                 timetableID: connection.timetableID, confirmed: confirmed)
            return sync.noLessonsInPeriod ? .holidays : .apply(sync)
        } catch RozkladError.groupRenamed {
            return fetched.lessons.object.map(Decision.renamed) ?? .failed(.unreadable)
        } catch let error as RozkladError {
            return .failed(RozkladConnection.Problem(error))
        } catch SchoolSyncError.suspiciousAnswer, SchoolSyncError.noLessons {
            return .ask
        } catch SchoolSyncError.timetableDeleted {
            return .failed(.timetableDeleted)
        } catch is RozkladTimetable.Misuse {
            return .misuse
        } catch {
            return .failed(.refused)
        }
    }
}

/// The much smaller answer waiting for Apply Anyway (the shared `SchoolPendingAnswer`).
public typealias RozkladPendingAnswer = SchoolPendingAnswer<RozkladRefresh.Fetched>

extension DatabaseMutation {
    /// Writes `fetched` into the group's own timetable, planned inside the step through `RozkladTimetable.plan` against the
    /// database it is applied to (§4: the one entry point). `stored`: the snapshot loaded from the connection file right before
    /// (`nil` on a first connect). Holidays write nothing. `replacing`, `confirmed` as `applySchoolSync`; a much smaller answer
    /// without `confirmed` throws `MutationError.schoolSync`.
    public static func applyRozklad(_ fetched: RozkladRefresh.Fetched, stored: SchoolSnapshot?, selection: RozkladTimetable.Selection,
                                    now: Date, replacing: Timetable.ID? = nil, confirmed: Bool = false) -> DatabaseMutation {
        let id = SchoolSyncPlanner.timetableID(source: RozkladConnection.source,
                                               scope: RozkladConnection.scope(fetched.request.university, groupID: selection.groupID))
        return syncing(id, replacing: replacing, label: "psrozklad sync") { database, id in
            do {
                let sync = try RozkladTimetable.plan(stored: stored, answer: fetched.lessons, request: fetched.request, selection: selection,
                                                     now: now, database: database, timetableID: id, confirmed: confirmed)
                return sync.noLessonsInPeriod ? nil : sync.plan
            } catch let error as SchoolSyncError {
                throw MutationError.schoolSync(error)
            }
        }
    }
}
