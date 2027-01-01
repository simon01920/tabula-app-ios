import Foundation

// Calendar links that refresh by themselves (docs/specs/CALENDAR_LINKS.md): the feed as a snapshot with its window, the
// connection's state, and when to refresh. Pure; the app does the Keychain, the file and the request. The link itself is a
// secret and never appears here: the connection holds only its host.

/// Why the last refresh did not arrive.
public enum CalendarLinkProblem: String, Codable, Hashable, Sendable, CaseIterable {
    /// 401, 403, 404 or 410: the university revoked or replaced the link. The data stays.
    case linkGone
    /// Offline, timeout, another status.
    case download
    /// The answer is not a calendar (a login page) or is damaged.
    case unreadable
    /// Over `ICSImport.maxBytes`.
    case tooLarge
    /// The user deleted the connection's timetable.
    case timetableDeleted
    /// The calendar was read but the database refused the change (validation, read-only store).
    case refused

    public var l10nKey: String { "calendarLink.problem." + rawValue }
}

/// What applying a refreshed snapshot did (the app maps `AppModel.apply`'s result to it).
public enum CalendarLinkApply: Hashable, Sendable {
    case applied
    /// Far fewer lessons than last time: the user is asked first.
    case suspicious
    case timetableDeleted
    case refused
}

/// One calendar link connection, as kept in the device-local connection file (never the link).
public struct CalendarLinkConnection: Codable, Hashable, Sendable {
    public static let source = "ics"

    /// SHA-256 of the normalised link when the connection was made (`scope(for:)`): part of every derived ID and the Keychain
    /// account. The same link on a second phone or after a reinstall finds the same timetable; Replace Link keeps it, so nothing
    /// is doubled. It reaches the database only inside derived UUIDs.
    public var scope: String
    /// Shown instead of the link.
    public var host: String
    /// The group chosen when the calendar names groups; `nil` = all.
    public var group: String?
    /// Name of the timetable it creates.
    public var name: String
    /// The zone of floating times, fixed when the connection is made: travelling never moves the lessons.
    public var timeZoneID: String
    public var lastSuccess: Date?
    public var lastAttempt: Date?
    /// Failed refreshes in a row.
    public var failures: Int
    public var problem: CalendarLinkProblem?
    /// Validators of the last 200 answer, for the next conditional request.
    public var etag: String?
    public var lastModified: String?
    /// The snapshot applied last (the planner's `previous`).
    public var previous: SchoolSnapshot?

    /// A new connection for `link`; only its host and the hash of the link are kept.
    public init?(link: URL, group: String?, name: String, timeZone: TimeZone, previous: SchoolSnapshot?, at date: Date) {
        guard let host = link.host, !host.isEmpty, let scope = Self.scope(for: link) else { return nil }
        self.scope = scope
        self.host = host
        self.group = group
        self.name = name
        timeZoneID = timeZone.identifier
        self.previous = previous
        lastSuccess = date
        lastAttempt = date
        failures = 0
    }

