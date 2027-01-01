import Foundation

// After sign-in (SCHOOL_SYNC_MAIS §2): read-only requests to a fixed list of student pages, sign-out detection, and table readers
// that find columns by their header names. The real grade and exam pages are not known yet (the owner's test,
// docs/checklists/MAIS_OWNER_TEST.md); until their addresses are added to `MAISStudentPage`, asking for them is `notSupportedYet`.
// The readers are tested on hand-made pages only. "Prihlás" / "Odhlás" change real exam registrations: never on the list.

/// A student page Tabula may read. Only these exact paths under the university's `student` address, only GET, no query.
public enum MAISStudentPage: String, CaseIterable, Sendable {
    /// The start page after sign-in (seen on the sign-in pages of TUKE, Prešov, Trnava).
    case home = "home.mais"
}

/// What the app may want from the student pages.
public enum MAISStudentData: String, CaseIterable, Sendable {
    case grades, exams, subjects

    /// The page that holds it; `nil` until the owner's test shows which one.
    public var page: MAISStudentPage? { nil }
}

public struct MAISStudentAccess: Sendable {
    public let university: MAISUniversity

    public init(university: MAISUniversity) {
        self.university = university
    }

    /// The request for `page`, checked.
    public func request(_ page: MAISStudentPage) throws(MAISError) -> MAISRequest {
        guard let student = university.student else { throw .notSupportedYet }
        let request = MAISRequest.get(student.appendingPathComponent(page.rawValue))
        try check(request)
        return request
    }

    /// The request for `data`: `notSupportedYet` while its page is unknown.
    public func request(_ data: MAISStudentData) throws(MAISError) -> MAISRequest {
        guard let page = data.page else { throw .notSupportedYet }
        return try request(page)
    }

    /// Refuses everything but a GET of a listed page; the transport calls it before every request and every redirect.
    public func check(_ request: MAISRequest) throws(MAISError) {
        guard request.method == "GET", request.form.isEmpty, allows(request.url) else { throw .notAllowed }
    }

