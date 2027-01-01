import Foundation

// Readers of the signed-in MAIS pages (normal layout, Slovak; structure seen 2027-01-01, SCHOOL_SYNC_MAIS §2). Tables are found
// by their header texts, never by position alone; a page without them is `pageChanged`, never an empty answer.

/// A subject row of "Moje predmety".
struct MAISGradeRow: Hashable, Sendable {
    /// The term's `oarksId` (or the page heading when there is no picker).
    var term: String
    var subject: SchoolSubject
    /// Credits × 100.
    var credits: Int?
    /// "B" of "B (1.5)" in CH; `nil` = no letter grade.
    var letter: String?
    var value: Int?
    /// A result without a letter: passed ("Absolvoval úspešne" icon, CH empty) or a CH that is no letter.
    var withoutLetter: Bool
    /// Completed without a letter ("Absolvoval úspešne" icon, "Z"): the credits are earned.
    var completed = false
    /// From `ukazHodnotenie(N)`.
    var detailID: String?

    var prefix: String { subject.externalID + "|term:" + term }
    var finalID: String { prefix + "|final" }
}

struct MAISGradesPage: Sendable {
    var term: String
    /// The other `oarksId` values of the term picker, in its order.
    var otherTerms: [String]
    var termForm: HTML.Form?
    var rows: [MAISGradeRow]
    var leftOut: Int
}

/// "Priebežné hodnotenie" and "Záverečné hodnotenie" of one subject.
struct MAISGradeDetail: Hashable, Sendable {
    struct Entry: Hashable, Sendable {
        var number: String
        var name: String
        var letter: String
        var value: Int
        var date: LocalDate?
    }

    var finals: [Entry] = []
    var partials: [Entry] = []
    /// Partial results that are no letter (points).
    var leftOut = 0
}

public enum MAISStudentReader {
    static let leftOutKey = "mais.notice.leftOut"
    static let withoutLetterKey = "mais.notice.withoutLetter"
    static let waitingKey = "mais.notice.waiting"
    static let gradeGrid = "basic_grid"

    // MARK: Owner

    static func words(_ text: String) -> [String] {
        ImportText.fold(text).split(whereSeparator: { !$0.isLetter && !$0.isNumber }).map(String.init)
    }

    /// The words of a name without academic titles ("Bc.", "PhD."), which change when a student graduates.
    static func nameWords(_ text: String) -> [String] {
        words(text).filter { !ImportVocabulary.teacherTitles.contains($0) }
    }

    /// `shown` contains the owner's name as whole words, in either order ("Bc. Novák Ján"); at least two words.
    static func isOwner(_ shown: String, _ owner: String) -> Bool {
        let parts = nameWords(owner), page = " " + nameWords(shown).joined(separator: " ") + " "
        guard parts.count >= 2 else { return false }
        return [parts, parts.reversed()].contains { page.contains(" " + $0.joined(separator: " ") + " ") }
    }

    /// The name in `#loggedIn strong`, for the student to confirm when connecting.
    public static func owner(fromPage data: Data) -> String? {
        HTML.tokens(data).flatMap(loggedIn)
    }

    static func loggedIn(_ tokens: [HTML.Token]) -> String? {
        HTML.firstText(tokens, inner: "strong") { $0.attributes["id"] == "loggedIn" }
    }

    /// The page's tokens when `#loggedIn strong` names the owner; `marker` must be in the page (e.g. the export's address).
    static func ownersPage(_ data: Data, owner: String, needs marker: String? = nil) throws(MAISError) -> [HTML.Token] {
        guard let tokens = HTML.tokens(data) else { throw .tooLarge }
        guard let shown = loggedIn(tokens) else {
            let text = ImportText.fold(tokens.compactMap { if case .text(let text) = $0 { text } else { nil } }.joined(separator: " "))
            throw ["udrzb", "odstavk", "maintenance"].contains(where: text.contains) ? .maintenance : .pageChanged
        }
        guard isOwner(shown, owner) else { throw .notYourData }
        if let marker, data.range(of: Data(marker.utf8)) == nil { throw .pageChanged }
        return tokens
    }