    /// The scope of a link: hex SHA-256 of its normalised https address (host in lower case, no default port, no fragment), so
    /// the same feed always gives the same IDs. `nil` for anything that is not an https address with a host.
    public static func scope(for link: URL) -> String? {
        guard var parts = URLComponents(url: link, resolvingAgainstBaseURL: false), parts.scheme?.lowercased() == "https",
              let host = parts.host, !host.isEmpty else { return nil }
        parts.scheme = "https"
        parts.host = host.lowercased()
        if parts.port == 443 { parts.port = nil }
        parts.fragment = nil
        guard let normalised = parts.string else { return nil }
        return TabulaSHA256.digest(Data(("tabula.calendar-link.v1|" + normalised).utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// The timetable `applySchoolSync` writes into (Add as New and Replace both use it).
    public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: Self.source, scope: scope) }

    /// The connection's zone; the timetable's when the stored one is unknown to this system.
    public func timeZone(fallback: TimeZone) -> TimeZone { TimeZone(identifier: timeZoneID) ?? fallback }

    /// Automatic refresh has stopped: the link is dead, the timetable is gone, or it failed too often. A manual refresh still runs.
    public var isPaused: Bool {
        problem == .linkGone || problem == .timetableDeleted || failures >= CalendarLinkPolicy.maxFailures
    }

    /// A refresh that arrived: `snapshot` is what was applied (`nil` = 304 or a file that changes nothing).
    public mutating func succeeded(at date: Date, etag: String?, lastModified: String?, snapshot: SchoolSnapshot?) {
        lastSuccess = date
        lastAttempt = date
        failures = 0
        problem = nil
        if etag != nil || lastModified != nil {
            self.etag = etag
            self.lastModified = lastModified
        }
        if let snapshot { previous = snapshot.keepingUnread(from: previous) }
    }

    /// A refresh that did not arrive. A dead link or a deleted timetable is not a failure to retry.
    public mutating func failed(_ problem: CalendarLinkProblem, at date: Date) {
        lastAttempt = date
        self.problem = problem
        if problem != .linkGone && problem != .timetableDeleted { failures += 1 }
    }

    /// The outcome of applying `snapshot` (already written to disk when `.applied`). `true` = ask the user about a much smaller
    /// answer; until then nothing changes and the next automatic refresh waits the usual 6 hours ("Not Now" is not asked again
    /// at every opening).
    public mutating func record(_ result: CalendarLinkApply, snapshot: SchoolSnapshot, etag: String?, lastModified: String?,
                                at date: Date) -> Bool {
        switch result {
        case .applied: succeeded(at: date, etag: etag, lastModified: lastModified, snapshot: snapshot)
        case .suspicious: lastAttempt = date
        case .timetableDeleted: failed(.timetableDeleted, at: date)
        case .refused: failed(.refused, at: date)
        }
        return result == .suspicious
    }

    /// A new link for the same connection (same scope, so the same IDs): the old validators and problems no longer apply.
    public mutating func linkReplaced(host: String) {
        self.host = host
        etag = nil
        lastModified = nil
        failures = 0
        problem = nil
    }
}

/// When to refresh, and what an answer means.
public enum CalendarLinkPolicy {
    /// Opening the app refreshes when the last try (successful, or answered with "Not Now") is older.
    public static let refreshAfter: TimeInterval = 6 * 60 * 60
    /// Wait before the next automatic try after the first, the second failure; after `maxFailures` automatic refresh stops.
    public static let retryAfter: [TimeInterval] = [60 * 60, 3 * 60 * 60]
    public static let maxFailures = 3

    /// An automatic refresh (app opened, background) is due.
    public static func isDue(_ connection: CalendarLinkConnection, now: Date) -> Bool {
        guard !connection.isPaused else { return false }
        // Without failures the last try counts too: a much smaller answer the user put off is asked again after 6 hours.
        let tries = connection.failures == 0 ? [connection.lastSuccess, connection.lastAttempt] : [connection.lastSuccess]
        if let last = tries.compactMap(\.self).max(), now.timeIntervalSince(last) < refreshAfter, now >= last { return false }
        if connection.failures > 0, let attempt = connection.lastAttempt, now >= attempt,
           now.timeIntervalSince(attempt) < retryAfter[min(connection.failures, retryAfter.count) - 1] {
            return false
        }
        return true
    }

    public enum Answer: Hashable, Sendable { case content, notModified, linkGone, failed }

    /// What an HTTP status means for a calendar link.
    public static func answer(status: Int) -> Answer {
        switch status {
        case 200: .content
        case 304: .notModified
        case 401, 403, 404, 410: .linkGone
        default: .failed
        }
    }

    /// What a transport error means; `nil` = not a failure, nothing changes: cancelled (background time ran out, Remove), or the
    /// app was not in front (iOS suspends it during a request, which arrives as "connection lost" or a timeout).
    public static func problem(for error: URLError, appActive: Bool) -> CalendarLinkProblem? {
        if error.code == .dataLengthExceedsMaximum { return .tooLarge }
        guard error.code != .cancelled, appActive else { return nil }
        return .download
    }

