import Foundation

// After sign-in (SCHOOL_SYNC_MAIS §2), on the pages seen at Trnava University on 2027-01-01 (normal layout, Slovak): the home page,
// "Moje predmety" (subjects and grades, one page per term), the grade detail of a subject, "Moje termíny" and its iCal export
// (the exam dates the student is signed up for). Read only: every request is checked against a fixed list. "Prihlás" / "Odhlás"
// change real exam registrations; nothing that could do that is ever requested.

/// A student page Tabula may request, under the university's `student` address.
public enum MAISStudentPage: String, CaseIterable, Sendable {
    /// Start page; the first GET switches the session to the normal layout in Slovak.
    case home = "home.mais"
    /// Menu entry "Moje štúdium" (`smi` from the menu); redirects to `grades`.
    case studies = "mojeStudium.mais"
    /// Subjects and grades of one term; POST with `oarksId` switches the term.
    case grades = "mojePredmetyStudia.mais"
    /// Grade detail of one subject: POST `id` from the grades page. A view, changes nothing.
    case gradeDetail = "hodnoteniePredmetuStudia.mais"
    /// "Moje termíny" (`smi` from the menu). Has sign-off buttons: only read.
    case exams = "termin/mojeTerminy.mais"
    /// "Export do iCal" of the exam page: POST with an empty body.
    case examCalendar = "tlacKalendar.mais"
}

/// The fixed list of requests (S4). The values a request may carry (`smi`, term and detail IDs) must come from pages read in the
/// same run; the flow records them as it reads.
public struct MAISStudentAccess: Sendable, CustomStringConvertible, CustomReflectable {
    public let university: MAISUniversity
    var menu: [MAISStudentPage: String] = [:]
    var detailIDs: Set<String> = []
    var terms: Set<String> = []
    /// Names of the other controls of the term form (sent as the page's own form sends them).
    var termFields: Set<String> = []

    /// The first request asks for the normal layout in Slovak; both stay in the session. Slovak keeps the readers independent
    /// of the student's language (the headers are checked too).
    static let layoutQuery = "site_preference=normal&lang=sk"
    /// Words that name registering, signing off or enrolling (folded): refused anywhere in a request, whatever the list says.
    static let forbidden = ["prihlas", "odhlas", "terminid", "predmetid", "zapis", "uloz", "logout"]

    public init(university: MAISUniversity) {
        self.university = university
    }

    // The menu values and page IDs it learned stay out of logs and dumps.
    public var description: String { "MAISStudentAccess(\(university.id))" }
    public var customMirror: Mirror { Mirror(self, children: ["summary": description]) }

    func url(_ page: MAISStudentPage, query: String? = nil) throws(MAISError) -> URL {
        guard let student = university.student,
              let url = URL(string: page.rawValue + (query.map { "?" + $0 } ?? ""), relativeTo: student)?.absoluteURL else { throw .notSupportedYet }
        return url
    }

    /// The page a URL names (exact path, no `;`, `%`, fragment, user or port), else `nil`.
    func page(_ url: URL) -> MAISStudentPage? {
        guard let student = university.student, MAISUniversity.isOnHost(url, of: student),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false), components.fragment == nil else { return nil }
        let path = components.percentEncodedPath, base = student.path.hasSuffix("/") ? student.path : student.path + "/"
        guard path.hasPrefix(base), !path.contains(";"), !path.contains("%") else { return nil }
        return MAISStudentPage(rawValue: String(path.dropFirst(base.count)))
    }

    /// Refuses everything but the listed requests; the flow calls it before every request it returns.
    public func check(_ request: MAISRequest) throws(MAISError) {
        guard let page = page(request.url), let components = URLComponents(url: request.url, resolvingAgainstBaseURL: false) else {
            throw .notAllowed
        }
        let query = components.percentEncodedQuery
        let text = ImportText.fold(([request.url.absoluteString] + request.form.flatMap { [$0.name, $0.value] }).joined(separator: " "))
        guard !Self.forbidden.contains(where: text.contains) else { throw .notAllowed }
        func digits(_ value: String?) -> Bool {
            value.map { (1...12).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } } ?? false
        }
        let allowed: Bool
        switch (request.method, page) {
        case ("GET", .home):
            allowed = request.form.isEmpty && (query == nil || query == Self.layoutQuery)
        case ("GET", .studies), ("GET", .exams):
            allowed = request.form.isEmpty && digits(menu[page]) && query == "smi=" + (menu[page] ?? "")
        case ("GET", .grades):
            allowed = request.form.isEmpty && query == nil
        case ("POST", .grades):
            let terms = request.form.filter { $0.name == "oarksId" }
            allowed = query == nil && terms.count == 1 && self.terms.contains(terms[0].value)
                && request.form.allSatisfy { $0.name == "oarksId" || termFields.contains($0.name) }
        case ("POST", .gradeDetail):
            allowed = query == nil && request.form.count == 1 && request.form[0].name == "id" && digits(request.form[0].value)
                && detailIDs.contains(request.form[0].value)
        case ("POST", .examCalendar):
            allowed = query == nil && request.form.isEmpty
        default:
            allowed = false
        }
        guard allowed else { throw .notAllowed }
    }

    /// Reads a page answer: `notAllowed` from elsewhere, `sessionExpired` when the sign-in has ended, `maintenance` for 503.
    public func check(_ response: MAISResponse) throws(MAISError) {
        guard let student = university.student, MAISUniversity.isOnHost(response.url, of: student) else { throw .notAllowed }
        if Self.isSignedOut(response) { throw .sessionExpired }
        if response.status == 503 { throw .maintenance }
        guard (200..<400).contains(response.status) else { throw .unavailable }
        guard response.body.count <= HTML.maxBytes else { throw .tooLarge }
    }

    /// The sign-in page instead of the asked one (a redirect to it, its form), or 401/403.
    public static func isSignedOut(_ response: MAISResponse) -> Bool {
        let path = response.url.path.lowercased()
        if [401, 403].contains(response.status) || path.hasSuffix("/login.mais") || path.contains("/login/") { return true }
        if (300..<400).contains(response.status), response.location?.lowercased().contains("login") == true { return true }
        let markers = ["j_password", "login/authenticate.mais"].map { Data($0.utf8) }
        return markers.contains { response.body.range(of: $0) != nil }
    }
}

