// The AIS connection as the device keeps it, the connect steps, one refresh and the Report text (SCHOOL_SYNC_AIS, SECURITY_
// REQUIREMENTS S13, S15). One sign-in, one person, up to two parts: the timetable (a timetable of its own, as MAIS A) and AiS2's
// grades with exam dates (into that timetable or one of the student's, as MAIS B). The session is never part of the file.
// Scopes hold a hash of the person (the core's `AISUniversity.scope(person:)`), never the study ID or student number.
import Foundation
import TimetableCore

/// How odd and even weeks are counted, as the student answered.
public struct AISWeeks: Codable, Hashable, Sendable {
    /// A day of a week the student called odd; `nil` = odd calendar week numbers.
    public var oddWeek: LocalDate?
    /// The term the answer belongs to (`AISRead.weekTerm`); `nil` until the first timetable read with it.
    public var term: String?

    public init(oddWeek: LocalDate?, term: String? = nil) {
        self.oddWeek = oddWeek
        self.term = term
    }

    public var anchor: AISWeekAnchor { oddWeek.map { .oddWeek(containing: $0, term: term) } ?? .calendarWeeks }
}

public struct AISConnection: Codable, Hashable, Sendable {
    public typealias Status = SchoolRefreshStatus<AISProblem>

    /// `AISUniversity.id`: the host always comes from the app's list (S2), never from this file.
    public var universityID: String
    /// AiS2 study ID or UIS student number: every refresh's proof read must name it. Shown masked, never logged, not in scopes.
    public var person: String
    public var studyName: String?
    /// The timetable's name.
    public var name: String
    /// "Stay signed in" was on: the Keychain holds the session cookie (S9, S10); else only memory does.
    public var staySignedIn: Bool
    public var parts: Set<AISPart>
    public var weeks: AISWeeks?
    /// The timetable snapshot applied last; `nil` when the timetable was not connected.
    public var timetable: SchoolSnapshot?
    /// Grades and exam dates; `nil` when they were not connected.
    public var student: StudentPart?
    public var status: Status
    /// Names of the fields of the last answer Tabula could not read (the Report; never values).
    public var reportFields: [String] = []

    public init(university: AISUniversity, person: String, studyName: String?, name: String, staySignedIn: Bool, parts: Set<AISPart>,
                weeks: AISWeeks?, timetable: SchoolSnapshot?, student: StudentPart?, at date: Date) {
        universityID = university.id
        self.person = person
        self.studyName = studyName
        self.name = name
        self.staySignedIn = staySignedIn
        self.parts = parts
        self.weeks = weeks
        self.timetable = timetable
        self.student = student
        status = Status(at: date)
    }

    public var university: AISUniversity? { AISUniversity.known(universityID) }

    /// Grades and exam dates into a timetable: the student's choices, as MAIS B keeps them.
    public struct StudentPart: Codable, Hashable, Sendable {
        public var into: Timetable.ID
        public var matches: [String: Subject.ID]
        public var skipped: Set<String>
        public var unmatched: [SchoolSubject] = []
        /// Picks whose run was not applied yet (the planner's `corrected`), kept until one was.
        public var corrected: Set<String> = []
        public var previous: SchoolSnapshot?

        public init(into: Timetable.ID, matches: [String: Subject.ID], skipped: Set<String>, previous: SchoolSnapshot?) {
            self.into = into
            self.matches = matches
            self.skipped = skipped
            self.previous = previous
        }

        public mutating func picked(matches: [String: Subject.ID], skipped: Set<String>) {
            corrected.formUnion(Set(matches.keys).union(self.matches.keys).filter { self.matches[$0] != matches[$0] })
            self.matches = matches
            self.skipped = skipped
        }

        public mutating func applied(_ plan: SchoolSyncPlan?) {
            if let plan {
                matches = plan.subjectMatches
                unmatched = plan.unmatchedSubjects
            }
            corrected = []
        }
    }

    /// Sign Out with Delete, in this order: the grades part first (its grades still use the university's subjects), then the
    /// timetable's data, which then also deletes those subjects.
    public func deletions(today: LocalDate) -> [DatabaseMutation] {
        var steps: [DatabaseMutation] = []
        if let part = student, let previous = part.previous {
            steps.append(.applySchoolSync(previous: previous, current: MAISConnection.StudentPart.emptied(previous), into: part.into,
                                          matches: part.matches, confirmed: true, today: today))
        }
        if let timetable { steps.append(.deleteSchoolData(previous: timetable, today: today)) }
        return steps
    }

    /// The core's scope (`<host>|person:<hash>`, never the study ID or student number).
    public static func scope(_ university: AISUniversity, person: String) -> String { university.scope(person: person) }

    /// Grades and exam dates are their own scope: they may go into another timetable than the lessons.
    public static func studentScope(_ university: AISUniversity, person: String) -> String { scope(university, person: person) + "|grades" }

    public func timetableID(_ university: AISUniversity) -> Timetable.ID {
        SchoolSyncPlanner.timetableID(source: university.product.source, scope: Self.scope(university, person: person))
    }

