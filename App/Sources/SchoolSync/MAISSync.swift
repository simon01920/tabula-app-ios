// Keeps the MAIS connection up to date (SCHOOL_SYNC_MAIS, the rules of SCHOOL_SYNC §2/§5 and CALENDAR_LINKS §3). The decisions are
// TimetableUI's (`MAISRefresh`, `MAISConnection`); this class reads the Keychain and the file, runs one operation at a time,
// applies with `applySchoolSync` and writes the state back. Never logs a secret, a name or a page.
// Two independent parts: A, the public timetable (its own timetable, one per term); B, grades and exam dates after sign-in, into
// a timetable of the student's (`into:`, chosen once). MAIS has no stored password: an ended session means "sign in again"; A goes on.
// Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous`.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class MAISSync {
    /// What the timetable sheet hands over after its preview.
    struct TimetableConnected: Sendable {
        var university: MAISUniversity
        var choice: MAISChoice
        var labels: [String]
        var name: String
        var snapshot: SchoolSnapshot
        var plannerPrevious: SchoolSnapshot?
    }

    /// What the sign-in sheet hands over after its preview (the snapshot already filtered by switches and skipped subjects).
    struct StudentConnected: Sendable {
        var university: MAISUniversity
        var owner: String
        var parts: Set<MAISConnection.Part>
        var staySignedIn: Bool
        var into: Timetable.ID
        var matches: [String: Subject.ID]
        var skipped: Set<String>
        /// The subjects the student picked by hand on the subjects page (the planner's `corrected`).
        var corrected: Set<String> = []
        var snapshot: SchoolSnapshot
        var session: EduPageSecret
    }

    /// A much smaller answer waiting for Apply Anyway. `id`: a newer answer of the same part withdraws it (as EduPageSync).
    struct Pending: Sendable {
        enum Answer: Sendable {
            case timetable(snapshot: SchoolSnapshot, previous: SchoolSnapshot?)
            case student(snapshot: SchoolSnapshot)
        }
        let id = UUID()
        let answer: Answer

        var isStudent: Bool { if case .student = answer { true } else { false } }
    }

    private(set) var connection = MAISConnection()
    private(set) var isRefreshing = false
    private(set) var pending: Pending?
    /// Notices of the last grades refresh (memory only): rows left out, grades waiting for the next refresh.
    private(set) var studentNotices: [LocalizedText] = []
    /// After `connectedElsewhere` or a deleted target: the live timetable that holds the grades ("Keep Syncing There").
    private(set) var elsewhere: Timetable.ID?
    var holdsQuestion = false

    @ObservationIgnored let wire: any EduPageWire
    @ObservationIgnored let pause: Duration
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: MAISStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?
    /// The session without "Stay signed in" (S10): memory only, gone when the app ends.
    @ObservationIgnored private var memorySession: EduPageSecret?

    static let backupLabel = "mais"

    init(model: AppModel, store: MAISStore, wire: any EduPageWire, pause: Duration = .milliseconds(250)) {
        self.model = model
        self.store = store
        self.wire = wire
        self.pause = pause
    }

    func load() {
        guard !isLoaded else { return }
        switch store.load() {
        case .none:
            store.deleteSession()   // S11: a session left by an earlier installation
            isLoaded = true
        case .connection(let loaded):
            connection = loaded
            isLoaded = true
        case .unreadable:
            break
        }
    }

    /// The session of B: the Keychain's with "Stay signed in", else memory's.
    private var session: EduPageSecret? {
        guard let student = connection.student else { return nil }
        return student.staySignedIn ? store.session() : memorySession
    }

    /// Keeps the session where "Stay signed in" says (S9, S10). `false` when the Keychain refused.
    private func keep(_ session: EduPageSecret?, stay: Bool) -> Bool {
        memorySession = stay ? nil : session
        guard stay, let session else {
            store.deleteSession()
            return true
        }
        return store.saveSession(session)
    }

    private func forgetSession() {
        memorySession = nil
        store.deleteSession()
    }

    // MARK: Connect

    /// Add as New / Replace from the timetable preview. Returns the catalog key of what went wrong, or `nil`.
    func connectTimetable(_ result: TimetableConnected, replacing: Timetable.ID?) async -> String? {
        await exclusively { await self.performConnectTimetable(result, replacing: replacing) }
    }

    private func performConnectTimetable(_ result: TimetableConnected, replacing: Timetable.ID?) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }
        guard model.database != nil else { return "share.preview.error.apply" }
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: Self.backupLabel,
                                           in: model.environment.backupDirectory)) != nil else { return "settings.backup.error.copyFailed" }
        }
        // After Delete the timetable is still there with nothing of the school in it: everything comes back (not "the user's wish").
        let known = SchoolSnapshot.previousForConnecting(known: result.plannerPrevious, current: result.snapshot, database: model.database,
                                                         today: model.today)
        guard applyTimetable(previous: known, current: result.snapshot, replacing: replacing, confirmed: true) == .applied
        else { return MAISProblem.refused.l10nKey }
        guard await model.flushForSync() else { return "mais.error.save" }
        var updated = connection
        updated.timetable = MAISConnection.TimetablePart(university: result.university, choice: result.choice, labels: result.labels,
                                                         name: result.name,
                                                         previous: result.snapshot.keepingUnread(from: result.plannerPrevious), at: model.now)
        guard persist(updated) else { return "mais.error.save" }
        // The grades' timetable was replaced: a refresh finds where they are now, for Keep Syncing There.
        if let replacing, connection.student?.into == replacing { _ = await performStudentRefresh(manual: true) }
        return nil
    }

    /// Done in the sign-in sheet: the grades and exam dates into the chosen timetable. Returns the catalog key of what went
    /// wrong, or `nil`.
    func connectStudent(_ result: StudentConnected) async -> String? {
        await exclusively { await self.performConnectStudent(result) }
    }

    private func performConnectStudent(_ result: StudentConnected) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }   // Cancel before applying: nothing is stored or applied
        guard model.database != nil else { return MAISProblem.refused.l10nKey }
        let (raw, plan) = applyIntoOwn(previous: nil, current: result.snapshot, into: result.into, matches: result.matches,
                                       corrected: result.corrected, connecting: true, confirmed: true)
        guard CalendarLinkSync.result(of: raw) == .applied else { return Self.problem(raw).l10nKey }
        guard await model.flushForSync() else { return "mais.error.save" }
        // The session only now (L4): the owner was confirmed and the data is in. A refusing Keychain keeps it in memory.
        let stored = keep(result.session, stay: result.staySignedIn)
        if !stored { _ = keep(result.session, stay: false) }
        var part = MAISConnection.StudentPart(university: result.university, owner: result.owner, parts: result.parts,
                                              staySignedIn: result.staySignedIn && stored, into: result.into,
                                              matches: plan?.subjectMatches ?? result.matches, skipped: result.skipped,
                                              previous: result.snapshot.keepingUnread(from: nil), at: model.now)
        part.unmatched = plan?.unmatchedSubjects ?? []
        var updated = connection
        updated.student = part
        guard persist(updated) else { return "mais.error.save" }
        return stored ? nil : "mais.error.keychain"
    }

    /// Sign In on the connected part after the session ended: a refresh of the grades part only, with the new session. It is
    /// stored only when every page was the connected student's and the data went in (S15, L4); else the problem is returned.
    func signedInAgain(session: EduPageSecret) async -> String? {
        await exclusively { [self] () -> String? in
            guard !Task.isCancelled, connection.student != nil else { return nil }
            return await performStudentRefresh(manual: true, signingIn: session)
        }
    }

    // MARK: Refresh

    /// App opened, background task (`manual == false`: only what is due); pull or Refresh Now (`true`). Both parts, one after the
    /// other. Returns the catalog key of a problem, or `nil`.
    @discardableResult
    func refresh(manual: Bool) async -> String? {
        if !manual, operation != nil { return nil }
        let timetable = await exclusively { await self.performTimetableRefresh(manual: manual) }
        let student = await exclusively { await self.performStudentRefresh(manual: manual) }
        return timetable ?? student
    }

    func backgroundRefresh() async { await refresh(manual: false) }

    private func performTimetableRefresh(manual: Bool) async -> String? {
        load()
        guard let start = connection.timetable, model.database != nil, !model.isReadOnly,
              manual || start.status.isDue(now: model.now) else { return nil }
        guard manual || UIApplication.shared.isProtectedDataAvailable else { return nil }
        let outcome: Result<ICSSchoolCalendarResult, MAISProblem>
        do {
            outcome = .success(try await MAISRefresh.timetable(start, wire: wire, today: model.today, database: model.database, pause: pause))
        } catch let problem as MAISProblem {
            outcome = .failure(problem)
        } catch {
            return nil   // cancelled: nothing changes
        }
        guard var part = connection.timetable, part.scope == start.scope else { return nil }   // removed or changed meanwhile
        switch outcome {
        case .failure(let problem):
            guard part.status.failed(problem, appActive: UIApplication.shared.applicationState == .active, at: model.now) else { return nil }
        case .success(let result):
            if pending?.isStudent == false { pending = nil }   // a newer answer: the unanswered question is never applied over it
            let applied = applyTimetable(previous: result.plannerPrevious, current: result.snapshot, confirmed: false)
            switch applied {
            case .applied:
                guard await model.flushForSync() else { return MAISProblem.refused.l10nKey }   // the next refresh repeats it
                guard let latest = connection.timetable, latest.scope == start.scope else { return nil }
                part = latest
                part.previous = result.snapshot.keepingUnread(from: result.plannerPrevious)
                part.status.succeeded(at: model.now)
            case .suspicious:
                part.status.lastAttempt = model.now
                pending = Pending(answer: .timetable(snapshot: result.snapshot, previous: result.plannerPrevious))
            case .timetableDeleted: part.status.failed(.timetableDeleted, at: model.now)
            case .refused: part.status.failed(.refused, at: model.now)
            }
        }
        var updated = connection
        updated.timetable = part
        persist(updated)
        return part.status.problem?.l10nKey
    }

    /// `signingIn`: a session from a new sign-in, not stored yet.
    private func performStudentRefresh(manual: Bool, signingIn: EduPageSecret? = nil) async -> String? {
        load()
        guard let start = connection.student, model.database != nil, !model.isReadOnly,
              manual || start.status.isDue(now: model.now) else { return nil }
        // Locked: the Keychain cannot be read, which is not an ended session.
        guard signingIn != nil || UIApplication.shared.isProtectedDataAvailable || !start.staySignedIn else { return nil }
        let session = signingIn ?? self.session
        let outcome: Result<MAISRefresh.StudentResult, MAISProblem>
        do {
            // Both switches off: nothing is asked, no session goes anywhere (L6).
            guard let read = try await MAISRefresh.student(start, wire: wire, session: session, today: model.today, pause: pause) else {
                return nil
            }
            outcome = .success(read)
        } catch let problem as MAISProblem {
            outcome = .failure(problem)
        } catch {
            return nil
        }
        guard !Task.isCancelled else { return nil }   // cancelled meanwhile: nothing is stored or applied
        guard var part = connection.student, part.scope == start.scope else { return nil }
        switch outcome {
        case .failure(let problem):
            // Never tried again by itself (S5); another person's session is dropped at once (S15).
            if problem == .sessionExpired || problem == .notYourData { forgetSession() }
            guard part.status.failed(problem, appActive: UIApplication.shared.applicationState == .active, at: model.now) else { return nil }
        case .success(let result):
            if pending?.isStudent == true { pending = nil }   // a newer answer: the unanswered question is never applied over it
            // Every page was the student's: the session is kept whatever the database does with the answer (a deleted target,
            // another timetable, a refused write), so Keep Syncing There needs no second sign-in.
            keepRenewed(result.session ?? session, was: self.session, stay: part.staySignedIn)
            studentNotices = result.texts
            let (raw, plan) = applyIntoOwn(previous: part.previous, current: result.snapshot, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: false)
            let applied = CalendarLinkSync.result(of: raw)
            switch applied {
            case .applied:
                guard await model.flushForSync() else { return MAISProblem.refused.l10nKey }
                guard let latest = connection.student, latest.scope == start.scope else { return nil }
                part = latest
                part.previous = result.snapshot.keepingUnread(from: part.previous)
                part.applied(plan)
                part.status.succeeded(at: model.now)
            case .suspicious:
                part.status.lastAttempt = model.now
                pending = Pending(answer: .student(snapshot: result.snapshot))
            case .timetableDeleted: part.status.failed(.timetableDeleted, at: model.now)
            case .refused: part.status.failed(Self.problem(raw), at: model.now)
            }
        }
        var updated = connection
        updated.student = part
        persist(updated)
        return part.status.problem?.l10nKey
    }

    @discardableResult
    func applyPending() async -> String? {
        let asked = pending?.id
        return await exclusively { await self.performApplyPending(asked) }
    }

    /// `asked`: the answer pending when the user tapped. One that came in since was not what they agreed to.
    private func performApplyPending(_ asked: UUID?) async -> String? {
        // A newer answer is in (its own question stays), or none waits any more: nothing to apply.
        guard let pending, pending.id == asked else { return nil }
        self.pending = nil
        var updated = connection
        switch pending.answer {
        case .timetable(let snapshot, let previous):
            guard var part = updated.timetable else { return "share.preview.error.apply" }
            let result = applyTimetable(previous: previous, current: snapshot, confirmed: true)
            guard result == .applied, await model.flushForSync() else { return MAISProblem.refused.l10nKey }
            part.previous = snapshot.keepingUnread(from: previous)
            part.status.succeeded(at: model.now)
            updated.timetable = part
        case .student(let snapshot):
            guard var part = updated.student else { return "share.preview.error.apply" }
            let (raw, plan) = applyIntoOwn(previous: part.previous, current: snapshot, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: true)
            let result = CalendarLinkSync.result(of: raw)
            if result == .applied { part.applied(plan) }
            guard result == .applied, await model.flushForSync() else { return MAISProblem.refused.l10nKey }
            part.previous = snapshot.keepingUnread(from: part.previous)
            part.status.succeeded(at: model.now)
            updated.student = part
        }
        persist(updated)
        return nil
    }

    func dismissPending() { pending = nil }

    /// The connect sheets' requests run as one operation with refreshes and the rest: never two at once.
    func serialized(_ body: @escaping @MainActor () async -> Void) async {
        _ = await exclusively {
            await body()
            return nil
        }
    }

    // MARK: Settings

    /// A switch of "What Is Synced": the next refresh reads accordingly (a part turned off changes nothing in what is there).
    func setPart(_ part: MAISConnection.Part, on: Bool) {
        guard var student = connection.student else { return }
        if on { student.parts.insert(part) } else { student.parts.remove(part) }
        var updated = connection
        updated.student = student
        persist(updated)
    }

    /// "Stay Signed In": on moves the session from memory to the Keychain; off deletes it there and keeps it in memory.
    /// Returns the catalog key of a problem: a refusing Keychain keeps the session in memory and the switch off.
    func setStaySignedIn(_ on: Bool) -> String? {
        guard var student = connection.student, student.staySignedIn != on else { return nil }
        let current = session
        let stored = keep(current, stay: on)
        if !stored { _ = keep(current, stay: false) }
        student.staySignedIn = on && stored
        var updated = connection
        updated.student = student
        persist(updated)
        return stored ? nil : "mais.error.keychainStay"
    }

    /// A session to refresh with: without one, Settings offers Sign In (also after a network problem).
    var hasSession: Bool { session != nil }


    /// The subject list changed in Settings: applied at once from the last snapshot (no request), so the imported grades move to
    /// the chosen subject; a skipped subject's grades and exams go.
    func setSubjects(matches: [String: Subject.ID], skipped: Set<String>) async -> String? {
        await exclusively { [self] () -> String? in
            guard var part = connection.student, let previous = part.previous else { return nil }
            let current = MAISConnection.StudentPart.filtered(previous, parts: Set(MAISConnection.Part.allCases), skipped: skipped)
            // The pick is kept in the file first: if this run fails, the next refresh still carries it as `corrected`.
            part.picked(matches: matches, skipped: skipped)
            var kept = connection
            kept.student = part
            persist(kept)
            let (raw, plan) = applyIntoOwn(previous: previous, current: current, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: true)
            guard CalendarLinkSync.result(of: raw) == .applied, await model.flushForSync() else { return Self.problem(raw).l10nKey }
            guard var latest = connection.student, latest.scope == part.scope else { return nil }
            latest.previous = current
            latest.applied(plan)
            var updated = connection
            updated.student = latest
            persist(updated)
            return nil
        }
    }

    /// `connectedElsewhere` or a deleted target, "Keep Syncing There": the connection follows the timetable that already holds its
    /// items (`SchoolSyncPlanner.connectedTimetable`), then a refresh.
    func keepSyncing(in timetable: Timetable.ID) async -> String? {
        _ = await exclusively { [self] () -> String? in
            guard var part = connection.student, part.into != timetable else { return nil }
            part.into = timetable
            part.status.problem = nil
            var updated = connection
            updated.student = part
            persist(updated)
            return nil
        }
        return await exclusively { await self.performStudentRefresh(manual: true) }   // the grades part only
    }

    /// After a restart `elsewhere` is empty: found again from the last answer when the page opens with that problem.
    func locateElsewhere() {
        guard elsewhere == nil, let part = connection.student, [.connectedElsewhere, .timetableDeleted].contains(part.status.problem),
              let previous = part.previous, let database = model.database else { return }
        elsewhere = SchoolSyncPlanner.connectedTimetable(previous: previous, current: previous, database: database)
    }

    // MARK: Leaving

    /// Sign Out, offline and at once (S22): the session goes first. `deleteData`: the grades and exam dates from MAIS go too
    /// (texts cleared); the student's own subjects are never changed. The timetable part stays.
    func signOut(deleteData: Bool) async -> String? {
        forgetSession()
        return await exclusively(cancelling: true) { [self] () -> String? in
            forgetSession()   // again: a sign-in that ended while this waited must not stay
            load()
            guard let part = connection.student else { return nil }
            if deleteData, let previous = part.previous {
                let result = CalendarLinkSync.result(of: applyIntoOwn(previous: previous, current: MAISConnection.StudentPart.emptied(previous),
                                                                      into: part.into, matches: part.matches, confirmed: true).raw)
                guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
                guard await model.flushForSync() else { return "school.delete.error.save" }   // the part stays: try again
            }
            var updated = connection
            updated.student = nil
            if pending?.isStudent == true { pending = nil }
            studentNotices = []
            persist(updated)
            return nil
        }
    }

    /// Remove the timetable part (S23): `deleteLessons` removes everything that came from the portal; what the user made and
    /// the backup made before "Replace" stay. A refused change shows its error and keeps the part.
    func removeTimetable(deleteLessons: Bool) async -> String? {
        await exclusively(cancelling: true) { [self] () -> String? in
            load()
            guard let part = connection.timetable else { return nil }
            if deleteLessons, let previous = part.previous {
                // The shared rule (SCHOOL_SYNC §5): every lesson the school ever brought goes, the past too.
                let result = CalendarLinkSync.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
                guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
                // Not on the disk (full storage): the connection stays, so Delete can be tried again.
                guard await model.flushForSync() else { return "school.delete.error.save" }
            }
            guard connection.timetable?.scope == part.scope else { return nil }
            var updated = connection
            updated.timetable = nil
            if pending?.isStudent == false { pending = nil }
            persist(updated)
            return nil
        }
    }

    /// Grades and exam dates into the student's timetable: the plan (its `subjectMatches` and `unmatchedSubjects` are what the
    /// connection keeps; they may differ from `matches`) and the change, with the same arguments. `corrected`: the school subjects
    /// whose match the student changed by hand, only in the run right after that change.
    private func applyIntoOwn(previous: SchoolSnapshot?, current: SchoolSnapshot, into: Timetable.ID, matches: [String: Subject.ID],
                              corrected: Set<String> = [], connecting: Bool = false, confirmed: Bool) -> (raw: ApplyResult, plan: SchoolSyncPlan?) {
        let plan = model.database.flatMap {
            try? SchoolSyncPlanner.plan(previous: previous, current: current, database: connecting ? $0.forConnecting(current) : $0, into: into, matches: matches,
                                        corrected: corrected, confirmed: true, today: model.today)
        }
        let raw = model.apply(.applySchoolSync(previous: previous, current: current, into: into, matches: matches, corrected: corrected,
                                               connecting: connecting, confirmed: confirmed, today: model.today))
        if Self.problem(raw) != .refused, let database = model.database {
            // connectedElsewhere or a deleted timetable: where the items already are, for "Keep Syncing There".
            elsewhere = SchoolSyncPlanner.connectedTimetable(previous: previous, current: current, database: database)
        } else if CalendarLinkSync.result(of: raw) == .applied {
            elsewhere = nil
        }
        return (raw, plan)
    }

    /// What the portal sent, into the timetable part (connect, refresh, Apply Anyway).
    private func applyTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: Timetable.ID? = nil,
                                confirmed: Bool) -> CalendarLinkApply {
        CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: previous, current: current, replacing: replacing,
                                                                        confirmed: confirmed, today: model.today)))
    }

    /// What a refused change means: grades of this connection in another live timetable, a deleted timetable, or a plain refusal.
    private static func problem(_ raw: ApplyResult) -> MAISProblem {
        if case .failed(.schoolSync(.connectedElsewhere)) = raw { return .connectedElsewhere }
        if case .failed(.schoolSync(.timetableDeleted)) = raw { return .timetableDeleted }
        return .refused
    }

    /// The session after a read whose pages were all the student's: stored when it is new (a new sign-in, or renewed by MAIS).
    private func keepRenewed(_ session: EduPageSecret?, was stored: EduPageSecret?, stay: Bool) {
        guard let session, session.value != stored?.value else { return }
        if !keep(session, stay: stay) { _ = keep(session, stay: false) }
    }

    /// Runs `body` alone: first waits for the running operation, or cancels it when `cancelling` (as EduPageSync; copied, because
    /// each keeps its own `isRefreshing`).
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

    /// The file, or none when both parts are gone (the session goes with the student part).
    @discardableResult
    private func persist(_ updated: MAISConnection) -> Bool {
        connection = updated
        isLoaded = true
        if updated.student == nil { forgetSession() }
        if updated.isEmpty {
            store.deleteFile()
            return true
        }
        return (try? store.save(updated)) != nil   // locked device: the next refresh writes it again
    }

    #if DEBUG
    /// Debug routes: a ready connection in the in-memory store (seed runs only).
    func seedForScreenshots(_ seeded: MAISConnection, session: EduPageSecret?) {
        persist(seeded)
        memorySession = session
    }
    #endif
}

extension MAISSync: PendingSchoolAnswer {
    var hasPending: Bool { pending != nil }
    var pendingTitleKey: String { "mais.suspicious.title" }
}
