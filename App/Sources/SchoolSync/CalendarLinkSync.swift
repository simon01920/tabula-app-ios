// Keeps the calendar link connection up to date (docs/specs/CALENDAR_LINKS.md §2–§4, §7). The policy, the window and the state
// changes are TimetableCore's (`CalendarLinkPolicy`, `CalendarLinkFeed`, `CalendarLinkConnection`); this class reads the Keychain
// and the file, sends one request at a time, applies with `applySchoolSync` and writes the state back. Never logs a link.
import Foundation
import Observation
import TimetableCore
import TimetableUI

@MainActor
@Observable
final class CalendarLinkSync {
    /// A much smaller answer, waiting for Apply Anyway (memory only).
    struct Pending: Sendable {
        let snapshot: SchoolSnapshot
        let etag: String?
        let lastModified: String?
    }

    private(set) var connection: CalendarLinkConnection?
    private(set) var isRefreshing = false
    private(set) var pending: Pending?

    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: CalendarLinkStore
    @ObservationIgnored private var isLoaded = false

    static let backupLabel = "calendar-link"

    init(model: AppModel, store: CalendarLinkStore) {
        self.model = model
        self.store = store
    }

    /// Reads the connection file once it can be read (not while the device is locked).
    func load() {
        guard !isLoaded else { return }
        switch store.load() {
        case .none:
            store.deleteLinks()   // a link left by an earlier installation of the app (CALENDAR_LINKS §6)
            isLoaded = true
        case .connection(let connection):
            self.connection = connection
            isLoaded = true
        case .unreadable:
            break
        }
    }

    // MARK: Connect

