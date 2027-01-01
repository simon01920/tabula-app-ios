// The MAIS connection as the device keeps it (SCHOOL_SYNC_MAIS, SECURITY_REQUIREMENTS S13): two independent parts, the public
// timetable (A) and grades with exam dates after sign-in (B), each with its own university, snapshot and refresh state. The
// session is never part of it: the Keychain (with "Stay signed in") or memory hold it, and only the refresh gets it.
import Foundation
import TimetableCore

public struct MAISConnection: Codable, Hashable, Sendable {
    public static let source = "mais"
    /// The `connection` of `MAISChoice.scope`: fixed, so a second phone or a reinstall derives the same IDs (a random key
    /// kept in this device-local file would double every lesson through iCloud).
    public static let timetableKey = "main"

    public var timetable: TimetablePart?
    public var student: StudentPart?

    public init(timetable: TimetablePart? = nil, student: StudentPart? = nil) {
        self.timetable = timetable
        self.student = student
    }

    public var isEmpty: Bool { timetable == nil && student == nil }

    /// When a part refreshes by itself: as calendar links and EduPage (CALENDAR_LINKS §3, SCHOOL_SYNC §5).
    public struct Status: Codable, Hashable, Sendable {
        public var lastSuccess: Date?
        public var lastAttempt: Date?
        public var failures = 0
        public var problem: MAISProblem?

        public init(at date: Date) {
            lastSuccess = date
            lastAttempt = date
        }

        /// Automatic refresh has stopped; a manual refresh still runs.
        public var isPaused: Bool { problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures }

        /// After 6 hours, 1 h / 3 h after failures, never after three failures in a row or a problem only the user can fix.
        public func isDue(now: Date) -> Bool {
            guard !isPaused else { return false }
            let tries = failures == 0 ? [lastSuccess, lastAttempt] : [lastSuccess]
            if let last = tries.compactMap(\.self).max(), now >= last, now.timeIntervalSince(last) < CalendarLinkPolicy.refreshAfter {
                return false
            }
            if failures > 0, let attempt = lastAttempt, now >= attempt,
               now.timeIntervalSince(attempt) < CalendarLinkPolicy.retryAfter[min(failures, CalendarLinkPolicy.retryAfter.count) - 1] {
                return false
            }
            return true
        }

        public mutating func succeeded(at date: Date) {
            lastSuccess = date
            lastAttempt = date
            failures = 0
            problem = nil
        }

        /// `false` = nothing recorded: "unreachable" while the app was not in front is iOS suspending it, not a failure.
        @discardableResult
        public mutating func failed(_ problem: MAISProblem, appActive: Bool = true, at date: Date) -> Bool {
            if problem == .unreachable, !appActive { return false }
            lastAttempt = date
            self.problem = problem
            if !problem.pausesRefresh { failures += 1 }
            return true
        }
    }

    /// A: the public timetable of one choice (faculty, term, programme, year, groups).
    public struct TimetablePart: Codable, Hashable, Sendable {
        public var university: MAISUniversity
        public var choice: MAISChoice
        /// The labels of the chosen values, in step order (only for showing).
        public var labels: [String]
        public var name: String
        /// The snapshot applied last, as `keepingUnread` made it.
        public var previous: SchoolSnapshot?
        public var status: Status

        public init(university: MAISUniversity, choice: MAISChoice, labels: [String], name: String, previous: SchoolSnapshot?, at date: Date) {
            self.university = university
            self.choice = choice
            self.labels = labels
            self.name = name
            self.previous = previous
            status = Status(at: date)
        }

        public var scope: String { choice.scope(university: university, connection: MAISConnection.timetableKey) }
        public var timetableID: Timetable.ID { SchoolSyncPlanner.timetableID(source: MAISConnection.source, scope: scope) }
    }

    public enum Part: String, Codable, CaseIterable, Hashable, Sendable {
        case grades, exams
        public var l10nKey: String { "mais.part." + rawValue }
    }

    /// B: grades and exam dates of the signed-in student, into one of the student's timetables (`into`).
    public struct StudentPart: Codable, Hashable, Sendable {
        public var university: MAISUniversity
        /// The name MAIS shows, confirmed by the student (every page is checked against it).
        public var owner: String
        public var parts: Set<Part>
        /// "Stay signed in" was on: the Keychain holds the session (S9, S10); else only memory does.
        public var staySignedIn: Bool
        public var into: Timetable.ID
        /// School subject (external ID) → the student's subject (the planner's `subjectMatches` plus the student's choices).
        public var matches: [String: Subject.ID]
        /// School subjects the student skipped: their grades and exams are left out.
        public var skipped: Set<String>
        /// School subjects that got a subject of their own at the last refresh ("Which of your subjects is this?").
        public var unmatched: [SchoolSubject]
        /// Subjects the student picked by hand whose pick no applied run has carried yet (the planner's `corrected`). Kept in the
        /// file until a plan with them was applied: a failed run right after the pick must not undo it silently.
        public var corrected: Set<String> = []
        public var previous: SchoolSnapshot?
        public var status: Status

