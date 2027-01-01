// Keeps the AIS connection up to date (SCHOOL_SYNC_AIS, SCHOOL_SYNC §2/§5, CALENDAR_LINKS §3). Decisions are
// TimetableUI's (`AISRefresh`, `AISConnection`, `AISClient`); this class reads the Keychain and the file, runs one operation at a
// time, applies with `applySchoolSync` and writes the state back. Never logs a secret, a person or an answer.
import Foundation
import Observation
import TimetableCore
import TimetableUI
import UIKit

@MainActor
@Observable
final class AISSync {
    /// What the connect sheet hands over after its preview.
    struct Connected: Sendable {
        var university: AISUniversity
        var study: AISStudy
        var name: String
        var staySignedIn: Bool
        var parts: Set<AISPart>
        var weeks: AISWeeks?
        var timetable: SchoolSnapshot?
        var replacing: Timetable.ID?
        var student: SchoolSnapshot?
        /// `nil`: into the timetable connected now.
        var into: Timetable.ID?
        var matches: [String: Subject.ID]
        var skipped: Set<String>
        var corrected: Set<String>
        var session: EduPageSecret
    }

    struct Pending: Sendable {
        enum Answer: Sendable {
            case timetable(snapshot: SchoolSnapshot, previous: SchoolSnapshot?)
            case student(snapshot: SchoolSnapshot)
        }
        let id = UUID()
        let answer: Answer
    }

    private(set) var connection: AISConnection?
    private(set) var isRefreshing = false
    private(set) var pending: Pending?
    private(set) var elsewhere: Timetable.ID?
    var holdsQuestion = false

    @ObservationIgnored let wire: any EduPageWire
    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let store: AISStore
    @ObservationIgnored private var isLoaded = false
    @ObservationIgnored private var operation: Task<String?, Never>?
    /// One client per university for the app's run: its pacing spans the connect sheet and every refresh.
    @ObservationIgnored private var clients: [String: AISClient] = [:]
    @ObservationIgnored private var memorySession: EduPageSecret?
    /// Answers of a refresh that needs the odd-week answer (memory only).
    @ObservationIgnored private var held: AISAnswers?

    static let backupLabel = "ais"

    init(model: AppModel, store: AISStore, wire: any EduPageWire) {
        self.model = model
        self.store = store
        self.wire = wire
    }

    func client(for university: AISUniversity) -> AISClient {
        if let known = clients[university.id] { return known }
        let made = AISClient(university: university, wire: wire)
        clients[university.id] = made
        return made
    }

    func load() {
        guard !isLoaded else { return }
        switch store.load() {
        case .none:
            store.deleteSession()   // S11
            isLoaded = true
        case .connection(let loaded):
            connection = loaded
            isLoaded = true
        case .unreadable:
            break
        }
    }

    private var session: EduPageSecret? {
        guard let connection else { return nil }
        return connection.staySignedIn ? store.session() : memorySession
    }

    var hasSession: Bool { session != nil }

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

    func sheetEnded() async {
        for (id, client) in clients { await client.use(id == connection?.universityID ? session : nil) }
    }

    // MARK: Connect

    func connect(_ result: Connected) async -> String? {
        await exclusively { await self.performConnect(result) }
    }