    /// The `smi` of the menu link to `page` ("mojeStudium.mais?smi=12").
    static func menuValue(_ tokens: [HTML.Token], page: MAISStudentPage) -> String? {
        for href in HTML.links(tokens) {
            let parts = href.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            let path = parts[0].split(separator: ";", maxSplits: 1).first.map(String.init) ?? ""
            guard parts.count == 2, path == page.rawValue || path.hasSuffix("/" + page.rawValue) else { continue }
            for item in parts[1].split(separator: "&") where item.hasPrefix("smi=") {
                let value = item.dropFirst(4)
                if (1...12).contains(value.count), value.allSatisfy({ $0.isASCII && $0.isNumber }) { return String(value) }
            }
        }
        return nil
    }

    // MARK: Grades

    static func header(_ row: HTML.GridRow) -> [String] {
        row.cells.map { ImportText.fold($0.text).trimmingCharacters(in: CharacterSet(charactersIn: ".:* ")) }
    }

    /// "Moje predmety": the `basic_grid` with the headers Predmet, Kr. and CH.
    static func gradesPage(_ data: Data, owner: String) throws(MAISError) -> MAISGradesPage {
        let tokens = try ownersPage(data, owner: owner)
        guard let grids = HTML.grids(tokens, className: gradeGrid) else { throw .tooLarge }
        var found: (grid: [HTML.GridRow], index: Int, subject: Int, credits: Int, final: Int)?
        for grid in grids where found == nil {
            for (index, row) in grid.enumerated() {
                let names = header(row)
                if let subject = names.firstIndex(of: "predmet"), let credits = names.firstIndex(of: "kr"), let final = names.firstIndex(of: "ch") {
                    found = (grid, index, subject, credits, final)
                    break
                }
            }
        }
        guard let found else { throw .pageChanged }
        let forms = HTML.forms(tokens)
        let form = forms.first { $0.id == "obdobieForm" && $0.select("oarksId") != nil } ?? forms.first { $0.select("oarksId") != nil }
        let options = (form?.select("oarksId")?.options ?? []).filter { !$0.value.trimmingCharacters(in: .whitespaces).isEmpty }
        let selected = options.first(where: \.isSelected)?.value ?? options.first?.value
        guard let term = selected ?? HTML.firstText(tokens, where: { $0.name == "h2" }).map(ImportText.fold) else { throw .pageChanged }
        var page = MAISGradesPage(term: term, otherTerms: recent(options.map { ($0.value, $0.label) }, besides: term), termForm: form,
                                  rows: [], leftOut: 0)
        let needed = max(found.subject, found.credits, found.final)
        for row in found.grid[(found.index + 1)...] where !row.isHeader && row.cells.count > needed {
            // A row naming a group of subjects ("Povinné predmety") is one wide cell.
            guard row.cells[found.subject].span == 1, let subject = subject(row.cells[found.subject].text) else { continue }
            let credits = SchoolNumber.double(row.cells[found.credits].text.replacingOccurrences(of: ",", with: "."))
                .flatMap { SchoolNumber.rounded(min(max($0, 0), 1000) * 100) }
            let final = row.cells[found.final].text
            let value = gradeValue(final)
            // "Neprospel" is also the title of an empty cell: only the letter counts, never a title.
            let passed = row.cells.flatMap(\.images).contains { $0.lowercased().contains("icon-pr_stud_abs") }
            page.rows.append(MAISGradeRow(term: term, subject: subject, credits: credits,
                                          letter: value == nil ? nil : letter(final), value: value,
                                          withoutLetter: value == nil && (!final.isEmpty || passed),
                                          detailID: row.onclicks.lazy.compactMap(detailID).first))
            page.rows[page.rows.count - 1].completed = value == nil && (passed || ["z", "zapocitane", "absolvoval", "absolvoval uspesne"].contains(ImportText.fold(final)))
        }
        return page
    }