        public init(university: MAISUniversity, owner: String, parts: Set<Part>, staySignedIn: Bool, into: Timetable.ID,
                    matches: [String: Subject.ID], skipped: Set<String>, previous: SchoolSnapshot?, at date: Date) {
            self.university = university
            self.owner = owner
            self.parts = parts
            self.staySignedIn = staySignedIn
            self.into = into
            self.matches = matches
            self.skipped = skipped
            unmatched = []
            self.previous = previous
            status = Status(at: date)
        }

        public var scope: String { Self.scope(university, owner: owner) }

        /// The student's choices from the subjects page: changed matches join `corrected` until a run with them is applied.
        public mutating func picked(matches: [String: Subject.ID], skipped: Set<String>) {
            corrected.formUnion(Set(matches.keys).union(self.matches.keys).filter { self.matches[$0] != matches[$0] })
            self.matches = matches
            self.skipped = skipped
        }

        /// A run with `corrected` was applied: keep the planner's matches, the picks are done.
        public mutating func applied(_ plan: SchoolSyncPlan?) {
            if let plan {
                matches = plan.subjectMatches
                unmatched = plan.unmatchedSubjects
            }
            corrected = []
        }

        /// `<university>|student|<person>`: the person is a hash of the university and the folded name (never the name), so two
        /// students of one university on one phone never share a derived ID, and a second phone of the same student derives
        /// the same ones. Titles ("Bc.", "PhD.") and the order of the names do not count: they change at graduation.
        public static func scope(_ university: MAISUniversity, owner: String) -> String {
            let words = owner.split(whereSeparator: { $0.isWhitespace || $0 == "," }).filter { !$0.contains(".") }
                .map { $0.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).filter { $0.isLetter || $0.isNumber } }
                .filter { !$0.isEmpty }.sorted()
            let digest = TabulaSHA256.digest(Data(("tabula.mais.student.v1|" + university.id + "|" + words.joined(separator: " ")).utf8))
            return university.id + "|student|" + digest.prefix(8).map { String(format: "%02x", $0) }.joined()
        }

        /// What the planner gets: parts switched off are not read (`nil`: nothing changes), skipped subjects are left out.
        public func filtered(_ snapshot: SchoolSnapshot) -> SchoolSnapshot {
            Self.filtered(snapshot, parts: parts, skipped: skipped)
        }

        public static func filtered(_ snapshot: SchoolSnapshot, parts: Set<Part>, skipped: Set<String>) -> SchoolSnapshot {
            var result = snapshot
            result.subjects = snapshot.subjects.filter { !skipped.contains($0.externalID) }
            result.grades = parts.contains(.grades) ? snapshot.grades.map { part in
                var part = part
                part.items = part.items.filter { !skipped.contains($0.subjectID) }
                return part
            } : nil
            result.exams = parts.contains(.exams) ? snapshot.exams.map { part in
                var part = part
                part.items = part.items.filter { $0.subjectID.map { !skipped.contains($0) } ?? true }
                return part
            } : nil
            return result
        }

        /// What Sign Out with Delete applies to `previous`: no subjects, grades or exams, so everything that came from MAIS goes,
        /// the past too; the student's own subjects are never changed or deleted (the planner's rule for `into`).
        public static func emptied(_ previous: SchoolSnapshot) -> SchoolSnapshot {
            var empty = EduPageConnection.withoutSignedInParts(previous)
            empty.subjects = []
            return empty
        }
    }
}

/// Where one school subject's grades go, as the student chose on the subjects page.
public enum MAISSubjectChoice: Hashable, Sendable {
    case mine(Subject.ID)
    /// "Add as New": the school subject keeps a subject of its own (its derived ID in `matches`, the planner's "none of mine").
    case new
    /// Its grades and exams are left out (`StudentPart.skipped`).
    case skip

    static func made(_ external: String, scope: String) -> Subject.ID {
        SchoolSyncPlanner.id("subject", external, source: MAISConnection.source, scope: scope)
    }

