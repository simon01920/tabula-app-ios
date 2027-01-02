// Keeps the ПС-Розклад connection up to date (SCHOOL_SYNC_ROZKLAD §4, §4a; the same rules as Bakaláři: SCHOOL_SYNC §5,
// CALENDAR_LINKS §3). The decisions are TimetableUI's (`RozkladRefresh`, `RozkladConnection`); this class reads and writes the
// file, runs one operation at a time, applies with `applyRozklad` (which plans through the core's one entry point) and writes
// the state back. **Every plan gets the stored snapshot loaded from the file right before** (never a copy kept in memory).
// Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous`.
// One ПС-Розклад connection per device (as Bakaláři); it lives beside the other connections, each in its own timetable.
// Never logs a university or a group.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class RozkladSync {
    /// What the connect sheet hands over after its preview.
    struct Connected: Sendable {
        var university: RozkladUniversity
        var selection: RozkladTimetable.Selection
        var fetched: RozkladRefresh.Fetched
    }

    private(set) var connection: RozkladConnection?
    private(set) var isRefreshing = false
    private(set) var pending = RozkladPendingAnswer()
    /// Set while the connect sheet is up: a much smaller answer is asked once it is gone.
    var holdsQuestion = false

    /// The bytes go through this (the app's URLSession; seed runs: the debug fixture).
    @ObservationIgnored let wire: any RozkladWire
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: RozkladStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?

    /// The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here.
    static let backupLabel = "psrozklad"
    /// What the user sees for a programming error (nothing was written).
    static let genericFailureKey = "share.preview.error.apply"

    init(model: AppModel, store: RozkladStore, wire: any RozkladWire) {
        self.model = model
        self.store = store
        self.wire = wire
    }

    func load() {
        guard !isLoaded else { return }
        switch store.load() {
        case .none: isLoaded = true
        case .connection(let connection):
            self.connection = connection
            isLoaded = true
        case .unreadable: break   // locked device: try again later
        }
    }

    /// The last save of the connection file failed: the connection works from memory until a later save succeeds (as Bakaláři).
    @ObservationIgnored private var unsaved = false

    /// The connection as the file holds it now, or the one in memory while its file could not be written (`nil`: none, or the
    /// file cannot be read: plan nothing). Every plan and the connect preview start from this (§4a).
    func storedConnection() -> RozkladConnection? {
        switch store.load() {
        case .connection(let connection): connection
        case .none: unsaved ? connection : nil
        case .unreadable: nil
        }
    }

    // MARK: Connect

    /// Add as New / Replace from the preview. Returns the catalog key of what went wrong, or `nil`.
    func connect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        await exclusively { await self.performConnect(result, replacing: replacing) }
    }

    private func performConnect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }
        guard let database = model.database else { return Self.genericFailureKey }
        let now = model.now
        let fresh = storedConnection()
        let previous = RozkladConnecting.stored(forConnecting: result.fetched, selection: result.selection, connection: fresh,
                                                database: database, now: now)
        // The snapshot to keep; the mutation plans the same again against the database it is applied to.
        let sync: RozkladTimetable.Sync
        do {
            sync = try RozkladTimetable.plan(stored: previous, answer: result.fetched.lessons, request: result.fetched.request,
                                             selection: result.selection, now: now, database: database,
                                             timetableID: SchoolSyncPlanner.timetableID(source: RozkladConnection.source,
                                                                                        scope: RozkladConnection.scope(result.university, groupID: result.selection.groupID)),
                                             confirmed: true)
        } catch let error as RozkladError {
            return error.l10nKey
        } catch is RozkladTimetable.Misuse {
            assertionFailure("ПС-Розклад: the request does not match the selection")
            return Self.genericFailureKey
        } catch {
            return Self.genericFailureKey
        }
        // Replace: the automatic copy comes first; no copy → nothing is replaced (same rule as Bakaláři).
        guard let mutation = DatabaseMutation.connecting(replacing: replacing, writeBackup: { [model] in
            guard let current = model.database else { return false }
            return (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                            in: model.environment.backupDirectory)) != nil
        }, {
            .applyRozklad(result.fetched, stored: previous, selection: result.selection, now: now, replacing: replacing, confirmed: true)
        }) else { return "settings.backup.error.copyFailed" }
        guard CalendarLinkSync.result(of: model.apply(mutation)) == .applied else { return Self.genericFailureKey }
        guard await model.flushForSync() else { return "rozklad.error.flush" }
        var made = RozkladConnection(university: result.university, selection: result.selection, previous: sync.snapshot, at: now)
        made.noLessonsInPeriod = sync.noLessonsInPeriod
        connection = made
        pending.withdraw()
        isLoaded = true
        unsaved = (try? store.save(made)) == nil
        return unsaved ? "rozklad.error.save" : nil   // told; it works from memory and every later change tries the save again
    }

    // MARK: Refresh

    /// App opened, background task (`manual == false`: only when due); pull or Refresh Now (`true`). Returns the catalog key
    /// of a problem, or `nil`.
    @discardableResult
    func refresh(manual: Bool) async -> String? {
        if !manual, operation != nil { return nil }   // an automatic refresh never queues behind another operation
        return await exclusively { await self.performRefresh(manual: manual) }
    }

    private func performRefresh(manual: Bool) async -> String? {
        load()
        guard let start = connection, model.database != nil, !model.isReadOnly,
              manual || start.status.isDue(now: model.now) else { return nil }
        guard manual || UIApplication.shared.isProtectedDataAvailable else { return nil }   // locked: the file cannot be written
        let outcome: Result<RozkladRefresh.Fetched, RozkladConnection.Problem>
        do {
            outcome = .success(try await RozkladRefresh.fetch(start.university, groupID: start.selection.groupID, wire: wire, now: model.now))
        } catch let problem as RozkladConnection.Problem {
            outcome = .failure(problem)
        } catch {
            return nil   // cancelled (background time ran out): not a failure, nothing changes
        }
        guard var current = storedConnection(), current.scope == start.scope else { return nil }   // removed, changed or unreadable meanwhile
        switch outcome {
        case .failure(let problem):
            let asking = current.status.problem == .groupRenamed
            guard current.recordFailure(problem, appActive: UIApplication.shared.applicationState == .active, at: model.now) else { return nil }
            if asking {   // the question stays; the failure is told beside it
                persist(current)
                return problem.l10nKey
            }
        case .success(let fetched):
            pending.withdraw()   // a newer answer: an unanswered question must never be applied over it
            if case .stop(let key) = await settle(fetched, into: &current, confirmed: false) { return key }
        }
        persist(current)
        return current.status.problem?.l10nKey
    }

    /// `record`: the caller saves `current`; `stop`: nothing may be saved (a programming error, a database that did not reach
    /// the disk, or a connection removed meanwhile, whose file must never be written again), with the key to tell, if any.
    private enum Settled { case record, stop(String?) }

    /// What `fetched` means for `current` (just loaded from the file), applied and recorded into `current`.
    private func settle(_ fetched: RozkladRefresh.Fetched, into current: inout RozkladConnection, confirmed: Bool) async -> Settled {
        guard let database = model.database else { return .stop(Self.genericFailureKey) }
        let now = model.now
        switch RozkladRefresh.decide(fetched, connection: current, database: database, now: now, confirmed: confirmed) {
        case .apply(let sync):
            let applied = CalendarLinkSync.result(of: model.apply(.applyRozklad(fetched, stored: current.previous, selection: current.selection,
                                                                                now: now, confirmed: confirmed)))
            if applied == .applied {
                guard await model.flushForSync() else { return .stop(RozkladConnection.Problem.refused.l10nKey) }   // the next refresh repeats it
                guard connection?.scope == current.scope else { return .stop(nil) }   // removed meanwhile: never written again
            }
            if current.recordRefresh(sync, applied: applied == .suspicious && confirmed ? .refused : applied, at: now), !confirmed {
                pending.ask(fetched)
            }
        case .holidays:
            current.recordHolidays(at: now)
        case .ask:
            current.status.asked(at: now)
            if !confirmed { pending.ask(fetched) }
        case .renamed(let name):
            current.askRename(name, at: now)
        case .failed(let problem):
            current.recordFailure(problem, appActive: true, at: now)
        case .misuse:
            assertionFailure("ПС-Розклад: the request does not match the stored connection")
            return .stop(Self.genericFailureKey)   // nothing written, nothing recorded
        }
        return .record
    }

    /// The question about a much smaller answer: the user applies it anyway (after a running operation ends).
    @discardableResult
    func applyPending() async -> String? {
        let asked = pending.id
        return await exclusively { await self.performApplyPending(asked) }
    }

    /// `asked`: the answer pending when the user tapped. One that came in since was not what they agreed to.
    private func performApplyPending(_ asked: UUID?) async -> String? {
        guard let answer = pending.take(asked: asked) else { return nil }
        guard var current = storedConnection(), answer.request.university == current.university, answer.request.groupID == current.selection.groupID else {
            return Self.genericFailureKey
        }
        if case .stop(let key) = await settle(answer, into: &current, confirmed: true) { return key }
        persist(current)
        return current.status.problem?.l10nKey
    }

    func dismissPending() { pending.withdraw() }

    func backgroundRefresh() async { await refresh(manual: false) }

    /// "Use the New Name": the same group under the server's new name, then a refresh that reads it.
    func acceptRename() async -> String? {
        let refused = await exclusively {
            guard var current = self.storedConnection(), current.acceptRename() else { return Self.genericFailureKey }
            self.persist(current)
            return nil
        }
        if let refused { return refused }
        return await refresh(manual: true)
    }

    /// The connect sheet's requests run as one operation with refreshes and the rest: never two at once.
    func serialized(_ body: @escaping @MainActor () async -> Void) async {
        _ = await exclusively {
            await body()
            return nil
        }
    }

    // MARK: Leaving

    /// Settings › Remove Connection: `deleteLessons` removes everything that came from ПС-Розклад (what the user made stays, and
    /// so does the backup made before "Replace"); the file goes last. A refused change keeps the file, so Remove can be tried again.
    func remove(deleteLessons: Bool) async -> String? {
        await exclusively(cancelling: true) { await self.performRemove(deleteLessons: deleteLessons) }
    }

    private func performRemove(deleteLessons: Bool) async -> String? {
        load()
        guard let current = storedConnection() ?? connection else { return nil }
        if deleteLessons, let previous = current.previous {
            let result = CalendarLinkSync.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return Self.genericFailureKey }
            guard await model.flushForSync() else { return "school.delete.error.save" }
        }
        guard connection?.scope == current.scope else { return nil }
        store.deleteFile()
        unsaved = false
        connection = nil
        pending.withdraw()
        return nil
    }

    /// Runs `body` alone: first waits for the running operation, or cancels it when `cancelling` (as `BakalariSync.exclusively`).
    private func exclusively(cancelling: Bool = false, _ body: @escaping @MainActor () async -> String?) async -> String? {
        while let running = operation {
            if cancelling { running.cancel() }
            _ = await running.value
            if operation == running { operation = nil }
        }
        let task = Task { @MainActor in await body() }
        operation = task
        isRefreshing = true
        let result = await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
        if operation == task { operation = nil }
        isRefreshing = operation != nil
        return result
    }

    private func persist(_ updated: RozkladConnection) {
        connection = updated
        unsaved = (try? store.save(updated)) == nil   // locked device: the next refresh writes it again
    }

    #if DEBUG
    /// Debug routes: a ready connection in the in-memory store, with or without a problem.
    func seedForScreenshots(_ connection: RozkladConnection) {
        self.connection = connection
        isLoaded = true
        try? store.save(connection)
    }
    #endif
}

extension RozkladSync: PendingSchoolAnswer {
    var hasPending: Bool { pending.isWaiting }
    var pendingTitleKey: String { "rozklad.suspicious.title" }
}