    private func performConnect(_ result: Connected) async -> String? {
        load()
        guard !Task.isCancelled else { return nil }
        guard model.database != nil else { return AISProblem.refused.l10nKey }
        var timetable: SchoolSnapshot?
        if let current = result.timetable {
            if result.replacing != nil {
                guard let database = model.database,
                      (try? BackupFolder.write(.make(from: database, createdAt: model.now), label: Self.backupLabel,
                                               in: model.environment.backupDirectory)) != nil else { return "settings.backup.error.copyFailed" }
            }
            let known = SchoolSnapshot.previousForConnecting(known: nil, current: current, database: model.database, today: model.today)
            guard applyTimetable(previous: known, current: current, replacing: result.replacing, confirmed: true) == .applied else {
                return AISProblem.refused.l10nKey
            }
            timetable = current.keepingUnread(from: known)
        }
        var student: AISConnection.StudentPart?
        var studentProblem: String?
        if let current = result.student {
            let into = result.into ?? timetable.map { SchoolSyncPlanner.timetableID(source: $0.source, scope: $0.scope) }
            let (raw, plan) = into.map {
                applyIntoOwn(previous: nil, current: current, into: $0, matches: result.matches, corrected: result.corrected,
                             connecting: true, confirmed: true)
            } ?? (.failed(.schoolSync(.timetableDeleted)), nil)
            if let into, CalendarLinkSync.result(of: raw) == .applied {
                var part = AISConnection.StudentPart(into: into, matches: plan?.subjectMatches ?? result.matches, skipped: result.skipped,
                                                     previous: current.keepingUnread(from: nil))
                part.unmatched = plan?.unmatchedSubjects ?? []
                student = part
            } else {
                studentProblem = Self.problem(raw).l10nKey
                // Nothing applied at all: no connection. Lessons applied: the connection keeps them, the grades part is left out.
                guard timetable != nil else { return studentProblem }
            }
        }
        guard await model.flushForSync() else { return "mais.error.save" }
        let stored = keep(result.session, stay: result.staySignedIn)
        if !stored { _ = keep(result.session, stay: false) }
        held = nil
        pending = nil
        persist(AISConnection(university: result.university, person: result.study.id, studyName: result.study.name, name: result.name,
                              staySignedIn: result.staySignedIn && stored, parts: result.parts, weeks: result.weeks,
                              timetable: timetable, student: student, at: model.now))
        return studentProblem ?? (stored ? nil : "mais.error.keychain")
    }

    func signedInAgain(session: EduPageSecret) async -> String? {
        await exclusively { [self] () -> String? in
            guard !Task.isCancelled, connection != nil else { return nil }
            return await performRefresh(manual: true, signingIn: session)
        }
    }

    // MARK: Refresh

    @discardableResult
    func refresh(manual: Bool) async -> String? {
        if !manual, operation != nil { return nil }
        return await exclusively { await self.performRefresh(manual: manual) }
    }

    func backgroundRefresh() async { await refresh(manual: false) }

    func answerWeeks(_ weeks: AISWeeks) async -> String? {
        await exclusively { [self] () -> String? in
            guard var updated = connection else { return nil }
            updated.weeks = weeks
            if updated.status.problem == .weekParityNeeded { updated.status.problem = nil }
            persist(updated)
            return await performRefresh(manual: true, answers: held)
        }
    }

    private func performRefresh(manual: Bool, signingIn: EduPageSecret? = nil, answers given: AISAnswers? = nil) async -> String? {
        load()
        guard let start = connection, let university = start.university, model.database != nil, !model.isReadOnly,
              manual || start.status.isDue(now: model.now) else { return nil }
        guard signingIn != nil || given != nil || UIApplication.shared.isProtectedDataAvailable || !start.staySignedIn else { return nil }
        let was = session
        let client = client(for: university)
        var answers: AISAnswers
        if let given {
            answers = given
        } else {
            await client.use(signingIn ?? was)
            do {
                answers = try await AISRefresh.read(start, client: client, today: model.today)
            } catch let failure as AISFailure {
                guard !Task.isCancelled else { return nil }
                return record(failure, scope: start, signingIn: signingIn)
            } catch {
                return nil
            }
        }
        guard !Task.isCancelled, var updated = connection, updated.person == start.person else { return nil }
        held = nil
        if given == nil, let current = await client.cookie { keepRenewed(current, was: was, stay: updated.staySignedIn) }
        let result: AISResult
        do {
            result = try AISRefresh.decode(answers, connection: updated, university: university, today: model.today)
        } catch {
            if error.problem == .weekParityNeeded { held = answers }
            return record(error, scope: start, signingIn: nil)
        }
        if let term = result.weekTerm, updated.weeks?.oddWeek != nil, updated.weeks?.term == nil { updated.weeks?.term = term }
        var problem: AISProblem?
        if let current = result.timetable, let previous = updated.timetable {
            switch applyTimetable(previous: previous, current: current, confirmed: false) {
            case .applied:
                guard await model.flushForSync() else { return AISProblem.refused.l10nKey }
                updated.timetable = current.keepingUnread(from: previous)
            case .suspicious: pending = Pending(answer: .timetable(snapshot: current, previous: previous))
            case .timetableDeleted: problem = .timetableDeleted
            case .refused: problem = .refused
            }
        }
        if let current = result.student, var part = updated.student {
            let filtered = AISConnection.filtered(AISConnection.carryingCredits(current, from: part.previous), parts: updated.parts,
                                                  skipped: part.skipped)
            let (raw, plan) = applyIntoOwn(previous: part.previous, current: filtered, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: false)
            switch CalendarLinkSync.result(of: raw) {
            case .applied:
                guard await model.flushForSync() else { return AISProblem.refused.l10nKey }
                part.previous = filtered.keepingUnread(from: part.previous)
                part.applied(plan)
                updated.student = part
            case .suspicious: if pending == nil { pending = Pending(answer: .student(snapshot: filtered)) }
            case .timetableDeleted: problem = problem ?? .timetableDeleted
            case .refused: problem = problem ?? Self.problem(raw)
            }
        }
        guard let latest = connection, latest.person == start.person else { return nil }
        updated.parts = latest.parts
        updated.staySignedIn = latest.staySignedIn
        if let problem {
            updated.status.failed(problem, at: model.now)
        } else if pending != nil {
            updated.status.lastAttempt = model.now
        } else {
            updated.status.succeeded(at: model.now)
            updated.reportFields = []
        }
        persist(updated)
        return problem?.l10nKey
    }