    /// The other terms of the picker, most recent first: by "2026/2027 ZS"-like labels when every label has a year (ZS before LS
    /// of the same year), else by their distance from `term` in the picker (either order of the picker).
    static func recent(_ options: [(value: String, label: String)], besides term: String) -> [String] {
        func rank(_ label: String) -> Int? {
            let words = ImportText.fold(label).split(whereSeparator: { !$0.isLetter && !$0.isNumber }).map(String.init)
            guard let year = words.first(where: { $0.count == 4 && $0.allSatisfy(\.isNumber) }).flatMap({ Int($0) }) else { return nil }
            return year * 2 + (words.contains { $0 == "ls" || $0.hasPrefix("letn") || $0 == "summer" } ? 1 : 0)
        }
        let others = options.enumerated().filter { $0.element.value != term }
        let ranks = options.map { rank($0.label) }
        if ranks.allSatisfy({ $0 != nil }) {
            return others.sorted { (ranks[$0.offset]!, -$0.offset) > (ranks[$1.offset]!, -$1.offset) }.map(\.element.value)
        }
        let at = options.firstIndex { $0.value == term } ?? 0
        return others.sorted { (abs($0.offset - at), $0.offset) < (abs($1.offset - at), $1.offset) }.map(\.element.value)
    }

    /// The term part of a grade ID ("code:X|term:5001|final" → "5001").
    static func term(of externalID: String) -> String? {
        guard let start = externalID.range(of: "|term:") else { return nil }
        return String(externalID[start.upperBound...].prefix { $0 != "|" })
    }

    /// "(KX) Algebra 1 (KX/ALG1/21)" → code "KX/ALG1/21", name "Algebra 1"; the department in front is left out.
    static func subject(_ text: String) -> SchoolSubject? {
        var rest = Substring(text.trimmingCharacters(in: .whitespaces))
        if rest.hasPrefix("("), let close = rest.firstIndex(of: ")") { rest = rest[rest.index(after: close)...] }
        rest = Substring(rest.trimmingCharacters(in: .whitespaces))
        var name = String(rest), code: String?
        if rest.hasSuffix(")"), let open = rest.lastIndex(of: "("), open > rest.startIndex {
            let inner = rest[rest.index(after: open)..<rest.index(before: rest.endIndex)].trimmingCharacters(in: .whitespaces)
            if !inner.isEmpty {
                code = inner
                name = rest[..<open].trimmingCharacters(in: .whitespaces)
            }
        }
        if name.isEmpty { name = code ?? "" }
        guard !name.isEmpty else { return nil }
        // The same ID as the calendars' (`ICSSchoolCalendar.subjectID`), so exams and grades share the subject.
        return SchoolSubject(externalID: code.map { "code:" + $0 } ?? "name:" + ImportText.fold(name), name: name)
    }

    /// "ukazHodnotenie(123)" → "123".
    static func detailID(_ onclick: String) -> String? {
        guard let start = onclick.range(of: "ukazHodnotenie(") else { return nil }
        let digits = onclick[start.upperBound...].prefix { $0.isASCII && $0.isNumber }
        guard (1...12).contains(digits.count), onclick[start.upperBound...].dropFirst(digits.count).first == ")" else { return nil }
        return String(digits)
    }

