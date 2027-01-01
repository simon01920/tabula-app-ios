// Which MAIS request follows which answer, for the connect sheets and the refresh (docs/specs/SCHOOL_SYNC_MAIS.md §1, §2), on top
// of the core's flows. Pure and Linux-tested with the made-up university (`MAISFixtureWire`); the app copies the value out, awaits
// a step and copies it back. Throws `MAISProblem` or `CancellationError`.
import Foundation
import TimetableCore

/// A: the public timetable. Faculty → term → programme → year → portal groups (as the portal asks) → groups in the file →
/// preview.
public struct MAISTimetableConnecting: Sendable {
    public enum Page: Hashable, Sendable { case step(MAISStep), fileGroups, preview }

    public let university: MAISUniversity
    public private(set) var flow: MAISTimetableFlow
    /// The page reached last; `nil` before the first answer.
    public private(set) var page: Page?
    public private(set) var options: [MAISStep: [MAISOption]] = [:]
    /// What the portal had selected on the page that asked (the groups page starts with it).
    public private(set) var selected: [MAISStep: [String]] = [:]
    /// The labels of the values chosen on a page (for the name and Settings; steps chosen without asking have none).
    public private(set) var labels: [MAISStep: String] = [:]
    public private(set) var calendar: ICSSchoolCalendar?
    public private(set) var levels: MAISGroupLevels?
    /// Groups chosen in the file, one or more per level of `levels`.
    public var fileGroups: Set<String>
    private var client: MAISClient?
    private let wire: any EduPageWire
    private let pause: Duration

    public init(university: MAISUniversity, choice: MAISChoice = MAISChoice(), wire: any EduPageWire, pause: Duration = .milliseconds(250)) {
        self.university = university
        self.wire = wire
        self.pause = pause
        flow = MAISTimetableFlow(university: university, choice: choice)
        fileGroups = Set(choice.fileGroups ?? [])
    }

    /// The choice to keep with the connection (file groups included).
    public var choice: MAISChoice {
        var choice = flow.choice
        choice.fileGroups = fileGroups.isEmpty ? nil : fileGroups.sorted()
        return choice
    }

    /// Every level with groups has one chosen.
    public var hasFileGroups: Bool {
        guard let levels else { return true }
        return [levels.studyGroups, levels.subgroups].allSatisfy { $0.isEmpty || !fileGroups.isDisjoint(with: $0) }
    }

    /// The timetable's name: programme and term as the portal names them, else the university.
    public var name: String {
        let parts = [labels[.programme], labels[.term]].compactMap(\.self)
        return parts.isEmpty ? university.name : parts.joined(separator: " · ")
    }

    /// The first page (a new session).
    public mutating func start() async throws {
        client = MAISClient(base: university.portal ?? URL(string: "https://invalid.invalid/")!, wire: wire, pause: pause)
        var flow = self.flow
        let first = try MAISProblem.mapping { () throws(MAISError) in try flow.start() }
        self.flow = flow
        try await run(first)
    }

    /// A value picked on the page of `step`. On the page the portal is at, the form is posted on; on an earlier page (after Back)
    /// the flow starts again with the values before it, so the server's page state always matches what is shown.
    public mutating func choose(_ step: MAISStep, _ values: [String]) async throws {
        let labels = options[step]?.filter { values.contains($0.value) }.map(\.label) ?? []
        self.labels[step] = labels.isEmpty ? nil : labels.joined(separator: ", ")
        for later in MAISStep.allCases.drop(while: { $0 != step }).dropFirst() { self.labels[later] = nil }
        calendar = nil
        levels = nil
        if page == .step(step), flow.step == step {
            var flow = self.flow
            let request = try MAISProblem.mapping { () throws(MAISError) in try flow.choose(values) }
            self.flow = flow
            try await run(request)
            return
        }
        var choice = MAISChoice()
        for earlier in MAISStep.allCases.prefix(while: { $0 != step }) { Self.set(&choice, earlier, value(flow.choice, earlier)) }
        if step == .groups { choice.groups = values } else { Self.set(&choice, step, values.first) }
        fileGroups = []
        flow = MAISTimetableFlow(university: university, choice: choice)
        try await start()
    }

    private func value(_ choice: MAISChoice, _ step: MAISStep) -> String? {
        switch step {
        case .faculty: choice.faculty
        case .term: choice.term
        case .programme: choice.programme
        case .year: choice.year
        case .groups: nil
        }
    }