    /// The page's start: the matches kept (or planned), the skipped subjects.
    /// `own`: the subjects the page offers; a match to one that is gone (deleted) is Add as New, so Save keeps what is shown.
    public static func initial(matches: [String: Subject.ID], skipped: Set<String>, scope: String,
                               own: [Subject]? = nil) -> [String: MAISSubjectChoice] {
        let live = own.map { Set($0.map(\.id)) }
        var result = Dictionary(uniqueKeysWithValues: matches.map { external, subject in
            (external, subject == made(external, scope: scope) || live?.contains(subject) == false ? MAISSubjectChoice.new : .mine(subject))
        })
        for external in skipped { result[external] = .skip }
        return result
    }

    /// For the planner's `matches`: a subject of the student's, or the derived ID for "Add as New", so the planner never matches
    /// that one automatically again.
    public static func matches(_ choices: [String: MAISSubjectChoice], scope: String) -> [String: Subject.ID] {
        choices.reduce(into: [:]) { result, item in
            switch item.value {
            case .mine(let id): result[item.key] = id
            case .new: result[item.key] = made(item.key, scope: scope)
            case .skip: break
            }
        }
    }

    public static func skipped(_ choices: [String: MAISSubjectChoice]) -> Set<String> {
        Set(choices.filter { $0.value == .skip }.keys)
    }

    /// The student's live subjects of `timetable` to choose from, without the ones this sync made itself (derived IDs of `school`).
    public static func ownSubjects(in database: TabulaDatabase?, timetable: Timetable.ID, school: [SchoolSubject], scope: String) -> [Subject] {
        let made = Set(school.map { Self.made($0.externalID, scope: scope) })
        return (database?.subjects ?? []).filter { $0.timetableID == timetable && !$0.isDeleted && !made.contains($0.id) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
}

/// One refresh of a part: the university's answers → the snapshot to apply.
public enum MAISRefresh {
    /// A: the saved choice walks the portal without asking; a value no longer offered is `choiceGone`.
    public static func timetable(_ part: MAISConnection.TimetablePart, wire: any EduPageWire, today: LocalDate,
                                 database: TabulaDatabase?, pause: Duration = .milliseconds(250)) async throws -> ICSSchoolCalendarResult {
        var steps = MAISTimetableConnecting(university: part.university, choice: part.choice, wire: wire, pause: pause)
        try await steps.start()
        switch steps.page {
        case .preview?: break
        case .fileGroups?: guard steps.hasFileGroups else { throw MAISProblem.groupNeeded }
        default: throw MAISProblem.choiceGone
        }
        return try steps.preview(name: part.name, today: today, previous: part.previous, database: part.previous == nil ? database : nil)
    }

    public struct StudentResult: Sendable {
        /// Filtered by the part's switches and skipped subjects.
        public var snapshot: SchoolSnapshot
        public var texts: [LocalizedText]
        /// The session after the run (the server may renew it).
        public var session: EduPageSecret?
    }

    /// B: one run of `MAISStudentFlow` with the session (`nil` = ended: `sessionExpired` without a request). Both switches off:
    /// `nil`, nothing is asked and no session goes anywhere.
    public static func student(_ part: MAISConnection.StudentPart, wire: any EduPageWire, session: EduPageSecret?, today: LocalDate,
                               pause: Duration = .milliseconds(250)) async throws -> StudentResult? {
        guard !part.parts.isEmpty else { return nil }
        let read = try await student(university: part.university, owner: part.owner, previous: part.previous, wire: wire,
                                     session: session, today: today, pause: pause)
        return StudentResult(snapshot: part.filtered(read.snapshot), texts: read.texts, session: read.session)
    }

    /// The same for the connect sheet (no part yet): the whole answer, not filtered.
    public static func student(university: MAISUniversity, owner: String, previous: SchoolSnapshot?, wire: any EduPageWire,
                               session: EduPageSecret?, today: LocalDate, pause: Duration = .milliseconds(250)) async throws -> StudentResult {
        guard let session, let base = university.student else { throw MAISProblem.sessionExpired }
        let client = MAISClient(base: base, wire: wire, session: session, pause: pause)
        var flow = MAISStudentFlow(university: university, owner: owner, previous: previous, today: today)
        var request = try MAISProblem.mapping { () throws(MAISError) in try flow.start() }
        while true {
            let response = try await client.send(request)
            let state = try MAISProblem.mapping { () throws(MAISError) in try flow.read(response) }
            switch state {
            case .send(let next):
                request = next
            case .done(let result):
                return StudentResult(snapshot: result.snapshot(scope: MAISConnection.StudentPart.scope(university, owner: owner),
                                                               name: university.name),
                                     texts: result.texts, session: await client.session)
            }
        }
    }
}
