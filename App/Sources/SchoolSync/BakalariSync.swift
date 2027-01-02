// Keeps the Bakaláři connection up to date (SCHOOL_SYNC_BAKALARI, the same rules as EduPage: SCHOOL_SYNC §5, CALENDAR_LINKS §3).
// The decisions are TimetableUI's (`BakalariRefresh`, `BakalariConnection`); this class reads and writes the file, runs one
// operation at a time, applies with `applySchoolSync` and writes the state back. A public timetable: no sign-in, no secret.
// Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous`.
// One Bakaláři connection per device (as EduPage); it lives beside an EduPage, MAIS or AIS connection, each in its own timetable.
// Never logs a school or a class.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class BakalariSync {
    /// What the connect sheet hands over after its preview.
    struct Connected: Sendable {
        var school: BakalariSchool
        var schoolName: String
        var selection: BakalariTimetable.Selection
        var snapshot: SchoolSnapshot
    }

    private(set) var connection: BakalariConnection?
    private(set) var isRefreshing = false
    private(set) var pending = BakalariPendingAnswer()
    /// Set while the connect sheet is up: a much smaller answer is asked once it is gone.
    var holdsQuestion = false

    /// The bytes go through this (the app's URLSession; seed runs: the debug fixtures).
    @ObservationIgnored let wire: any BakalariWire
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: BakalariStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?

    /// The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here.
    static let backupLabel = "bakalari"

    init(model: AppModel, store: BakalariStore, wire: any BakalariWire) {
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

    // MARK: Connect

    /// Add as New / Replace from the preview. Returns the catalog key of what went wrong, or `nil`.
    func connect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        await exclusively { await self.performConnect(result, replacing: replacing) }
    }

    private func performConnect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }
        guard model.database != nil else { return "share.preview.error.apply" }
        let scope = BakalariTimetable.scope(school: result.school, classID: result.selection.classID)
        let previous = SchoolSnapshot.previousForConnecting(stored: connection?.scope == scope ? connection?.previous : nil,
                                                            current: result.snapshot, database: model.database, today: model.today)
        // Replace: the automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
        // Change Class leaves the old class's timetable as it is (its own scope): an ordinary timetable from now on, which Remove
        // does not reach (as EduPage).
        guard let mutation = BakalariConnection.connectMutation(previous: previous, current: result.snapshot, replacing: replacing,
                                                                today: model.today, writeBackup: { [model] in
            guard let current = model.database else { return false }
            return (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                            in: model.environment.backupDirectory)) != nil
        }) else { return "settings.backup.error.copyFailed" }
        guard CalendarLinkSync.result(of: model.apply(mutation)) == .applied else { return "share.preview.error.apply" }
        guard await model.flushForSync() else { return "bakalari.error.flush" }
        let made = BakalariConnection(school: result.school, schoolName: result.schoolName, selection: result.selection,
                                      previous: result.snapshot.keepingUnread(from: previous), at: model.now)
        connection = made
        pending.withdraw()
        isLoaded = true
        guard (try? store.save(made)) != nil else { return "bakalari.error.save" }
        return nil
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
        let outcome: Result<BakalariRefresh.Result, BakalariConnection.Problem>
        do {
            outcome = .success(try await BakalariRefresh.run(start, wire: wire, today: model.today))
        } catch let problem as BakalariConnection.Problem {
            outcome = .failure(problem)
        } catch let changed as BakalariClassChanged {
            // The class is not what it was: nothing is applied; only the user's answer changes the stored class.
            guard var current = connection, current.scope == start.scope else { return nil }
            pending.withdraw()
            current.askClass(changed.suggestions, at: model.now)
            persist(current)
            return current.status.problem?.l10nKey
        } catch {
            return nil   // cancelled (background time ran out): not a failure, nothing changes
        }
        guard var current = connection, current.scope == start.scope else { return nil }   // removed or changed meanwhile
        switch outcome {
        case .failure(let problem):
            let asking = current.status.problem == .classChanged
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
                guard await model.flushForSync() else { return BakalariConnection.Problem.refused.l10nKey }   // the next refresh repeats it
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
        guard connection != nil else { return "share.preview.error.apply" }
        guard let answer = pending.take(asked: asked) else { return nil }
        let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: connection?.previous, current: answer.snapshot,
                                                                              confirmed: true, today: model.today)))
        if result == .applied, !(await model.flushForSync()) { return BakalariConnection.Problem.refused.l10nKey }
        guard var current = connection else { return "share.preview.error.apply" }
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

    /// Settings › Remove Connection: `deleteLessons` removes everything that came from Bakaláři (what the user made stays, and so
    /// does the backup made before "Replace"); the file goes last. A refused change keeps the file, so Remove can be tried again.
    func remove(deleteLessons: Bool) async -> String? {
        await exclusively(cancelling: true) { await self.performRemove(deleteLessons: deleteLessons) }
    }

    private func performRemove(deleteLessons: Bool) async -> String? {
        load()
        guard let current = connection else { return nil }
        if deleteLessons, let previous = current.previous {
            let result = CalendarLinkSync.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
            guard await model.flushForSync() else { return "school.delete.error.save" }
        }
        guard connection?.scope == current.scope else { return nil }
        store.deleteFile()
        connection = nil
        pending.withdraw()
        return nil
    }

    /// Runs `body` alone: first waits for the running operation, or cancels it when `cancelling` (as `EduPageSync.exclusively`).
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

    private func persist(_ updated: BakalariConnection) {
        connection = updated
        try? store.save(updated)   // locked device: the next refresh writes it again
    }

    #if DEBUG
    /// Debug routes: a ready connection in the in-memory store, with or without a problem.
    func seedForScreenshots(_ connection: BakalariConnection) {
        self.connection = connection
        isLoaded = true
        try? store.save(connection)
    }
    #endif
}

extension BakalariSync: PendingSchoolAnswer {
    var hasPending: Bool { pending.isWaiting }
    var pendingTitleKey: String { "bakalari.suspicious.title" }
}
