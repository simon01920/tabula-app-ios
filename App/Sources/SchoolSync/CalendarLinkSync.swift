// Keeps the calendar link connection up to date (docs/specs/CALENDAR_LINKS.md §2–§4, §7). The decisions are TimetableCore's
// (`CalendarLinkPolicy`, `CalendarLinkFeed`, `CalendarLinkConnection.record`); this class reads the Keychain and the file, sends
// one request at a time, applies with `applySchoolSync` and writes the state back. Never logs a link.
// Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous` (a crash in
// between must not make the next refresh plan against a snapshot the database never saw).
// One operation at a time: connect, refresh, Apply Anyway, Replace Link and Remove run through `exclusively`, which waits for the
// running one (bounded by the request timeouts) or, for Remove, cancels it; a user's tap is never dropped.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class CalendarLinkSync {
    /// A much smaller answer, waiting for Apply Anyway (memory only; kept until the user answers).
    struct Pending: Sendable {
        let id = UUID()
        let snapshot: SchoolSnapshot
        /// The planner's `previous` (`ICSSchoolCalendarResult.plannerPrevious`).
        let previous: SchoolSnapshot?
        let etag: String?
        let lastModified: String?
    }

    private(set) var connection: CalendarLinkConnection?
    private(set) var isRefreshing = false
    private(set) var pending: Pending?
    /// Set while a sheet that is about to close is up (Replace Link): the question waits until it is gone.
    var holdsQuestion = false

    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: CalendarLinkStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?

    /// The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here.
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

    /// "Keep Up to Date" in the preview: the link to the Keychain, the snapshot into the database and onto the disk, then the
    /// file. `previous` is the preview's `plannerPrevious`: lessons a reinstall or a second phone already has. Returns the catalog
    /// key of what went wrong, or `nil`.
    func connect(link: URL, snapshot: SchoolSnapshot, previous: SchoolSnapshot?, group: String?, replacing: Timetable.ID?) async -> String? {
        await exclusively {
            await self.performConnect(link: link, snapshot: snapshot, previous: previous, group: group, replacing: replacing)
        }
    }

    private func performConnect(link: URL, snapshot: SchoolSnapshot, previous: SchoolSnapshot?, group: String?,
                                replacing: Timetable.ID?) async -> String? {
        load()
        guard connection == nil,
              let made = CalendarLinkConnection(link: link, group: group, name: snapshot.name,
                                                timeZone: model.calendarContext.timeZone, previous: snapshot, at: model.now),
              made.scope == snapshot.scope   // the preview read the feed with the link's scope
        else { return "share.preview.error.apply" }
        store.deleteLinks()   // one link per device: nothing older stays behind
        guard store.saveLink(link, account: made.scope) else { return "calendarLink.error.keychain" }
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                           in: model.environment.backupDirectory)) != nil else {
                store.deleteLinks()
                return "settings.backup.error.copyFailed"
            }
        }
        // After Delete the timetable is still there with nothing of the school in it: everything comes back (not "the user's wish").
        let known = SchoolSnapshot.previousForConnecting(known: previous, current: snapshot, database: model.database,
                                                         today: model.today)
        guard Self.result(of: model.apply(.applySchoolSync(previous: known, current: snapshot, replacing: replacing,
                                                                  confirmed: true, today: model.today))) == .applied else {
            store.deleteLinks()
            return "share.preview.error.apply"
        }
        guard await model.flushForSync(), (try? store.save(made)) != nil else {
            store.deleteLinks()
            return "calendarLink.error.save"   // the lessons arrived once; they will not be updated
        }
        connection = made
        isLoaded = true
        return nil
    }

    // MARK: Refresh

    /// App opened, background task (`manual == false`: only when due); pull or Refresh Now (`true`). Returns the catalog key of
    /// a problem, or `nil`.
    @discardableResult
    func refresh(manual: Bool) async -> String? {
        if !manual, operation != nil { return nil }   // an automatic refresh never queues behind another operation
        return await exclusively { await self.performRefresh(manual: manual) }
    }

    private func performRefresh(manual: Bool) async -> String? {
        load()
        guard let start = connection, model.database != nil, !model.isReadOnly,
              manual || CalendarLinkPolicy.isDue(start, now: model.now) else { return nil }
        // Locked device: the Keychain item cannot be read. Skipped, not a failure.
        guard let link = store.link(account: start.scope) else { return nil }
        let outcome = await Self.fetch(link, connection: start, timeZone: start.timeZone(fallback: model.calendarContext.timeZone),
                                       today: model.today, languages: Bundle.main.preferredLocalizations,
                                       database: start.previous == nil ? model.database?.forReader(scope: start.scope) : nil)
        return await finish(outcome, scope: start.scope)
    }

    /// The question about a much smaller answer: the user applies it anyway (after a running operation ends). Returns the
    /// catalog key of what went wrong, or `nil`.
    @discardableResult
    func applyPending() async -> String? {
        let asked = pending?.id
        return await exclusively { await self.performApplyPending(asked) }
    }

    /// `asked`: the answer pending when the user tapped. One that came in since was not what they agreed to.
    private func performApplyPending(_ asked: UUID?) async -> String? {
        guard connection != nil else { return "share.preview.error.apply" }   // removed meanwhile
        // A newer answer is in (its own question stays), or none waits any more: nothing to apply.
        guard let pending, pending.id == asked else { return nil }
        self.pending = nil
        let result = Self.result(of: model.apply(.applySchoolSync(previous: pending.previous, current: pending.snapshot,
                                                                  confirmed: true, today: model.today)))
        if result == .applied, !(await model.flushForSync()) { return CalendarLinkProblem.refused.l10nKey }
        guard var current = connection else { return "share.preview.error.apply" }
        _ = current.record(result == .suspicious ? .refused : result, snapshot: pending.snapshot, etag: pending.etag,
                           lastModified: pending.lastModified, at: model.now)
        persist(current)
        return current.problem?.l10nKey
    }

    func dismissPending() { pending = nil }

    /// The `BGAppRefreshTask` handler's part: refresh when due (the database is written inside).
    func backgroundRefresh() async {
        await refresh(manual: false)
    }

    /// A new link from the university for the same connection: the connection keeps its scope (the old link's hash), so the
    /// lessons keep their IDs and nothing is doubled. The new link is loaded and
    /// read first; the old one is replaced only when that worked. Returns the catalog key of what went wrong, or `nil`.
    func replaceLink(_ link: URL) async -> String? {
        await exclusively { await self.performReplaceLink(link) }
    }

    private func performReplaceLink(_ link: URL) async -> String? {
        load()
        guard let start = connection, let host = link.host() else { return "share.preview.error.apply" }
        var fresh = start
        fresh.linkReplaced(host: host)
        let outcome = await Self.fetch(link, connection: fresh, timeZone: start.timeZone(fallback: model.calendarContext.timeZone),
                                       today: model.today, languages: Bundle.main.preferredLocalizations,
                                       database: start.previous == nil ? model.database?.forReader(scope: start.scope) : nil)
        switch outcome {
        case .transport(let error): return (CalendarLinkPolicy.problem(for: error, appActive: true) ?? .download).l10nKey
        case .failed(let problem): return problem.l10nKey
        case .unchanged, .content: break
        }
        guard var current = connection, current.scope == start.scope else { return nil }
        guard store.saveLink(link, account: current.scope) else { return "calendarLink.error.keychain" }
        current.linkReplaced(host: host)
        persist(current)
        return await finish(outcome, scope: current.scope)
    }

    // MARK: Remove

    /// Settings › Remove Connection, offline and at once (S22). `deleteLessons`: everything that came from the link goes; what
    /// the user made stays, and the backup made before "Replace" stays too (it is the user's own timetable). The link and the
    /// file go only when that worked; otherwise the catalog key of the apply error is returned and nothing is forgotten.
    func remove(deleteLessons: Bool) async -> String? {
        await exclusively(cancelling: true) { await self.performRemove(deleteLessons: deleteLessons) }
    }

    private func performRemove(deleteLessons: Bool) async -> String? {
        load()
        guard let current = connection else { return nil }   // already gone: nothing left to do
        if deleteLessons, let previous = current.previous {
            let result = Self.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
            // Not on the disk (full storage): the connection stays, so Delete can be tried again.
            guard await model.flushForSync() else { return "school.delete.error.save" }
        }
        guard connection?.scope == current.scope else { return nil }
        store.deleteLinks()
        store.deleteFile()
        connection = nil
        pending = nil
        return nil
    }

    // MARK: Private

    /// Applies what a request brought into the connection as it is now (it may have changed while the request ran).
    private func finish(_ outcome: Outcome, scope: String) async -> String? {
        guard var current = connection, current.scope == scope else { return nil }   // removed meanwhile
        let now = model.now
        switch outcome {
        case .transport(let error):
            // Cancelled, or the app was not in front (iOS suspends it mid-request: "connection lost"): not a failure.
            guard let problem = CalendarLinkPolicy.problem(for: error, appActive: UIApplication.shared.applicationState == .active)
            else { return nil }
            current.failed(problem, at: now)
            persist(current)
            return problem.l10nKey
        case .unchanged(let etag, let lastModified):
            pending = nil   // the school is back at what was applied: the open question is out of date
            current.succeeded(at: now, etag: etag, lastModified: lastModified, snapshot: nil)
        case .failed(let problem):
            current.failed(problem, at: now)
            persist(current)
            return problem.l10nKey
        case .content(let snapshot, let previous, let etag, let lastModified):
            pending = nil   // a newer answer: an unanswered question must never be applied over it
            let result = Self.result(of: model.apply(.applySchoolSync(previous: previous, current: snapshot, today: model.today)))
            if result == .applied {
                guard await model.flushForSync() else { return CalendarLinkProblem.refused.l10nKey }   // the next refresh repeats it
                guard let latest = connection, latest.scope == scope else { return nil }
                current = latest
            }
            if current.record(result, snapshot: snapshot, etag: etag, lastModified: lastModified, at: now) {
                pending = Pending(snapshot: snapshot, previous: previous, etag: etag, lastModified: lastModified)
            }
            persist(current)
            return current.problem?.l10nKey
        }
        persist(current)
        return nil
    }

    /// Runs `body` alone: first waits for the running operation (each is bounded by the request timeouts), or cancels it when
    /// `cancelling` (Remove must work at once, also offline).
    private func exclusively(cancelling: Bool = false, _ body: @escaping @MainActor () async -> String?) async -> String? {
        while let running = operation {
            if cancelling { running.cancel() }
            _ = await running.value
            if operation == running { operation = nil }
        }
        let task = Task { @MainActor in await body() }
        operation = task
        isRefreshing = true
        let result = await task.value
        if operation == task { operation = nil }
        isRefreshing = operation != nil
        return result
    }

    private func persist(_ updated: CalendarLinkConnection) {
        connection = updated
        try? store.save(updated)   // locked device: the next refresh writes it again
    }

    static func result(of applied: ApplyResult) -> CalendarLinkApply {
        switch applied {
        case .applied: .applied
        case .failed(.schoolSync(.suspiciousAnswer)), .failed(.schoolSync(.noLessons)): .suspicious   // both: confirm to apply
        case .failed(.schoolSync(.timetableDeleted)): .timetableDeleted
        default: .refused
        }
    }

    private enum Outcome: Sendable {
        case unchanged(etag: String?, lastModified: String?)
        case content(SchoolSnapshot, previous: SchoolSnapshot?, etag: String?, lastModified: String?)
        case failed(CalendarLinkProblem)
        /// The request did not arrive (offline, timeout, cancelled, suspended); what it means is decided on the main actor.
        case transport(URLError)
    }

    /// One conditional GET, then the feed as a snapshot with its window, off the main actor.
    @concurrent
    private static func fetch(_ link: URL, connection: CalendarLinkConnection, timeZone: TimeZone, today: LocalDate,
                              languages: [String], database: TabulaDatabase?) async -> Outcome {
        let answer: HTTPSFetch.Answer
        do {
            answer = try await HTTPSFetch.get(link, etag: connection.etag, lastModified: connection.lastModified,
                                              maxBytes: ICSImport.maxBytes)
        } catch {
            return .transport(error)
        }
        switch CalendarLinkPolicy.answer(status: answer.status) {
        case .notModified: return .unchanged(etag: nil, lastModified: nil)
        case .linkGone: return .failed(.linkGone)
        case .failed: return .failed(.download)
        case .content:
            do {
                let calendar = try CalendarLinkFeed.read(answer.data, languages: languages)
                let result = try CalendarLinkFeed.snapshot(calendar, scope: connection.scope, name: connection.name,
                                                           group: connection.group, timeZone: timeZone, today: today,
                                                           previous: connection.previous, database: database)
                // Nothing in it (holidays, an empty window): a success that changes nothing.
                guard !result.isEmpty else { return .unchanged(etag: answer.etag, lastModified: answer.lastModified) }
                return .content(result.snapshot, previous: result.plannerPrevious, etag: answer.etag, lastModified: answer.lastModified)
            } catch {
                return .failed(error == .tooLarge ? .tooLarge : .unreadable)
            }
        }
    }
}

// In the class's own file: the Sendable part of the conformance must be declared here.
extension CalendarLinkSync: PendingSchoolAnswer {
    var hasPending: Bool { pending != nil }
    var pendingTitleKey: String { "calendarLink.suspicious.title" }
}
