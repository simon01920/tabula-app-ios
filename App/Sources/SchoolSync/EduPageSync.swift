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
        let id = UUID()
        let result: EduPageRefresh.Result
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
        /// The user signed in in this sheet (`EduPageConnecting.hasSignedIn`).
        var signedInNow: Bool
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
        let loaded = store.load()
        let file: EduPageConnection.FileAtLaunch
        switch loaded {
        case .none: file = .missing
        case .connection: file = .present
        case .unreadable: file = .unreadable
        }
        if file.deletesSecrets { store.delete() }   // S11: secrets left by an earlier installation of the app
        if case .connection(let connection) = loaded { self.connection = connection }
        if file != .unreadable { isLoaded = true }
    }

    /// The session for a Sign In or Change Class on the connection (`nil` when signed out or locked).
    var session: EduPageSecret? { connection?.account == nil ? nil : store.secret(.session) }

    // MARK: Connect

    /// Add as New / Replace from the preview. Returns the catalog key of what went wrong, or `nil`.
    func connect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        await exclusively { await self.performConnect(result, replacing: replacing) }
    }

    /// Cancel in the sheet counts until the change is applied; after that it is finished (the database and the file belong together).
    private func performConnect(_ result: Connected, replacing: Timetable.ID?) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }
        guard model.database != nil else { return "share.preview.error.apply" }
        let scope = EduPageBase.scope(school: result.school, className: result.selection.className)
        // After Delete the timetable is still there with nothing of the school in it: everything comes back (not "the user's wish").
        let previous = SchoolSnapshot.previousForConnecting(stored: connection?.scope == scope ? connection?.previous : nil,
                                                            current: result.snapshot, database: model.database, today: model.today)
        // Change Class: the old class's grades, homework and tests go in the same change (M2), else they come twice.
        let retiring = connection?.scope == scope ? nil : connection?.previous
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                           in: model.environment.backupDirectory)) != nil else { return "settings.backup.error.copyFailed" }
        }
        // The user saw the preview's counts: confirmed.
        let mutation: DatabaseMutation = retiring.map {
            .applySchoolSync(previous: previous, current: result.snapshot, retiring: $0, replacing: replacing, confirmed: true, today: model.today)
        } ?? .applySchoolSync(previous: previous, current: result.snapshot, replacing: replacing, confirmed: true, today: model.today)
        guard CalendarLinkSync.result(of: model.apply(mutation)) == .applied else {
            return "share.preview.error.apply"
        }
        guard await model.flushForSync() else { return "edupage.error.flush" }
        // A sign-in in this sheet brings its name and password: kept only with "Stay signed in" (S10); without it an older saved
        // password goes. Change Class and the groups question bring none and leave the saved ones (and the stop of the automatic
        // sign-in) alone. The decisions: `EduPageConnection.connected`.
        let decided = EduPageConnection.connected(before: connection, school: result.school, selection: result.selection,
                                                  account: result.account, parts: result.parts, snapshot: result.snapshot,
                                                  previous: previous, signedInNow: result.signedInNow, hasLogin: result.login != nil,
                                                  staySignedIn: result.staySignedIn, at: model.now)
        var made = decided.connection
        if decided.kept != .deleteAll, let session = result.session, !store.save(session, as: .session) { return "edupage.error.keychain" }
        switch decided.kept {
        case .deleteAll:
            store.delete()
        case .keepSession:
            break
        case .saveLogin:
            if let login = result.login, store.save(EduPageSecret(login.name), as: .name), store.save(login.password, as: .password) { break }
            store.delete(.name)
            store.delete(.password)
            made.staySignedIn = false
        case .deleteLogin:
            store.delete(.name)
            store.delete(.password)
        }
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
        // Locked device: the file and the session cannot be read. An automatic refresh waits (M5).
        guard manual || UIApplication.shared.isProtectedDataAvailable else { return nil }
        let session = start.account == nil ? nil : store.secret(.session)
        // Locked: the session cannot be read, which is not a missing one. Unlocked and still none (the item is gone): the
        // refresh takes the way of an ended session (the published timetable goes on, "sign in for grades").
        if start.account != nil, session == nil, !UIApplication.shared.isProtectedDataAvailable { return nil }
        let savedLogin = start.staySignedIn ? store.savedLogin : nil
        if EduPageRefresh.maySignIn(start, hasSavedLogin: savedLogin != nil) {
            // S5: the attempt is on the disk before the password may go, so a process killed after the login waits 6 hours.
            var marked = start
            marked.lastAttempt = model.now
            persist(marked)
        }
        let outcome: Result<EduPageRefresh.Result, EduPageConnection.Problem>
        do {
            outcome = .success(try await EduPageRefresh.run(start, wire: wire, session: session, savedLogin: savedLogin, today: model.today))
        } catch let problem as EduPageConnection.Problem {
            outcome = .failure(problem)
        } catch let failed as EduPageRefresh.FailedAfterSignIn {
            // S5: whatever followed the automatic sign-in is recorded, also in the background: a fresh session is kept, a
            // refused password goes, and without a kept session no further sign-in comes by itself.
            let stops = afterSignIn(newSession: failed.newSession, passwordRefused: failed.passwordRefused) || failed.stopAutoSignIn
            guard var current = connection, current.scope == start.scope else { return nil }
            current.recordFailedAfterSignIn(failed.problem, stopsAutoSignIn: stops, at: model.now)
            persist(current)
            return current.problem?.l10nKey
        } catch {
            return nil   // cancelled (background time ran out): not a failure, nothing changes
        }
        guard var current = connection, current.scope == start.scope else { return nil }   // removed or changed meanwhile
        switch outcome {
        case .failure(let problem):
            if problem == .passwordRefused { store.delete(.password) }   // S5: no second try with it
            guard current.recordFailure(problem, appActive: UIApplication.shared.applicationState == .active, at: model.now) else {
                return nil
            }
        case .success(let result):
            pending = nil   // a newer answer: an unanswered question must never be applied over it
            let sessionKept = !afterSignIn(newSession: result.newSession, passwordRefused: false)
            if result.passwordRefused { store.delete(.password) }
            if result.passwordRefused || result.stopAutoSignIn || !sessionKept {
                current.autoSignInBlocked = true   // recorded before the apply, which may still fail
                persist(current)
            }
            let applied = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: current.previous, current: result.snapshot,
                                                                                  today: model.today)))
            if applied == .applied {
                guard await model.flushForSync() else { return EduPageConnection.Problem.refused.l10nKey }   // the next refresh repeats it
                guard let latest = connection, latest.scope == start.scope else { return nil }
                current = latest
            }
            if current.recordRefresh(result, applied: applied, sessionKept: sessionKept, at: model.now) { pending = Pending(result: result) }
        }
        persist(current)
        return current.problem?.l10nKey
    }

    /// What the automatic sign-in left: the new session into the Keychain, a refused password out of it. `true` when no further
    /// one may follow by itself (refused, or the session could not be kept, so the next refresh would sign in again).
    private func afterSignIn(newSession: EduPageSecret?, passwordRefused: Bool) -> Bool {
        if passwordRefused { store.delete(.password) }
        return passwordRefused || (newSession.map { !store.save($0, as: .session) } ?? false)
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
        let result = CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: connection?.previous, current: pending.result.snapshot,
                                                                              confirmed: true, today: model.today)))
        if result == .applied, !(await model.flushForSync()) { return EduPageConnection.Problem.refused.l10nKey }
        guard var current = connection else { return "share.preview.error.apply" }
        _ = current.recordRefresh(pending.result, applied: result == .suspicious ? .refused : result, at: model.now)
        persist(current)
        return current.problem?.l10nKey
    }

    func dismissPending() { pending = nil }

    func backgroundRefresh() async {
        await refresh(manual: false)
    }

    /// The switches of "What Is Synced"; the next refresh reads accordingly (a part turned off is not read, which changes
    /// nothing in what is there).
    /// Settings' "Stay Signed In" turned off (L2): the saved name and password go at once; the session stays until it ends.
    func stopStayingSignedIn() {
        store.delete(.name)
        store.delete(.password)
        guard var current = connection else { return }
        current.staySignedIn = false
        persist(current)
    }

    /// The connect sheet's requests run as one operation with refreshes and the rest (L7): never two at once.
    func serialized(_ body: @escaping @MainActor () async -> Void) async {
        _ = await exclusively {
            await body()
            return nil
        }
    }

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
            // Not on the disk (full storage): the connection stays, so Delete can be tried again.
            guard await model.flushForSync() else { return "school.delete.error.save" }
            current.previous = emptied
        }
        current.signedOut()
        persist(current)
        return nil
    }

    /// Settings › Remove Connection (S22, S23): the secrets go at once, offline too, also while another operation still runs;
    /// `deleteLessons` then removes everything that came from EduPage (what the user made stays, and so does the backup made before
    /// "Replace"), and the file goes last. A refused change shows its error and keeps the file, so Remove can be tried again.
    func remove(deleteLessons: Bool) async -> String? {
        store.delete()   // at once, as Sign Out
        return await exclusively(cancelling: true) { await self.performRemove(deleteLessons: deleteLessons) }
    }

    private func performRemove(deleteLessons: Bool) async -> String? {
        load()
        guard let current = connection else { return nil }
        if deleteLessons, let previous = current.previous {
            let result = CalendarLinkSync.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
            guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
            // Not on the disk (full storage): the connection stays, so Delete can be tried again.
            guard await model.flushForSync() else { return "school.delete.error.save" }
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
        // The caller going away (Back in the connect sheet) cancels the operation it started.
        let result = await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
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