/// What the flow wants next.
public enum MAISStudentState: Hashable, Sendable {
    /// Send this (one at a time) and give the answer to `read`. The transport does not follow redirects.
    case send(MAISRequest)
    case done(MAISStudentResult)
}

/// One refresh of grades and exam dates as pure state:
/// 1. GET `home.mais?site_preference=normal&lang=sk`: owner check, menu (`smi` of "Moje štúdium" and "Moje termíny").
/// 2. GET `mojeStudium.mais?smi=` → 302 → GET `mojePredmetyStudia.mais`: the current term's subjects and grades.
/// 3. POST `mojePredmetyStudia.mais` with each other `oarksId` of the page's term picker (at most `maxTerms` terms in all).
/// 4. POST `hodnoteniePredmetuStudia.mais` `id=` for each subject whose final grade is new or changed against `previous`
///    (at most `maxDetails`): the date and the partial grades.
/// 5. GET `termin/mojeTerminy.mais?smi=` (owner check), then POST `tlacKalendar.mais` (empty): the signed-up exam dates.
public struct MAISStudentFlow: Sendable, CustomStringConvertible, CustomReflectable {
    private(set) var access: MAISStudentAccess
    private let owner: String
    private let today: LocalDate
    private let previous: [SchoolGrade]
    private let previousSubjects: [SchoolSubject]
    private var termsRead: Set<String> = []
    private var phase = Phase.home
    private var sent = 0, redirects = 0
    private var termForm: HTML.Form?
    private var termQueue: [String] = []
    private var expectedTerm: String?
    private var rows: [MAISGradeRow] = []
    private var detailQueue: [Int] = []
    /// Rows whose new grade waits for the next run (over `maxDetails`).
    private var deferred: Set<Int> = []
    private var detailRow = 0
    private var details: [Int: MAISGradeDetail] = [:]
    private var leftOut = 0

    private enum Phase: String, Sendable { case home, studies, grades, detail, exams, calendar, done }

    /// Requests of a run: 6 pages, 2 more terms, the details, redirects.
    static let maxRequests = 40
    /// Detail requests per run. Further new or changed grades wait for the next run: the known grade stays until then (a new one
    /// is not added yet), so `previous` itself remembers that their detail is still wanted, and a notice says so.
    static let maxDetails = 24
    static let maxTerms = 3
    static let maxRedirects = 3

    /// `owner`: the student's name as the pages show it, confirmed when connecting (`MAISStudentReader.owner`). `previous`: the
    /// last stored snapshot of this connection; a final grade it has with the same value is not asked for again.
    public init(university: MAISUniversity, owner: String, previous: SchoolSnapshot?, today: LocalDate) {
        access = MAISStudentAccess(university: university)
        self.owner = owner
        self.today = today
        self.previous = previous?.grades?.items ?? []
        previousSubjects = previous?.subjects ?? []
    }