    /// Remove Connection may forget the link and the file only after Delete Lessons did its work (or there is no timetable left).
    public static func mayForget(after result: CalendarLinkApply) -> Bool { result == .applied || result == .timetableDeleted }
}

/// A calendar feed as a `SchoolSnapshot` with the dates it may change.
public enum CalendarLinkFeed {
    /// Reads a feed; every event is described as the calendar import reads it.
    public static func read(_ data: Data, languages: [String]) throws(ICSImportError) -> ICSSchoolCalendar {
        try ICSSchoolCalendar.read(data) { ICSEventInfo.standard($0, languages: languages) }
    }

    /// The dates a refresh may change (CALENDAR_LINKS §4). A file cannot say whether it holds the whole term or only a moving
    /// window, so it is always a window: from its first date, never before `today`, to its last date, so nothing after the file's
    /// last date is deleted. The planner (`today`) also freezes the past; the start here keeps past exams and the days before a
    /// feed that starts later. `nil` when the snapshot has no dated lesson or exam.
    public static func window(of snapshot: SchoolSnapshot, today: LocalDate) -> LocalDateRange? {
        let lessons = snapshot.timetable?.lessons.compactMap(\.validity) ?? []
        let dates = lessons.flatMap { [$0.start, $0.end] } + (snapshot.exams?.items.map(\.date) ?? [])
        guard let first = dates.min(), let last = dates.max() else { return nil }
        let start = max(first, today)
        return LocalDateRange(start: start, end: max(last, start))
    }

    /// The snapshot of `group` with its window. `previous`: the connection's last snapshot (keeps lesson IDs across refreshes);
    /// `database`: only when there is none (a reinstall, a second phone), so the lessons already there are recognised.
    public static func snapshot(_ calendar: ICSSchoolCalendar, scope: String, name: String, group: String?, timeZone: TimeZone,
                                today: LocalDate, previous: SchoolSnapshot? = nil,
                                database: TabulaDatabase? = nil) throws(ICSImportError) -> ICSSchoolCalendarResult {
        // shortcut: the file is expanded twice (once to find its dates, once with the window); fine for 5 MB, merge the passes if it is slow.
        let whole = try calendar.snapshot(source: CalendarLinkConnection.source, scope: scope, name: name, group: group,
                                          timeZone: timeZone, today: today, previous: previous, database: database)
        guard !whole.isEmpty, let window = window(of: whole.snapshot, today: today) else { return whole }
        return try calendar.snapshot(source: CalendarLinkConnection.source, scope: scope, name: name, group: group, timeZone: timeZone,
                                     today: today, window: window, previous: previous, database: database)
    }

    /// What "Delete Lessons" applies to `previous` (confirmed by the user): the same feed with nothing in it and no window, so
    /// every lesson, exam and subject that came from the link goes, the past too; what the user made stays (planner rules).
    public static func emptied(_ previous: SchoolSnapshot) -> SchoolSnapshot {
        var empty = previous
        empty.subjects = []
        empty.timetable?.lessons = []
        empty.timetable?.range = nil
        empty.exams = previous.exams.map { _ in SchoolPart(items: []) }
        return empty
    }
}

extension TabulaDatabase {
    /// The database for a calendar's reader (`CalendarLinkFeed.snapshot`) on a phone that does not know the link yet (a second
    /// phone, Keep and connecting again): lessons deleted from the timetable of `scope` count as there, so the reader recognises
    /// them and the planner leaves them deleted; otherwise one the user deleted would come back as new.
    public func forReader(source: String = CalendarLinkConnection.source, scope: String) -> TabulaDatabase {
        let timetable = SchoolSyncPlanner.timetableID(source: source, scope: scope)
        var copy = self
        for index in copy.lessons.indices where copy.lessons[index].isDeleted && copy.lessons[index].timetableID == timetable {
            copy.lessons[index].meta.isDeleted = false
        }
        return copy
    }
}