    private static func set(_ choice: inout MAISChoice, _ step: MAISStep, _ value: String?) {
        switch step {
        case .faculty: choice.faculty = value
        case .term: choice.term = value
        case .programme: choice.programme = value
        case .year: choice.year = value
        case .groups: choice.groups = value.map { [$0] }
        }
    }

    private mutating func run(_ first: MAISRequest) async throws {
        guard let client else { throw MAISProblem.pageChanged }
        var request = first
        while true {
            let response = try await client.send(request)
            var flow = self.flow
            let state = try MAISProblem.mapping { () throws(MAISError) in try flow.read(response) }
            self.flow = flow
            switch state {
            case .send(let next):
                request = next
            case .ask(let step, let offered, let selection):
                options[step] = offered
                selected[step] = selection
                page = .step(step)
                return
            case .calendar(let data):
                let calendar = try MAISProblem.mapping { () throws(MAISError) in try MAISCalendar.read(data) }
                let levels = MAISCalendar.groups(calendar, choice: flow.choice)
                self.calendar = calendar
                self.levels = levels
                fileGroups.formIntersection(levels.studyGroups + levels.subgroups)
                page = levels.isEmpty ? .preview : .fileGroups
                return
            }
        }
    }

    /// The file groups are chosen: on to the preview.
    public mutating func confirmFileGroups() {
        if hasFileGroups { page = .preview }
    }

    /// The snapshot of the export with the chosen groups. `previous`: the connection's last one; `database` only when there is
    /// none (a second phone or a reinstall recognises the stored lessons). Give the planner the result's `plannerPrevious`.
    public func preview(name: String, today: LocalDate, previous: SchoolSnapshot? = nil,
                        database: TabulaDatabase? = nil) throws(MAISProblem) -> ICSSchoolCalendarResult {
        guard let calendar else { throw .pageChanged }
        let choice = self.choice, university = self.university
        // Lessons the student deleted count as there, so they are recognised and stay deleted.
        let database = database?.forReader(source: "mais", scope: choice.scope(university: university, connection: MAISConnection.timetableKey))
        return try MAISProblem.mapping { () throws(MAISError) in
            try MAISCalendar.snapshot(calendar, university: university, choice: choice, connection: MAISConnection.timetableKey,
                                      name: name, today: today, previous: previous, database: database)
        }
    }
}

/// B: grades and exam dates after sign-in. The web view hands over its cookies; a read of the home page proves the session and
/// brings the name MAIS shows, which the student confirms ("Is this you?") before anything is read.
public struct MAISStudentConnecting: Sendable {
    public let university: MAISUniversity
    public private(set) var session: EduPageSecret?
    /// The name in the signed-in bar, to confirm.
    public private(set) var owner: String?
    private let wire: any EduPageWire
    private let pause: Duration

    public init(university: MAISUniversity, wire: any EduPageWire, pause: Duration = .milliseconds(250)) {
        self.university = university
        self.wire = wire
        self.pause = pause
    }

    /// The web view finished a student page. `true` when the session works and the page names someone; `false` = not signed
    /// in yet (keep the web view). A signed-in page without a name is `pageChanged`, never silence. One request, the listed
    /// home page (S4).
    public mutating func signedIn(cookies: [MAISSignInPolicy.Cookie]) async throws -> Bool {
        guard let student = university.student,
              let cookie = MAISSignInPolicy.session(in: cookies, university: university) else { return false }
        guard let home = URL(string: "home.mais?site_preference=normal&lang=sk", relativeTo: student)?.absoluteURL else { return false }
        let request = MAISRequest(method: "GET", url: home, headers: ["Accept": "text/html", "Accept-Language": "sk,en;q=0.8"])
        let access = MAISStudentAccess(university: university)
        try MAISProblem.mapping { () throws(MAISError) in try access.check(request) }
        let client = MAISClient(base: student, wire: wire, session: cookie, pause: pause)
        let response = try await client.send(request)
        if MAISStudentAccess.isSignedOut(response) { return false }
        try MAISProblem.mapping { () throws(MAISError) in try access.check(response) }
        guard let name = MAISStudentReader.owner(fromPage: response.body)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !name.isEmpty else { throw MAISProblem.pageChanged }
        session = await client.session ?? cookie
        owner = name
        return true
    }

    /// "No, sign in again": the session and the name go.
    public mutating func forget() {
        session = nil
        owner = nil
    }
}