    public func allows(_ url: URL) -> Bool {
        guard let student = university.student, MAISUniversity.isOnHost(url, of: student),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false), components.query == nil,
              components.fragment == nil else { return false }
        let allowed = Set(MAISStudentPage.allCases.map { student.appendingPathComponent($0.rawValue).path })
        return allowed.contains(components.percentEncodedPath) && !components.percentEncodedPath.contains(";")
    }

    /// Reads a page answer: `sessionExpired` when the sign-in has ended, `notAllowed` when it came from elsewhere.
    public func check(_ response: MAISResponse) throws(MAISError) {
        guard MAISUniversity.isOnHost(response.url, of: university.student) else { throw .notAllowed }
        if Self.isSignedOut(response) { throw .sessionExpired }
        guard (200..<300).contains(response.status) else { throw .unavailable }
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

/// Grades, exams and subjects read from student pages.
public struct MAISStudentResult: Hashable, Sendable {
    public var subjects: [SchoolSubject]
    public var grades: [SchoolGrade]
    public var exams: [SchoolExam]
    /// Rows that had a value but could not be read (a grade that is not A–FX, a missing date).
    public var leftOut: Int

    /// For `SchoolSnapshot.grades`: `nil` when the page had none (nothing read, nothing changes), else the grades with the dates
    /// they span, so older ones the page no longer shows (an earlier term) are kept.
    public var gradesPart: SchoolPart<SchoolGrade>? { Self.part(grades, \.date) }
    /// For `SchoolSnapshot.exams`, the same way.
    public var examsPart: SchoolPart<SchoolExam>? { Self.part(exams, \.date) }

    private static func part<Item>(_ items: [Item], _ date: KeyPath<Item, LocalDate>) -> SchoolPart<Item>? {
        guard let first = items.map({ $0[keyPath: date] }).min(), let last = items.map({ $0[keyPath: date] }).max() else { return nil }
        return SchoolPart(items: items, range: LocalDateRange(start: first, end: last))
    }

    public var texts: [LocalizedText] {
        leftOut > 0 ? [LocalizedText(key: MAISStudentReader.leftOutKey, args: [.integer(leftOut)])] : []
    }
}

public enum MAISStudentReader {
    static let leftOutKey = "mais.notice.leftOut"

    enum Column: CaseIterable {
        case subject, code, credits, grade, date, attempt, time, room, type

        /// Header names, folded (no case, no diacritics), Slovak and English.
        var names: [String] {
            switch self {
            case .subject: ["predmet", "nazov predmetu", "nazov", "subject", "course", "course name"]
            case .code: ["kod", "kod predmetu", "skratka", "code", "course code"]
            case .credits: ["kredity", "kredit", "pocet kreditov", "kr", "credits", "ects"]
            case .grade: ["hodnotenie", "znamka", "vysledok", "klasifikacia", "grade", "result", "mark"]
            case .date: ["datum", "datum hodnotenia", "datum skusky", "datum a cas", "termin", "date", "exam date"]
            case .attempt: ["pokus", "attempt"]
            case .time: ["cas", "zaciatok", "time", "start"]
            case .room: ["miestnost", "ucebna", "room", "place", "location"]
            case .type: ["typ", "typ terminu", "druh", "type", "kind"]
            }
        }
    }

    /// Slovak ECTS letters as Tabula grades (owner decision M-1): A=1 … E=3, FX=4, in hundredths.
    public static func gradeValue(_ text: String) -> Int? {
        let letter = text.split(whereSeparator: { $0 == " " || $0 == "(" || $0 == "-" || $0 == "," }).first.map { $0.uppercased() }
        return ["A": 100, "B": 150, "C": 200, "D": 250, "E": 300, "FX": 400][letter ?? ""]
    }

    /// The grades table of a page: a header row with at least subject and grade. `owner` is the connected student's name as the
    /// pages show it (confirmed by the student when connecting); a page that does not show it is refused.
    public static func grades(fromPage data: Data, owner: String) throws(MAISError) -> MAISStudentResult {
        let (rows, columns) = try table(data, required: [.subject, .grade], owner: owner)
        var result = MAISStudentResult(subjects: [], grades: [], exams: [], leftOut: 0)
        var subjects: [String: SchoolSubject] = [:], ids: [String: Int] = [:]
        for row in rows {
            func cell(_ column: Column) -> String { columns[column].flatMap { $0 < row.count ? row[$0] : nil } ?? "" }
            let gradeText = cell(.grade), name = cell(.subject)
            guard !gradeText.isEmpty, !name.isEmpty else { continue }
            guard let value = gradeValue(gradeText), let date = date(cell(.date)) else {
                result.leftOut += 1
                continue
            }
            let subject = subjectFor(name: name, code: cell(.code))
            subjects[subject.externalID] = subjects[subject.externalID] ?? subject
            let credits = SchoolNumber.double(cell(.credits).replacingOccurrences(of: ",", with: ".")).flatMap { SchoolNumber.rounded(min(max($0, 0), 1000) * 100) }
            var id = [subject.externalID, date.isoString, cell(.attempt)].joined(separator: "|")
            ids[id, default: 0] += 1
            if ids[id]! > 1 { id += "#\(ids[id]!)" }
            result.grades.append(SchoolGrade(externalID: id, subjectID: subject.externalID,
                                             title: String(gradeText.split(separator: " ").first ?? "").uppercased(), valueHundredths: value,
                                             weightHundredths: min(Grade.weightRange.upperBound, max(Grade.weightRange.lowerBound, credits ?? 100)),
                                             date: date))
        }
        result.subjects = subjects.values.sorted { ($0.name, $0.externalID) < ($1.name, $1.externalID) }
        return result
    }

    /// The exam dates table of a page: a header row with at least subject and date. The kind comes from a type column when it
    /// names one, else it is a final exam.
    public static func exams(fromPage data: Data, owner: String) throws(MAISError) -> MAISStudentResult {
        let (rows, columns) = try table(data, required: [.subject, .date], owner: owner)
        var result = MAISStudentResult(subjects: [], grades: [], exams: [], leftOut: 0)
        var subjects: [String: SchoolSubject] = [:], seen: Set<String> = []
        for row in rows {
            func cell(_ column: Column) -> String { columns[column].flatMap { $0 < row.count ? row[$0] : nil } ?? "" }
            let name = cell(.subject)
            guard !name.isEmpty else { continue }
            guard let date = date(cell(.date)) else {
                result.leftOut += 1
                continue
            }
            let subject = subjectFor(name: name, code: cell(.code))
            subjects[subject.externalID] = subjects[subject.externalID] ?? subject
            let time = time(cell(.time)) ?? time(cell(.date))
            let id = [subject.externalID, date.isoString, time?.isoString ?? ""].joined(separator: "|")
            guard seen.insert(id).inserted else { continue }
            let type = cell(.type)
            let notes = [time?.isoString, cell(.room).isEmpty ? nil : cell(.room)].compactMap { $0 }
            result.exams.append(SchoolExam(externalID: id, subjectID: subject.externalID, title: type.isEmpty ? name : type,
                                           kind: ICSSchoolText.examKind(type) ?? .final, date: date,
                                           notes: notes.isEmpty ? nil : notes.joined(separator: " · ")))
        }
        result.subjects = subjects.values.sorted { ($0.name, $0.externalID) < ($1.name, $1.externalID) }
        return result
    }

    private static func subjectFor(name: String, code: String) -> SchoolSubject {
        SchoolSubject(externalID: code.isEmpty ? "name:" + ImportText.fold(name) : "code:" + code, name: name)
    }

    /// The rows after the first header row that has `required`, and where each column is.
    static func table(_ data: Data, required: [Column], owner: String) throws(MAISError) -> (rows: [[String]], columns: [Column: Int]) {
        guard let tokens = HTML.tokens(data) else { throw .tooLarge }
        // Whose page it is: the owner's name somewhere in the page text (outside tags), as a whole phrase.
        func words(_ text: String) -> String {
            " " + ImportText.fold(text).split(whereSeparator: { !$0.isLetter && !$0.isNumber }).joined(separator: " ") + " "
        }
        let page = words(tokens.compactMap { token -> String? in if case .text(let text) = token { text } else { nil } }.joined(separator: " "))
        // At least two words (a first name alone could be anybody), in either order ("Ján Novák", "Novák Ján").
        let parts = words(owner).split(separator: " ").map(String.init)
        let phrases = [parts, parts.reversed()].map { " " + $0.joined(separator: " ") + " " }
        guard parts.count >= 2, phrases.contains(where: page.contains) else { throw .notYourData }
        guard let tables = HTML.tables(tokens) else { throw .tooLarge }
        for table in tables {
            for (index, row) in table.enumerated() {
                let columns = header(row)
                guard required.allSatisfy({ columns[$0] != nil }) else { continue }
                // A repeated header row inside the table is not data.
                return (table[(index + 1)...].filter { header($0) != columns }, columns)
            }
        }
        throw .notSupportedYet
    }

    /// Columns of a header row: an exact name first, then a name followed by more words ("Dátum hodnotenia").
    static func header(_ row: [String]) -> [Column: Int] {
        let cells = row.map { ImportText.fold($0).trimmingCharacters(in: CharacterSet(charactersIn: ".:*")) }
        var result: [Column: Int] = [:], used: Set<Int> = []
        for exact in [true, false] {
            for column in Column.allCases where result[column] == nil {
                let found = cells.indices.first { index in
                    !used.contains(index) && column.names.contains { exact ? cells[index] == $0 : cells[index].hasPrefix($0 + " ") }
                }
                if let found {
                    result[column] = found
                    used.insert(found)
                }
            }
        }
        return result
    }

    /// "15.01.2027", "15. 1. 2027", "2027-01-15", also with a time after it; only years 2000…2100 ("15.01.27" is left out).
    static func date(_ text: String) -> LocalDate? {
        let first = text.split(separator: " ").first.map(String.init) ?? ""
        var date = LocalDate(first)
        if date == nil {
            let parts = text.split(whereSeparator: { $0 == "." || $0 == " " }).prefix(3).map { Int($0) }
            guard parts.count == 3, let day = parts[0], let month = parts[1], let year = parts[2] else { return nil }
            date = LocalDate(year: year, month: month, day: day)
        }
        return date.flatMap { (2000...2100).contains($0.year) ? $0 : nil }
    }

    /// The first "H:MM" or "HH:MM" in `text`.
    static func time(_ text: String) -> LocalTime? {
        for word in text.split(whereSeparator: { $0 == " " || $0 == "-" || $0 == "–" }) where word.contains(":") {
            let parts = word.split(separator: ":").prefix(2).map { Int($0) }
            if parts.count == 2, let hour = parts[0], let minute = parts[1], let time = LocalTime(hour: hour, minute: minute) { return time }
        }
        return nil
    }
}