    /// "Keep Up to Date" in the preview: the link to the Keychain, the snapshot into the database, then the file. Returns the
    /// catalog key of what went wrong, or `nil`.
    func connect(link: URL, snapshot: SchoolSnapshot, group: String?, replacing: Timetable.ID?) -> String? {
        load()
        guard connection == nil, let host = link.host() else { return "share.preview.error.apply" }
        let id = SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        guard replacing != id else { return "share.preview.error.apply" }   // never "replace" the synced timetable itself
        guard store.saveLink(link, account: snapshot.scope) else { return "calendarLink.error.keychain" }
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                           in: model.environment.backupDirectory)) != nil else {
                store.deleteLinks(account: snapshot.scope)
                return "settings.backup.error.copyFailed"
            }
        }
        guard case .applied = model.apply(.applySchoolSync(previous: nil, current: snapshot, replacing: replacing)) else {
            store.deleteLinks(account: snapshot.scope)
            return "share.preview.error.apply"
        }
        let made = CalendarLinkConnection(scope: snapshot.scope, host: host, group: group, name: snapshot.name, previous: snapshot,
                                          at: model.now)
        do {
            try store.save(made)
        } catch {
            store.deleteLinks(account: snapshot.scope)
            return "calendarLink.error.save"   // the lessons arrived once; they will not be updated
        }
        connection = made
        isLoaded = true
        return nil
    }

    // MARK: Refresh

    /// App opened, background task (`manual == false`: only when due); pull or Refresh Now (`true`).
    func refresh(manual: Bool) async {
        load()
        guard var current = connection, !isRefreshing, model.database != nil, !model.isReadOnly,
              manual || CalendarLinkPolicy.isDue(current, now: model.now) else { return }
        // Locked device: the Keychain item cannot be read. Skipped, not a failure.
        guard let link = store.link(account: current.scope) else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        let now = model.now
        let outcome = await Self.fetch(link, connection: current, timeZone: model.calendarContext.timeZone, today: model.today,
                                       languages: Bundle.main.preferredLocalizations)
        guard connection?.scope == current.scope else { return }   // removed meanwhile
        switch outcome {
        case .unchanged(let etag, let lastModified):
            current.succeeded(at: now, etag: etag, lastModified: lastModified, snapshot: nil)
        case .failed(let problem):
            current.failed(problem, at: now)
        case .content(let snapshot, let etag, let lastModified):
            switch model.apply(.applySchoolSync(previous: current.previous, current: snapshot)) {
            case .applied:
                current.succeeded(at: now, etag: etag, lastModified: lastModified, snapshot: snapshot)
                pending = nil
            case .failed(.schoolSync(.suspiciousAnswer)):
                pending = Pending(snapshot: snapshot, etag: etag, lastModified: lastModified)
                current.lastAttempt = now
            case .failed(.schoolSync(.timetableDeleted)):
                current.failed(.timetableDeleted, at: now)
            default:
                current.failed(.unreadable, at: now)
            }
        }
        persist(current)
    }

    /// The question about a much smaller answer: the user applies it anyway.
    func applyPending() {
        guard let pending, var current = connection else { return }
        self.pending = nil
        guard case .applied = model.apply(.applySchoolSync(previous: current.previous, current: pending.snapshot, confirmed: true)) else {
            return
        }
        current.succeeded(at: model.now, etag: pending.etag, lastModified: pending.lastModified, snapshot: pending.snapshot)
        persist(current)
    }

    func dismissPending() { pending = nil }

    /// The `BGAppRefreshTask` handler's part: refresh when due, then write the database before the task ends.
    func backgroundRefresh() async {
        await refresh(manual: false)
        await model.flush()
    }

    /// A new link from the university for the same connection: same scope, so the same lessons.
    func replaceLink(_ link: URL) async -> String? {
        guard var current = connection, let host = link.host() else { return "share.preview.error.apply" }
        guard store.saveLink(link, account: current.scope) else { return "calendarLink.error.keychain" }
        current.linkReplaced(host: host)
        persist(current)
        await refresh(manual: true)
        return nil
    }

    // MARK: Remove

    /// Settings › Remove Connection. Works offline and at once (S22). `deleteLessons`: everything that came from the link goes,
    /// with the backups made for it (S23); what the user made stays.
    func remove(deleteLessons: Bool) {
        load()
        guard let current = connection else { return }
        if deleteLessons, let previous = current.previous {
            model.apply(.applySchoolSync(previous: previous, current: CalendarLinkFeed.emptied(previous), confirmed: true))
            for entry in BackupFolder.entries(in: model.environment.backupDirectory)
            where entry.url.lastPathComponent.contains("-\(Self.backupLabel)") {
                try? FileManager.default.removeItem(at: entry.url)
            }
        }
        store.deleteLinks(account: current.scope)
        store.deleteFile()
        connection = nil
        pending = nil
    }

    // MARK: Private

    private func persist(_ updated: CalendarLinkConnection) {
        connection = updated
        try? store.save(updated)   // locked device: the next refresh writes it again
    }

    private enum Outcome: Sendable {
        case unchanged(etag: String?, lastModified: String?)
        case content(SchoolSnapshot, etag: String?, lastModified: String?)
        case failed(CalendarLinkProblem)
    }

    /// One conditional GET, then the feed as a snapshot with its window, off the main actor.
    @concurrent
    private static func fetch(_ link: URL, connection: CalendarLinkConnection, timeZone: TimeZone, today: LocalDate,
                              languages: [String]) async -> Outcome {
        let answer: HTTPSFetch.Answer
        do {
            answer = try await HTTPSFetch.get(link, etag: connection.etag, lastModified: connection.lastModified,
                                              maxBytes: ICSImport.maxBytes)
        } catch {
            return .failed(error.code == .dataLengthExceedsMaximum ? .tooLarge : .download)
        }
        switch CalendarLinkPolicy.answer(status: answer.status) {
        case .notModified: return .unchanged(etag: nil, lastModified: nil)
        case .linkGone: return .failed(.linkGone)
        case .failed: return .failed(.download)
        case .content:
            do {
                let calendar = try CalendarLinkFeed.read(answer.data, languages: languages)
                let result = try CalendarLinkFeed.snapshot(calendar, scope: connection.scope, name: connection.name,
                                                           group: connection.group, timeZone: timeZone, today: today)
                // Nothing in it (holidays, an empty window): a success that changes nothing.
                guard !result.isEmpty else { return .unchanged(etag: answer.etag, lastModified: answer.lastModified) }
                return .content(result.snapshot, etag: answer.etag, lastModified: answer.lastModified)
            } catch {
                return .failed(error == .tooLarge ? .tooLarge : .unreadable)
            }
        }
    }
}