    /// What a refresh reads: the parts switched on that were connected.
    public var readParts: Set<AISPart> {
        parts.filter { $0 == .timetable ? timetable != nil : student != nil }
    }

    /// "•••711": enough for the student to recognise, not the number.
    public static func masked(_ person: String) -> String { person.count > 4 ? "•••" + person.suffix(3) : "•••" }

    /// AiS2 reads one year sheet: subjects of the last answer with credits that this answer does not name (earlier years) are
    /// carried, so the credit total never drops a passed course (RISKS #157, as MAIS does for terms it does not read).
    public static func carryingCredits(_ current: SchoolSnapshot, from previous: SchoolSnapshot?) -> SchoolSnapshot {
        // Also with Grades off (only exam dates read): the credits of earlier answers must not drop out.
        guard let previous, previous.scope == current.scope else { return current }
        let named = Set(current.subjects.map(\.externalID))
        var result = current
        result.subjects += previous.subjects.filter { $0.credits != nil && !named.contains($0.externalID) }
        return result
    }

    /// MAIS's switches for the shared filter.
    static func maisParts(_ parts: Set<AISPart>) -> Set<MAISConnection.Part> {
        Set(parts.compactMap { MAISConnection.Part(rawValue: $0.rawValue) })
    }

    /// What the planner gets for grades and exams: parts switched off are not read (`nil`), skipped subjects left out.
    public static func filtered(_ snapshot: SchoolSnapshot, parts: Set<AISPart>, skipped: Set<String>) -> SchoolSnapshot {
        MAISConnection.StudentPart.filtered(snapshot, parts: maisParts(parts), skipped: skipped)
    }
}

/// One read decoded: the two snapshots and what the preview shows besides them.
public struct AISResult: Sendable {
    /// The lessons (and UIS's dated changes); `nil` when not read.
    public var timetable: SchoolSnapshot?
    /// Grades and exam dates, not filtered yet; `nil` when neither was read.
    public var student: SchoolSnapshot?
    public var leftOut: [SchoolSyncKind: Int]
    public var unknownFields: [String]
    public var uncertainFields: [String]
    /// Keep with the odd-week answer.
    public var weekTerm: String?
}

public enum AISReading {
    /// Decodes `answers` with the core's readers. Anything it does not understand throws (`unexpectedAnswer` with the field
    /// names), so nothing is changed; odd/even lessons without an answer throw `weekParityNeeded`.
    public static func decode(_ answers: AISAnswers, university: AISUniversity, weeks: AISWeekAnchor?, name: String,
                              today: LocalDate) throws(AISFailure) -> AISResult {
        let product = university.product
        let timetable = try answers.timetable.map { answer throws(AISFailure) in
            try AISFailure.mapping { () throws(AISError) in
                product == .ais2 ? try AiS2.decodeTimetable(answer, weeks: weeks) : try UIS.decodeTimetable(answer, weeks: weeks)
            }
        }
        var changes: AISRead<SchoolPart<SchoolChange>>?
        if let answer = answers.dated, let range = answers.datedRange, let base = timetable?.part {
            changes = try AISFailure.mapping { () throws(AISError) in try UIS.decodeDated(answer, range: range, base: base) }
        }
        var grades: AISRead<SchoolPart<SchoolGrade>>?
        if let answer = answers.grades, let sheet = answers.study.sheet {
            grades = try AISFailure.mapping { () throws(AISError) in try AiS2.decodeGrades(answer, sheet: sheet) }
        }
        let exams = try answers.exams.map { answer throws(AISFailure) in
            try AISFailure.mapping { () throws(AISError) in try AiS2.decodeExams(answer, today: today) }
        }
        let person = answers.study.person
        var lessons: AISSnapshot?, student: AISSnapshot?
        if timetable != nil { lessons = AISSnapshot.make(person: person, name: name, timetable: timetable, changes: changes) }
        if grades != nil || exams != nil { student = AISSnapshot.make(person: person, name: name, grades: grades, exams: exams) }
        let both = [lessons, student].compactMap(\.self)
        return AISResult(timetable: lessons?.snapshot,
                         student: student.map { rescoped($0.snapshot, AISConnection.studentScope(university, person: person.id)) },
                         leftOut: both.reduce(into: [:]) { result, one in result.merge(one.leftOut, uniquingKeysWith: +) },
                         unknownFields: Set(both.flatMap(\.unknownFields)).sorted(),
                         uncertainFields: Set(both.flatMap(\.uncertainFields)).sorted(), weekTerm: timetable?.weekTerm)
    }

    /// Grades and exam dates get their own scope: they may go into another timetable than the lessons.
    static func rescoped(_ snapshot: SchoolSnapshot, _ scope: String) -> SchoolSnapshot {
        var snapshot = snapshot
        snapshot.scope = scope
        return snapshot
    }
}