    /// The detail page. `nil` when it has no grade tables (the grade then keeps its known date). The page may be shown without
    /// the signed-in bar; when it has one, it must be the owner's.
    static func detail(_ data: Data, owner: String) throws(MAISError) -> MAISGradeDetail? {
        guard let tokens = HTML.tokens(data) else { throw .tooLarge }
        if let shown = loggedIn(tokens), !isOwner(shown, owner) { throw .notYourData }
        guard let grids = HTML.grids(tokens, className: gradeGrid) else { throw .tooLarge }
        var detail = MAISGradeDetail(), isRead = false
        for grid in grids {
            guard let index = grid.firstIndex(where: { header($0).contains("hodn") && header($0).contains("datum") }) else { continue }
            isRead = true
            let names = header(grid[index])
            func column(_ name: String) -> Int? { names.firstIndex(of: name) }
            let isFinal = column("typ terminu") != nil
            for row in grid[(index + 1)...] where !row.isHeader {
                func cell(_ name: String) -> String { column(name).flatMap { $0 < row.cells.count ? row.cells[$0].text : nil } ?? "" }
                let text = cell("hodn")
                guard !text.isEmpty else { continue }
                guard let value = gradeValue(text) else {
                    if !isFinal { detail.leftOut += 1 }
                    continue
                }
                let entry = MAISGradeDetail.Entry(number: cell("p.c"), name: cell("nazov"), letter: letter(text), value: value, date: date(cell("datum")))
                if isFinal { detail.finals.append(entry) } else { detail.partials.append(entry) }
            }
        }
        return isRead ? detail : nil
    }

    /// Final grade per graded row: date and partial grades from its detail; without one the known date (or today) and the known
    /// partial grades. IDs: subject + term + kind (+ number or date for partial grades).
    /// `deferred`: rows over the detail cap; their known grades stay as they were, a new one waits for the next run.
    static func result(rows: [MAISGradeRow], details: [Int: MAISGradeDetail], deferred: Set<Int> = [], previous: [SchoolGrade],
                       today: LocalDate) -> MAISStudentResult {
        var result = MAISStudentResult()
        let old = Dictionary(previous.map { ($0.externalID, $0) }, uniquingKeysWith: { first, _ in first })
        // Known grades by row ("subject|term:T"): final and partial ones, in their order.
        var known: [String: [SchoolGrade]] = [:], partials: [String: [SchoolGrade]] = [:]
        for grade in previous {
            for marker in ["|final", "|partial|"] {
                guard let cut = grade.externalID.range(of: marker) else { continue }
                let prefix = String(grade.externalID[..<cut.lowerBound])
                known[prefix, default: []].append(grade)
                if marker == "|partial|" { partials[prefix, default: []].append(grade) }
                break
            }
        }
        var subjects: [SchoolSubject] = [], seen: Set<String> = []
        var credits: [String: SubjectCredits] = [:]
        var ids: [String: Int] = [:]
        func add(_ grade: SchoolGrade) {
            var grade = grade
            ids[grade.externalID, default: 0] += 1
            if let count = ids[grade.externalID], count > 1 { grade.externalID += "#\(count)" }
            result.grades.append(grade)
        }
        for (index, row) in rows.enumerated() {
            if seen.insert(row.subject.externalID).inserted { subjects.append(row.subject) }
            if row.withoutLetter { result.withoutLetter += 1 }
            if let hundredths = row.credits, SubjectCredits.range.contains(hundredths) {
                // A letter A…E or a completion earns them, FX or no result does not. A subject repeated in a later term is one
                // subject: earned once a row earned it (with that row's credits), else the first row's (the most recent term).
                let earned = row.completed || (row.value != nil && row.letter != "FX")
                if credits[row.subject.externalID].map({ earned && !$0.earned }) ?? true {
                    credits[row.subject.externalID] = SubjectCredits(hundredths: hundredths, earned: earned)
                }
            }
            guard let value = row.value, let letter = row.letter else { continue }
            if deferred.contains(index) {
                result.waiting += 1
                known[row.prefix, default: []].forEach(add)
                continue
            }
            let weight = min(Grade.weightRange.upperBound, max(Grade.weightRange.lowerBound, row.credits ?? 100))
            guard let detail = details[index] else {
                add(SchoolGrade(externalID: row.finalID, subjectID: row.subject.externalID, title: letter, valueHundredths: value,
                                weightHundredths: weight, date: old[row.finalID]?.date ?? today))
                partials[row.prefix, default: []].forEach(add)
                continue
            }
            // The attempt that gave the final letter (a retake after FX), the latest one when several did.
            let final = (detail.finals.filter { $0.letter == letter }.isEmpty ? detail.finals : detail.finals.filter { $0.letter == letter })
                .max { ($0.date ?? .earliest) < ($1.date ?? .earliest) }
            let date = final?.date ?? old[row.finalID]?.date ?? today
            add(SchoolGrade(externalID: row.finalID, subjectID: row.subject.externalID, title: letter, valueHundredths: value,
                            weightHundredths: weight, date: date))
            for (number, entry) in detail.partials.enumerated() {
                let key = entry.number.allSatisfy(\.isNumber) && !entry.number.isEmpty ? entry.number : entry.date?.isoString ?? "n\(number + 1)"
                // Partial grades weigh the least, so inside the subject its final grade decides.
                add(SchoolGrade(externalID: row.prefix + "|partial|" + key, subjectID: row.subject.externalID,
                                title: entry.name.isEmpty ? entry.letter : entry.letter + " · " + entry.name, valueHundredths: entry.value,
                                weightHundredths: Grade.weightRange.lowerBound, date: entry.date ?? date))
            }
        }
        result.subjects = subjects.map { subject in
            var subject = subject
            subject.credits = credits[subject.externalID]
            return subject
        }
        return result
    }