    // Names, IDs and pages stay out of logs and dumps.
    public var description: String { "MAISStudentFlow(\(access.university.id), \(phase.rawValue))" }
    public var customMirror: Mirror { Mirror(self, children: ["summary": description]) }

    public mutating func start() throws(MAISError) -> MAISRequest {
        guard access.university.student != nil else { throw .notSupportedYet }
        guard MAISStudentReader.nameWords(owner).count >= 2 else { throw .notYourData }
        phase = .home
        return try send(.get(try access.url(.home, query: MAISStudentAccess.layoutQuery)))
    }

    private mutating func send(_ request: MAISRequest) throws(MAISError) -> MAISRequest {
        try access.check(request)
        sent += 1
        guard sent <= Self.maxRequests else { throw .pageChanged }
        return request
    }

    /// A redirect to exactly `page` (no query) is followed; anything else is refused.
    private mutating func follow(_ response: MAISResponse, to page: MAISStudentPage) throws(MAISError) -> MAISStudentState {
        guard let location = response.location, let next = URL(string: location, relativeTo: response.url)?.absoluteURL,
              access.page(next) == page, URLComponents(url: next, resolvingAgainstBaseURL: false)?.percentEncodedQuery == nil else {
            throw .notAllowed
        }
        redirects += 1
        guard redirects <= Self.maxRedirects else { throw .pageChanged }
        return .send(try send(.get(next)))
    }

    /// Reads the answer to the last request.
    public mutating func read(_ response: MAISResponse) throws(MAISError) -> MAISStudentState {
        do {
            try access.check(response)
        } catch .unavailable where phase == .detail {
            // One broken detail page (404, 500) only delays its grade; a dead session or maintenance still ends the run.
            deferred.insert(detailRow)
            return try nextDetail()
        }
        let isRedirect = (300..<400).contains(response.status)
        switch phase {
        case .home:
            if isRedirect { return try follow(response, to: .home) }
            let tokens = try MAISStudentReader.ownersPage(response.body, owner: owner)
            for page in [MAISStudentPage.studies, .exams] {
                guard let smi = MAISStudentReader.menuValue(tokens, page: page) else { throw .pageChanged }
                access.menu[page] = smi
            }
            phase = .studies
            return .send(try send(.get(try access.url(.studies, query: "smi=" + access.menu[.studies]!))))
        case .studies, .grades:
            if isRedirect {
                phase = .grades
                return try follow(response, to: .grades)
            }
            try readGrades(response)
            if let term = termQueue.first, let form = termForm {
                termQueue.removeFirst()
                phase = .grades
                expectedTerm = term
                return .send(try send(.post(try access.url(.grades), form: form.submission(["oarksId": [term]]), referer: nil)))
            }
            planDetails()
            return try nextDetail()
        case .detail:
            guard !isRedirect else { throw .pageChanged }
            if let detail = try MAISStudentReader.detail(response.body, owner: owner) {
                details[detailRow] = detail
                leftOut += detail.leftOut
            }
            return try nextDetail()
        case .exams:
            guard !isRedirect else { throw .pageChanged }
            _ = try MAISStudentReader.ownersPage(response.body, owner: owner, needs: MAISStudentPage.examCalendar.rawValue)
            phase = .calendar
            return .send(try send(.post(try access.url(.examCalendar), form: [], referer: nil)))
        case .calendar:
            guard !isRedirect else { throw .pageChanged }
            let calendar = try MAISStudentReader.examCalendar(response.body, today: today)
            phase = .done
            var result = MAISStudentReader.result(rows: rows, details: details, deferred: deferred, previous: previous, today: today)
            result.leftOut += leftOut + calendar.leftOut
            result.exams = calendar.exams
            result.examsRange = calendar.range
            result.examsComplete = calendar.complete
            // Terms not read this run (a picker of more than `maxTerms`) keep their grades, with their subjects.
            let carried = previous.filter { MAISStudentReader.term(of: $0.externalID).map { !termsRead.contains($0) } ?? false }
            result.grades += carried
            let used = Set(carried.map(\.subjectID))
            result.addSubjects(previousSubjects.filter { used.contains($0.externalID) })
            // Credits of a term not read stay too (RISKS #157): while not every term of the picker was read, a subject of the last answer
            // with credits that no row of this run names is carried; with all read, a missing one was really dropped and goes.
            if !access.terms.isSubset(of: termsRead) {
                let named = Set(rows.map(\.subject.externalID))
                result.addSubjects(previousSubjects.filter { $0.credits != nil && !named.contains($0.externalID) })
            }
            result.addSubjects(calendar.subjects)
            return .done(result)
        case .done:
            throw .pageChanged
        }
    }