    private func record(_ failure: AISFailure, scope start: AISConnection, signingIn: EduPageSecret?) -> String? {
        guard var updated = connection, updated.person == start.person else { return nil }
        if [.sessionExpired, .wrongPerson].contains(failure.problem) {
            if signingIn == nil { forgetSession() }
            if let university = updated.university { Task { await client(for: university).use(nil) } }
        }
        let recorded = updated.status.failed(failure.problem, appActive: UIApplication.shared.applicationState == .active, at: model.now)
        if failure.problem == .unexpectedAnswer { updated.reportFields = failure.fields }
        if recorded || failure.problem == .unexpectedAnswer { persist(updated) }
        return recorded ? failure.problem.l10nKey : nil
    }

    @discardableResult
    func applyPending() async -> String? {
        let asked = pending?.id
        return await exclusively { await self.performApplyPending(asked) }
    }

    private func performApplyPending(_ asked: UUID?) async -> String? {
        guard let pending, pending.id == asked, var updated = connection else { return nil }
        self.pending = nil
        switch pending.answer {
        case .timetable(let snapshot, let previous):
            guard applyTimetable(previous: previous, current: snapshot, confirmed: true) == .applied, await model.flushForSync() else {
                return AISProblem.refused.l10nKey
            }
            updated.timetable = snapshot.keepingUnread(from: previous)
        case .student(let snapshot):
            guard var part = updated.student else { return nil }
            let (raw, plan) = applyIntoOwn(previous: part.previous, current: snapshot, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: true)
            guard CalendarLinkSync.result(of: raw) == .applied, await model.flushForSync() else { return Self.problem(raw).l10nKey }
            part.previous = snapshot.keepingUnread(from: part.previous)
            part.applied(plan)
            updated.student = part
        }
        updated.status.succeeded(at: model.now)
        persist(updated)
        return nil
    }

    func dismissPending() { pending = nil }

    func serialized(_ body: @escaping @MainActor () async -> Void) async {
        _ = await exclusively {
            await body()
            return nil
        }
    }

    // MARK: Settings

    func setPart(_ part: AISPart, on: Bool) {
        guard var updated = connection else { return }
        if on { updated.parts.insert(part) } else { updated.parts.remove(part) }
        persist(updated)
    }

    func setStaySignedIn(_ on: Bool) -> String? {
        guard var updated = connection, updated.staySignedIn != on else { return nil }
        let current = session
        let stored = keep(current, stay: on)
        if !stored { _ = keep(current, stay: false) }
        updated.staySignedIn = on && stored
        persist(updated)
        return stored ? nil : "mais.error.keychainStay"
    }

    func setSubjects(matches: [String: Subject.ID], skipped: Set<String>) async -> String? {
        await exclusively { [self] () -> String? in
            guard var updated = connection, var part = updated.student, let previous = part.previous else { return nil }
            let current = AISConnection.filtered(previous, parts: Set(AISPart.allCases), skipped: skipped)
            part.picked(matches: matches, skipped: skipped)
            updated.student = part
            persist(updated)
            let (raw, plan) = applyIntoOwn(previous: previous, current: current, into: part.into, matches: part.matches,
                                           corrected: part.corrected, confirmed: true)
            guard CalendarLinkSync.result(of: raw) == .applied, await model.flushForSync() else { return Self.problem(raw).l10nKey }
            guard var latest = connection, var done = latest.student else { return nil }
            done.previous = current
            done.applied(plan)
            latest.student = done
            persist(latest)
            return nil
        }
    }

