// When a school connection refreshes by itself (CALENDAR_LINKS §3, SCHOOL_SYNC §5), shared by MAIS and AIS: after 6 hours,
// 1 h / 3 h after failures, never after three failures in a row or a problem only the user can fix. Moved here from
// `MAISConnection.Status` unchanged (same keys in the file).
import Foundation
import TimetableCore

/// A connection's problem as the status keeps it.
public protocol SchoolRefreshProblem: Codable, Hashable, Sendable {
    /// Automatic refresh stops: only the user can fix it (S5).
    var pausesRefresh: Bool { get }
    /// Offline, a timeout: not counted while the app is not in front.
    static var unreachable: Self { get }
}

public struct SchoolRefreshStatus<Problem: SchoolRefreshProblem>: Codable, Hashable, Sendable {
    public var lastSuccess: Date?
    public var lastAttempt: Date?
    public var failures = 0
    public var problem: Problem?

    public init(at date: Date) {
        lastSuccess = date
        lastAttempt = date
    }

    /// Automatic refresh has stopped; a manual refresh still runs.
    public var isPaused: Bool { problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures }

    /// After 6 hours, 1 h / 3 h after failures, never after three failures in a row or a problem only the user can fix.
    public func isDue(now: Date) -> Bool {
        guard !isPaused else { return false }
        let tries = failures == 0 ? [lastSuccess, lastAttempt] : [lastSuccess]
        if let last = tries.compactMap(\.self).max(), now >= last, now.timeIntervalSince(last) < CalendarLinkPolicy.refreshAfter {
            return false
        }
        if failures > 0, let attempt = lastAttempt, now >= attempt,
           now.timeIntervalSince(attempt) < CalendarLinkPolicy.retryAfter[min(failures, CalendarLinkPolicy.retryAfter.count) - 1] {
            return false
        }
        return true
    }

    public mutating func succeeded(at date: Date) {
        lastSuccess = date
        lastAttempt = date
        failures = 0
        problem = nil
    }

    /// The school answered (the session works), but the answer is much smaller: Apply Anyway is asked. Not a success (the last
    /// applied answer stays the one), but an old problem and its failures go.
    public mutating func asked(at date: Date) {
        lastAttempt = date
        failures = 0
        problem = nil
    }

    /// `false` = nothing recorded: "unreachable" while the app was not in front is iOS suspending it, not a failure.
    @discardableResult
    public mutating func failed(_ problem: Problem, appActive: Bool = true, at date: Date) -> Bool {
        if problem == .unreachable, !appActive { return false }
        lastAttempt = date
        self.problem = problem
        if !problem.pausesRefresh { failures += 1 }
        return true
    }
}