/// The connect sheet's state: the web view hands over its cookies, the core's proof read names the studies, the student picks
/// one and the parts, then the answers are read once and decoded (again, after the odd-week question, without a request).
/// Prints without the studies, the chosen person or the answers.
public struct AISConnecting: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let client: AISClient
    public private(set) var studies: [AISStudy] = []
    public var chosen: String?
    public private(set) var answers: AISAnswers?
    private var fetched: Set<AISPart> = []

    public init(client: AISClient) { self.client = client }

    public var university: AISUniversity { client.university }
    public var study: AISStudy? { studies.first { $0.id == chosen } }

    /// A page on the university's host finished. `true` when the session works and the studies are known; `false` = not signed
    /// in yet (keep the web view). AiS2: main.js, the token and the studies; UIS: the start page.
    public mutating func signedIn(cookies: [MAISSignInPolicy.Cookie]) async throws -> Bool {
        guard let cookie = AISSignInPolicy.session(in: cookies, university: university) else { return false }
        await client.use(cookie)
        do {
            studies = try await client.prove(stored: nil)
        } catch let failure as AISFailure where failure.problem == .sessionExpired {
            return false
        }
        chosen = studies.count == 1 ? studies[0].id : nil
        answers = nil
        fetched = []
        return true
    }

    /// "No, sign in again": the studies, the answers and the session go.
    public mutating func forget() async {
        studies = []
        chosen = nil
        answers = nil
        fetched = []
        await client.use(nil)
    }

    /// Reads what is switched on and was not read yet (a part switched on after Back is read then; nothing twice).
    public mutating func read(_ parts: Set<AISPart>, today: LocalDate) async throws {
        guard let study else { throw AISFailure(.sessionExpired) }
        if answers?.study.id != study.id {
            answers = nil
            fetched = []
        }
        let missing = parts.intersection(AISPart.offered(by: university.product)).subtracting(fetched)
        guard !missing.isEmpty else { return }
        let more = try await client.fetch(study, parts: missing, today: today, skipsEarlyTimetable: false)
        answers = answers?.merging(more) ?? more
        fetched.formUnion(missing)
    }

    /// The snapshots of the parts switched on.
    public func result(parts: Set<AISPart>, weeks: AISWeekAnchor?, today: LocalDate) throws(AISFailure) -> AISResult {
        guard var answers else { throw AISFailure(.sessionExpired) }
        if !parts.contains(.timetable) {
            answers.timetable = nil
            answers.dated = nil
        }
        if !parts.contains(.grades) { answers.grades = nil }
        if !parts.contains(.exams) { answers.exams = nil }
        return try AISReading.decode(answers, university: university, weeks: weeks, name: name, today: today)
    }

    /// The timetable's name: the study as AiS2 names it, else the university.
    public var name: String { study?.name ?? university.name }

    public var description: String { "AISConnecting(\(university.id))" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["university": university.id]) }
}

public enum AISRefresh {
    /// One refresh's reads: the proof read must name the connection's person (else `wrongPerson`), then the parts switched on;
    /// the timetable waits while its 15 minutes run. Throws `AISFailure` or `CancellationError`.
    public static func read(_ connection: AISConnection, client: AISClient, today: LocalDate) async throws -> AISAnswers {
        guard let study = try await client.prove(stored: connection.person).first else { throw AISFailure(.wrongPerson) }
        return try await client.fetch(study, parts: connection.readParts, today: today, skipsEarlyTimetable: true)
    }

    public static func decode(_ answers: AISAnswers, connection: AISConnection, university: AISUniversity,
                              today: LocalDate) throws(AISFailure) -> AISResult {
        try AISReading.decode(answers, university: university, weeks: connection.weeks?.anchor, name: connection.name, today: today)
    }
}

/// The text a student may share when Tabula could not read an answer: the university, the system, the app version and the
/// names of the fields (never a value, a name, a number, a cookie or an address). Shown in full before the share sheet;
/// nothing is sent by itself.
public enum AISReportText {
    public static func make(university: AISUniversity, fields: [String], uncertain: [String] = [], version: String) -> String {
        var lines = ["Tabula AIS report", "University: " + university.name, "System: " + (university.product == .ais2 ? "AiS2" : "UIS"),
                     "App: " + version]
        let unknown = fields.map(clean).filter { !$0.isEmpty }, doubtful = uncertain.map(clean).filter { !$0.isEmpty }
        if !unknown.isEmpty { lines.append("Not understood: " + unknown.prefix(40).joined(separator: ", ")) }
        if !doubtful.isEmpty { lines.append("Maybe not the student's: " + doubtful.prefix(40).joined(separator: ", ")) }
        return lines.joined(separator: "\n")
    }

    /// A field path as the core writes it ("data[].pravidelnost", "(root).x", "main.js"); anything else becomes "?", and so does a
    /// path with a part made only of digits (a key that is a number could be a student or study number).
    static func clean(_ field: String) -> String {
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.[]()-")
        let numberPart = field.split(separator: ".").contains { part in
            let core = part.filter { $0.isLetter || $0.isNumber }
            return !core.isEmpty && core.allSatisfy(\.isNumber)
        }
        return field.count <= 80 && field.allSatisfy(allowed.contains) && !numberPart ? field : "?"
    }
}