    func keepSyncing(in timetable: Timetable.ID) async -> String? {
        _ = await exclusively { [self] () -> String? in
            guard var updated = connection, var part = updated.student, part.into != timetable else { return nil }
            part.into = timetable
            updated.student = part
            updated.status.problem = nil
            persist(updated)
            return nil
        }
        return await refresh(manual: true)
    }

    /// After a restart `elsewhere` is empty: found again from the last answer when the page opens with that problem.
    func locateElsewhere() {
        guard elsewhere == nil, let connection, [.connectedElsewhere, .timetableDeleted].contains(connection.status.problem),
              let previous = connection.student?.previous, let database = model.database else { return }
        elsewhere = SchoolSyncPlanner.connectedTimetable(previous: previous, current: previous, database: database)
    }

    // MARK: Leaving

    func signOut(deleteData: Bool) async -> String? {
        forgetSession()
        return await exclusively(cancelling: true) { [self] () -> String? in
            forgetSession()
            load()
            guard let current = connection else { return nil }
            if deleteData {
                if let previous = current.timetable {
                    let result = CalendarLinkSync.result(of: model.apply(.deleteSchoolData(previous: previous, today: model.today)))
                    guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
                }
                if let part = current.student, let previous = part.previous {
                    let result = CalendarLinkSync.result(of: applyIntoOwn(previous: previous, current: MAISConnection.StudentPart.emptied(previous),
                                                                          into: part.into, matches: part.matches, confirmed: true).raw)
                    guard CalendarLinkPolicy.mayForget(after: result) else { return "share.preview.error.apply" }
                }
                guard await model.flushForSync() else { return "school.delete.error.save" }
            }
            pending = nil
            held = nil
            elsewhere = nil
            persist(nil)
            for client in clients.values { await client.use(nil) }
            return nil
        }
    }

    // MARK: Applying

    private func applyIntoOwn(previous: SchoolSnapshot?, current: SchoolSnapshot, into: Timetable.ID, matches: [String: Subject.ID],
                              corrected: Set<String> = [], connecting: Bool = false, confirmed: Bool) -> (raw: ApplyResult, plan: SchoolSyncPlan?) {
        let plan = model.database.flatMap {
            try? SchoolSyncPlanner.plan(previous: previous, current: current, database: connecting ? $0.forConnecting(current) : $0, into: into, matches: matches,
                                        corrected: corrected, confirmed: true, today: model.today)
        }
        let raw = model.apply(.applySchoolSync(previous: previous, current: current, into: into, matches: matches, corrected: corrected,
                                               connecting: connecting, confirmed: confirmed, today: model.today))
        if Self.problem(raw) != .refused, let database = model.database {
            elsewhere = SchoolSyncPlanner.connectedTimetable(previous: previous, current: current, database: database)
        } else if CalendarLinkSync.result(of: raw) == .applied {
            elsewhere = nil
        }
        return (raw, plan)
    }

    private func applyTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: Timetable.ID? = nil,
                                confirmed: Bool) -> CalendarLinkApply {
        CalendarLinkSync.result(of: model.apply(.applySchoolSync(previous: previous, current: current, replacing: replacing,
                                                                        confirmed: confirmed, today: model.today)))
    }

    private static func problem(_ raw: ApplyResult) -> AISProblem {
        if case .failed(.schoolSync(.connectedElsewhere)) = raw { return .connectedElsewhere }
        if case .failed(.schoolSync(.timetableDeleted)) = raw { return .timetableDeleted }
        return .refused
    }

    private func keepRenewed(_ session: EduPageSecret, was stored: EduPageSecret?, stay: Bool) {
        guard session.value != stored?.value else { return }
        if !keep(session, stay: stay) { _ = keep(session, stay: false) }
    }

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

    private func persist(_ updated: AISConnection?) {
        connection = updated
        isLoaded = true
        guard let updated else {
            forgetSession()
            store.deleteFile()
            return
        }
        try? store.save(updated)
    }

    #if DEBUG
    func seedForScreenshots(_ seeded: AISConnection, session: EduPageSecret?, held: AISAnswers? = nil) {
        persist(seeded)
        memorySession = session
        self.held = held
    }
    #endif
}

extension AISSync: PendingSchoolAnswer {
    var hasPending: Bool { pending != nil }
    var pendingTitleKey: String { "ais.suspicious.title" }
}
