// Keeps the EduPage connection up to date (SCHOOL_SYNC §2–§6, the same rules as CALENDAR_LINKS §3 and §7). The decisions are
// TimetableUI's (`EduPageRefresh`, `EduPageConnection`); this class reads the Keychain and the file, runs one operation at a time,
// applies with `applySchoolSync` and writes the state back. Never logs a secret, a school or a class.
// Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous`.
// One operation at a time, as calendar links: connect, refresh, Apply Anyway, Sign Out and Remove run through `exclusively`,
// which waits for the running one (bounded by the request timeouts) or, for Sign Out and Remove, cancels it; a tap is never dropped.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class EduPageSync {
    struct Pending: Sendable {
        let snapshot: SchoolSnapshot
        let selection: EduPageBase.Selection
    }

    /// What the connect sheet hands over after its preview.
    struct Connected: Sendable {
        var school: EduPageSchool
        var selection: EduPageBase.Selection
        var account: EduPageAccount?
        var parts: Set<EduPageFlow.Part>
        var snapshot: SchoolSnapshot
        var session: EduPageSecret?
        var login: (name: String, password: EduPageSecret)?
        var staySignedIn: Bool
    }

    private(set) var connection: EduPageConnection?
    private(set) var isRefreshing = false
    private(set) var pending: Pending?
    /// Set while the connect sheet is up: a much smaller answer is asked once it is gone.
    var holdsQuestion = false

    /// The bytes go through this (the app's URLSession; seed runs: the debug fixtures).
    @ObservationIgnored let wire: any EduPageWire
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: EduPageStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?

    /// The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here.
    static let backupLabel = "edupage"

    init(model: AppModel, store: EduPageStore, wire: any EduPageWire) {
        self.model = model
        self.store = store
        self.wire = wire
    }

    func load() {
        guard !isLoaded else { return }
        switch store.load() {
        case .none:
            store.delete()   // S11: secrets left by an earlier installation of the app
            isLoaded = true
        case .connection(let connection):
            self.connection = connection
            isLoaded = true
        case .unreadable:
            break
        }
    }

    /// The session for a Sign In or Change Class on the connection (`nil` when signed out or locked).
    var session: EduPageSecret? { connection?.account == nil ? nil : store.secret(.session) }

    // MARK: Connect

    /// Add as New / Replace from the preview. Returns the catalog key of what went wrong, or `nil`.
    func connect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        await exclusively { await self.performConnect(result, replacing: replacing) }
    }

    private func performConnect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        load()
        guard model.database != nil else { return "share.preview.error.apply" }
        let scope = EduPageBase.scope(school: result.school, className: result.selection.className)
        let previous = connection?.scope == scope ? connection?.previous : nil
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                           in: model.environment.backupDirectory)) != nil else { return "settings.backup.error.copyFailed" }
        }
        // The user saw the preview's counts: confirmed.
        guard CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: previous, current: result.snapshot, replacing: replacing,
                                                                        confirmed: true, today: model.today))) == .applied else {
            return "share.preview.error.apply"
        }
        guard await model.flushForSync() else { return "edupage.error.save" }
        // A sign-in that just finished brings its name and password: kept only with "Stay signed in" (S10). Change Class and
        // the groups question bring none and leave the saved ones alone.
        var stay = connection?.staySignedIn ?? false
        if result.account == nil {
            store.delete()
            stay = false
        } else {
            if let session = result.session, !store.save(session, as: .session) { return "edupage.error.keychain" }
            if let login = result.login {
                stay = result.staySignedIn
                if stay {
                    store.save(EduPageSecret(login.name), as: .name)
                    store.save(login.password, as: .password)
                } else {
                    store.delete(.name)
                    store.delete(.password)
                }
            }
        }
        var made = EduPageConnection(school: result.school, selection: result.selection, account: result.account, parts: result.parts,
                                     staySignedIn: stay, previous: result.snapshot, at: model.now)
        if let account = result.account { made.signedIn(account, staySignedIn: made.staySignedIn) }
        connection = made
        pending = nil
        isLoaded = true
        guard (try? store.save(made)) != nil else { return "edupage.error.save" }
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
              manual || start.isDue(now: model.now) else { return nil }
        let session = start.account == nil ? nil : store.secret(.session)
        // Locked device in the background: the session cannot be read. Skipped, not a failure.
        if start.account != nil, session == nil, !manual { return nil }
        let outcome: Result<EduPageRefresh.Result, EduPageConnection.Problem>
        do {
            outcome = .success(try await EduPageRefresh.run(start, wire: wire, session: session,
                                                            savedLogin: start.staySignedIn ? store.savedLogin : nil, today: model.today))
        } catch let problem as EduPageConnection.Problem {
            outcome = .failure(problem)
        } catch {
            return nil   // cancelled (background time ran out): not a failure, nothing changes
        }
        guard var current = connection, current.scope == start.scope else { return nil }   // removed or changed meanwhile
        switch outcome {
        case .failure(let problem):
            // The app was not in front (iOS suspends it mid-request): not a failure, as for calendar links.
            if problem == .unreachable, UIApplication.shared.applicationState != .active { return nil }
            if problem == .passwordRefused { store.delete(.password) }   // S5: no second try with it
            current.failed(problem, at: model.now)
        case .success(let result):
            if let fresh = result.newSession { store.save(fresh, as: .session) }
            let applied = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: current.previous, current: result.snapshot,
                                                                                  today: model.today)))
            switch applied {
            case .applied:
                guard await model.flushForSync() else { return EduPageConnection.Problem.refused.l10nKey }   // the next refresh repeats it
                guard let latest = connection, latest.scope == start.scope else { return nil }
                current = latest
                current.succeeded(at: model.now, snapshot: result.snapshot, selection: result.selection)
            case .suspicious:
                current.lastAttempt = model.now
                pending = Pending(snapshot: result.snapshot, selection: result.selection)
            case .timetableDeleted:
                current.failed(.timetableDeleted, at: model.now)
            case .refused:
                current.failed(.refused, at: model.now)
            }
        }
        persist(current)
        return current.problem?.l10nKey
    }

    /// The question about a much smaller answer: the user applies it anyway (after a running operation ends). Returns the
    /// catalog key of what went wrong, or `nil`.
    @discardableResult
    func applyPending() async -> String? {
        await exclusively { await self.performApplyPending() }
    }

    private func performApplyPending() async -> String? {
        guard let pending, connection != nil else { return "share.preview.error.apply" }   // removed meanwhile
        self.pending = nil
        let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: connection?.previous, current: pending.snapshot,
                                                                              confirmed: true, today: model.today)))
        if result == .applied, !(await model.flushForSync()) { return EduPageConnection.Problem.refused.l10nKey }
        guard var current = connection else { return "share.preview.error.apply" }
        switch result {
        case .applied: current.succeeded(at: model.now, snapshot: pending.snapshot, selection: pending.selection)
        case .timetableDeleted: current.failed(.timetableDeleted, at: model.now)
        case .suspicious, .refused: current.failed(.refused, at: model.now)
        }
        persist(current)
        return current.problem?.l10nKey
    }

    func dismissPending() { pending = nil }

    func backgroundRefresh() async {
        await refresh(manual: false)
    }

    /// The switches of "What Is Synced"; the next refresh reads accordingly (a part turned off is not read, which changes
    /// nothing in what is there).
    func setPart(_ part: EduPageFlow.Part, on: Bool) {
        guard var current = connection, part != .timetable else { return }
        if on { current.parts.insert(part) } else { current.parts.remove(part) }
        persist(current)
    }

    // MARK: Leaving

    /// Sign Out, offline and at once (S22): session, name and password go first. `deleteData`: the grades, homework and tests
    /// from EduPage go too (their texts are cleared, SCHOOL_SYNC §5); the timetable stays connected without sign-in.
    func signOut(deleteData: Bool) async -> String? {
        store.delete()   // at once, also while another operation still runs
        return await exclusively(cancelling: true) { await self.performSignOut(deleteData: deleteData) }
    }

    private func performSignOut(deleteData: Bool) async -> String? {
        load()
        store.delete()
        guard var current = connection else { return nil }
        if deleteData, let previous = current.previous {
            let emptied = EduPageConnection.withoutSignedInParts(previous)
            let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: previous, current: emptied, confirmed: true,
                                                                                  today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
            await model.flush()
            current.previous = emptied
        }
        current.signedOut()
        persist(current)
        return nil
    }

    /// Settings › Remove Connection (S22, S23): the secrets and the file go at once; `deleteLessons` first removes everything that
    /// came from EduPage (what the user made stays, and so does the backup made before "Replace"). A refused change shows its error
    /// and forgets nothing.
    func remove(deleteLessons: Bool) async -> String? {
        await exclusively(cancelling: true) { await self.performRemove(deleteLessons: deleteLessons) }
    }

    private func performRemove(deleteLessons: Bool) async -> String? {
        load()
        guard let current = connection else { return nil }
        if deleteLessons, let previous = current.previous {
            let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: previous, current: EduPageConnection.emptied(previous),
                                                                                  confirmed: true, today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
            await model.flush()
        }
        guard connection?.scope == current.scope else { return nil }
        store.delete()
        store.deleteFile()
        connection = nil
        pending = nil
        return nil
    }

    /// Runs `body` alone: first waits for the running operation, or cancels it when `cancelling` (the same as
    /// `CalendarLinkSync.exclusively`; copied, because each keeps its own `isRefreshing`).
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

    private func persist(_ updated: EduPageConnection) {
        connection = updated
        try? store.save(updated)   // locked device: the next refresh writes it again
    }

    #if DEBUG
    /// Debug routes: a ready connection in the in-memory store, with or without a problem.
    func seedForScreenshots(_ connection: EduPageConnection) {
        self.connection = connection
        isLoaded = true
        try? store.save(connection)
    }
    #endif
}

extension EduPageSync: PendingSchoolAnswer {
    var hasPending: Bool { pending != nil }
    var pendingTitleKey: String { "edupage.suspicious.title" }
}