    // MARK: Exams

    /// The "Export do iCal" of "Moje termíny": every event is a date the student is signed up for, so every one is an exam
    /// (kind from CATEGORIES or SUMMARY, else a final exam), never a lesson. An empty calendar is "no exams".
    static func examCalendar(_ data: Data, today: LocalDate) throws(MAISError)
        -> (exams: [SchoolExam], subjects: [SchoolSubject], range: LocalDateRange, leftOut: Int, complete: Bool) {
        guard !data.isEmpty else { throw .emptyAnswer }
        guard MAISCalendar.isCalendar(data) else { throw .notACalendar }
        let range = LocalDateRange(start: today, end: ICSImport.period(today: today).end)
        do {
            let calendar = try ICSSchoolCalendar.read(data) { text in
                guard var info = MAISCalendar.describe(text) else { return nil }
                info.exam = ICSSchoolText.examKind(text.categories) ?? info.exam ?? .final
                info.lessonType = nil
                return info
            }
            let unread = calendar.infos.filter { $0 == nil }.count
            guard calendar.eventCount > unread else { return ([], [], range, unread, unread == 0) }
            let read = try calendar.snapshot(source: "mais", scope: "", name: "", group: nil, timeZone: MAISCalendar.timeZone,
                                             today: today, window: range)
            // Events the expansion left out (no name, start or length, all day, over midnight) were not read either.
            let skipped = read.notices.reduce(0) { sum, notice in
                switch notice {
                case .unreadable(let count), .allDay(let count), .overMidnight(let count): sum + count
                default: sum
                }
            }
            let leftOut = max(unread, skipped)
            return (read.snapshot.exams?.items ?? [], read.snapshot.subjects, range, leftOut, leftOut == 0)
        } catch {
            throw MAISCalendar.map(error)
        }
    }

    // MARK: Values

    /// Slovak ECTS letters as Tabula grades (owner decision M-1): A=1 … E=3, FX=4, in hundredths. "B (1.5)" → 150.
    public static func gradeValue(_ text: String) -> Int? {
        ["A": 100, "B": 150, "C": 200, "D": 250, "E": 300, "FX": 400][letter(text)]
    }

    static func letter(_ text: String) -> String {
        text.split(whereSeparator: { $0 == " " || $0 == "(" || $0 == "-" || $0 == "," }).first.map { $0.uppercased() } ?? ""
    }

    /// "15.01.2027", "15. 1. 2027", "2027-01-15", also with a time after it; only years 2000…2100 ("00. 00. 0000" is none).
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
}