    private mutating func readGrades(_ response: MAISResponse) throws(MAISError) {
        let page = try MAISStudentReader.gradesPage(response.body, owner: owner)
        if let expectedTerm, page.term != expectedTerm { throw .pageChanged }
        guard termsRead.insert(page.term).inserted else { throw .pageChanged }
        if expectedTerm == nil, let form = page.termForm,
           form.action.isEmpty || URL(string: form.action, relativeTo: response.url).flatMap({ access.page($0.absoluteURL) }) == .grades {
            // The most recent other terms (`otherTerms` is ordered so); the ones not read keep their grades (see `.calendar`).
            termForm = form
            access.terms = Set(page.otherTerms)
            access.termFields = Set(form.controls.map(\.name)).subtracting(["oarksId"])
            termQueue = Array(page.otherTerms.prefix(Self.maxTerms - 1))
        }
        rows += page.rows
        leftOut += page.leftOut
    }

    /// Details only for final grades that are new or changed against `previous`.
    private mutating func planDetails() {
        let known = Dictionary(previous.map { ($0.externalID, $0.valueHundredths) }, uniquingKeysWith: { first, _ in first })
        let wanted = rows.indices.filter { rows[$0].value != nil && rows[$0].detailID != nil && known[rows[$0].finalID] != rows[$0].value }
        detailQueue = Array(wanted.prefix(Self.maxDetails))
        deferred = Set(wanted.dropFirst(Self.maxDetails))
        access.detailIDs = Set(detailQueue.compactMap { rows[$0].detailID })
    }

    private mutating func nextDetail() throws(MAISError) -> MAISStudentState {
        guard !detailQueue.isEmpty else {
            phase = .exams
            return .send(try send(.get(try access.url(.exams, query: "smi=" + (access.menu[.exams] ?? "")))))
        }
        detailRow = detailQueue.removeFirst()
        phase = .detail
        return .send(try send(.post(try access.url(.gradeDetail), form: [MAISFormField(name: "id", value: rows[detailRow].detailID!)],
                                    referer: nil)))
    }
}

/// Grades, exams and subjects read after sign-in.
public struct MAISStudentResult: Hashable, Sendable {
    public var subjects: [SchoolSubject] = []
    public var grades: [SchoolGrade] = []
    public var exams: [SchoolExam] = []
    /// The dates the exam calendar covers (today and on): exams before today are never removed.
    public var examsRange = LocalDateRange(start: .earliest, end: .earliest)
    /// `false` when an event could not be read: then the exams read are added and updated, but none is removed.
    public var examsComplete = true
    /// Rows that had a value but could not be read (a partial grade in points, an unreadable event).
    public var leftOut = 0
    /// Subjects with a result but no letter (passed without a grade, "Z"): not grades, counted.
    public var withoutLetter = 0
    /// New or changed grades over the detail cap: read at the next refresh.
    public var waiting = 0

    /// For `SchoolSnapshot.grades`: `nil` when no grade was read (nothing changes), else the grades with the dates they span, so
    /// grades of terms not read this time (outside the span) are kept.
    public var gradesPart: SchoolPart<SchoolGrade>? {
        guard let first = grades.map(\.date).min(), let last = grades.map(\.date).max() else { return nil }
        return SchoolPart(items: grades, range: LocalDateRange(start: first, end: last))
    }

    /// For `SchoolSnapshot.exams`: from today on (an empty list = signed up for no exam). With an unreadable event no day counts
    /// as read (`dates == []`), so an exam that may be that event is never removed.
    public var examsPart: SchoolPart<SchoolExam> { SchoolPart(items: exams, range: examsRange, dates: examsComplete ? nil : []) }

    /// The answer for the planner (source "mais"). Store `snapshot.keepingUnread(from: previous)` as the next `previous`.
    public func snapshot(scope: String, name: String) -> SchoolSnapshot {
        SchoolSnapshot(source: "mais", scope: scope, name: name, subjects: subjects, grades: gradesPart, exams: examsPart)
    }

    /// Call it with whole lists (it is linear in `subjects` each time).
    mutating func addSubjects(_ more: [SchoolSubject]) {
        var known = Set(subjects.map(\.externalID))
        subjects += more.filter { known.insert($0.externalID).inserted }
    }

    public var texts: [LocalizedText] {
        (leftOut > 0 ? [LocalizedText(key: MAISStudentReader.leftOutKey, args: [.integer(leftOut)])] : [])
            + (withoutLetter > 0 ? [LocalizedText(key: MAISStudentReader.withoutLetterKey, args: [.integer(withoutLetter)])] : [])
            + (waiting > 0 ? [LocalizedText(key: MAISStudentReader.waitingKey, args: [.integer(waiting)])] : [])
    }
}
