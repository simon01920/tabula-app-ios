// Keeps the Optivum connection up to date (SCHOOL_SYNC_OPTIVUM §4a; the same rules as Bakaláři and ПС-Розклад: SCHOOL_SYNC §5,
// CALENDAR_LINKS §3). The decisions are TimetableUI's (`OptivumRefresh`, `OptivumConnection`); this class reads and writes the
// file, runs one operation at a time, applies with `applySchoolSync` and writes the state back. Every refresh starts from the
// connection as the file holds it (as ПС-Розклад). The class is looked up by name on every refresh; a class or group question
// pauses automatic refresh and writes nothing until the user answers. Order of writes: the database reaches the disk before the
// connection file names the new snapshot as `previous`. One Optivum connection per device, beside the others, each in its own
// timetable. Never logs a school or a class.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class OptivumSync {
    /// What the connect sheet hands over after its preview.
    struct Connected: Sendable {
        var school: OptivumSchool
        var selection: OptivumTimetable.Selection
        var snapshot: SchoolSnapshot
        var plan: OptivumConnection.Plan
    }

    private(set) var connection: OptivumConnection?
    private(set) var isRefreshing = false
    private(set) var pending = OptivumPendingAnswer()
    /// Set while the connect sheet is up: a much smaller answer is asked once it is gone.
    var holdsQuestion = false

    /// The bytes go through this (the app's URLSession; seed runs: the debug fixture).
    @ObservationIgnored let wire: any OptivumWire
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: OptivumStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?
    /// The last save of the connection file failed: the connection works from memory until a later save succeeds.
    @ObservationIgnored private var unsaved = false

    /// The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here.
    static let backupLabel = "optivum"
    static let genericFailureKey = "share.preview.error.apply"

    init(model: AppModel, store: OptivumStore, wire: any OptivumWire) {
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

    /// The connection as the file holds it now, or the one in memory while its file could not be written (`nil`: none, or the
    /// file cannot be read: plan nothing).
    func storedConnection() -> OptivumConnection? {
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
        guard model.database != nil else { return Self.genericFailureKey }
        let scope = OptivumTimetable.scope(school: result.school, className: result.selection.className)
        let fresh = storedConnection()
        let previous = SchoolSnapshot.previousForConnecting(stored: fresh?.scope == scope ? fresh?.previous : nil,
                                                            current: result.snapshot, database: model.database, today: model.today)
        // Replace: the automatic copy comes first; no copy → nothing is replaced (same rule as the share import). Change Class
        // leaves the old class's timetable as it is (its own scope): an ordinary timetable from now on.
        guard let mutation = DatabaseMutation.connecting(replacing: replacing, writeBackup: { [model] in
            guard let current = model.database else { return false }
            return (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                            in: model.environment.backupDirectory)) != nil
        }, {
            .applySchoolSync(previous: previous, current: result.snapshot, replacing: replacing, confirmed: true, today: model.today)
        }) else { return "settings.backup.error.copyFailed" }
        guard CalendarLinkSync.result(of: model.apply(mutation)) == .applied else { return Self.genericFailureKey }
        guard await model.flushForSync() else { return "optivum.error.flush" }
        let made = OptivumConnection(school: result.school, selection: result.selection, previous: result.snapshot.keepingUnread(from: previous),
                                     plan: result.plan, at: model.now)
        connection = made
        pending.withdraw()
        isLoaded = true
        unsaved = (try? store.save(made)) == nil
        return unsaved ? "optivum.error.save" : nil   // told; it works from memory and every later change tries the save again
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
        guard let start = storedConnection() ?? connection, model.database != nil, !model.isReadOnly,
              manual || start.status.isDue(now: model.now) else { return nil }
        guard manual || UIApplication.shared.isProtectedDataAvailable else { return nil }   // locked: the file cannot be written
        let outcome: Result<OptivumRefresh.Result, OptivumConnection.Problem>
        do {
            outcome = .success(try await OptivumRefresh.run(start, wire: wire))
        } catch let problem as OptivumConnection.Problem {
            outcome = .failure(problem)
        } catch {
            return nil   // cancelled (background time ran out): not a failure, nothing changes
        }
        guard var current = storedConnection() ?? connection, current.scope == start.scope else { return nil }   // removed or changed meanwhile
        switch outcome {
        case .failure(let problem):
            if problem.isQuestion { pending.withdraw() }   // a question: an older unanswered answer must never be applied now
            let asking = current.status.problem?.isQuestion == true && !problem.isQuestion
            guard current.recordFailure(problem, appActive: UIApplication.shared.applicationState == .active, at: model.now) else { return nil }
            if asking {   // the question stays; the failure is told beside it
                persist(current)
                return problem.l10nKey
            }
        case .success(let result):
            pending.withdraw()   // a newer answer: an unanswered question must never be applied over it
            let applied = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: current.previous, current: result.snapshot,
                                                                                  today: model.today)))
            if applied == .applied {
                guard await model.flushForSync() else { return OptivumConnection.Problem.notApplied.l10nKey }   // the next refresh repeats it
                guard let latest = connection, latest.scope == start.scope else { return nil }
                current = latest
            }
            if current.recordRefresh(result, applied: applied, at: model.now) { pending.ask(result) }
        }
        persist(current)
        return current.status.problem?.l10nKey
    }

    /// The question about a much smaller answer: the user applies it anyway (after a running operation ends).
    @discardableResult
    func applyPending() async -> String? {
        let asked = pending.id
        return await exclusively { await self.performApplyPending(asked) }
    }

    /// `asked`: the answer pending when the user tapped. One that came in since was not what they agreed to.
    private func performApplyPending(_ asked: UUID?) async -> String? {
        guard var current = storedConnection() ?? connection else { return Self.genericFailureKey }
        guard let answer = pending.take(asked: asked) else { return nil }
        guard answer.snapshot.scope == current.scope else { return Self.genericFailureKey }
        let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: current.previous, current: answer.snapshot,
                                                                              confirmed: true, today: model.today)))
        if result == .applied, !(await model.flushForSync()) { return OptivumConnection.Problem.notApplied.l10nKey }
        _ = current.recordRefresh(answer, applied: result == .suspicious ? .refused : result, at: model.now)
        persist(current)
        return current.status.problem?.l10nKey
    }

    func dismissPending() { pending.withdraw() }

    func backgroundRefresh() async { await refresh(manual: false) }

    /// The connect sheet's requests run as one operation with refreshes and the rest: never two at once.
    func serialized(_ body: @escaping @MainActor () async -> Void) async {
        _ = await exclusively {
            await body()
            return nil
        }
    }

    // MARK: Leaving

    /// Settings › Remove Connection: `deleteLessons` removes everything that came from the plan (what the user made stays, and so
    /// does the backup made before "Replace"); the file goes last. A refused change keeps the file, so Remove can be tried again.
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

    private func persist(_ updated: OptivumConnection) {
        connection = updated
        unsaved = (try? store.save(updated)) == nil   // locked device: the next refresh writes it again
    }

    #if DEBUG
    /// Debug routes: a ready connection in the in-memory store, with or without a problem.
    func seedForScreenshots(_ connection: OptivumConnection) {
        self.connection = connection
        isLoaded = true
        try? store.save(connection)
    }
    #endif
}

extension OptivumSync: PendingSchoolAnswer {
    var hasPending: Bool { pending.isWaiting }
    var pendingTitleKey: String { "optivum.suspicious.title" }
}
