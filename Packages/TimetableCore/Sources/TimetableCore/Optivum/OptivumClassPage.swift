import Foundation

/// A class page (`plany/o<n>.html`): the class name, a table of days × periods (`td.nr` number, `td.g` "8:00- 8:45", `td.l`
/// lessons), "Obowiązuje od: …" and "wygenerowano …". A cell holds no lesson (`&nbsp;`), one, or several split by `<br>`;
/// a lesson is `<span class="p">subject[-1/2]</span>`, the teacher `.n` and the room `.s` as `<a>` or `<span>`, a group mark
/// after the subject ("-2/4", "-r"), a code of a group across classes (`<span class="p">#w07</span>`), or plain text ("koło matematyczne").
public struct OptivumClassPage: Hashable, Sendable {
    static let maxRows = 60
    static let maxCells = 1_000
    static let maxLessonsPerCell = 16

    public struct Row: Hashable, Sendable {
        /// What the school calls the period ("0", "1").
        public var label: String
        /// `nil` when the row's times cannot be read.
        public var start: LocalTime?
        public var end: LocalTime?
    }

    public struct Lesson: Hashable, Sendable {
        /// The subject as written ("j.niemiecki", "wf dz."), or a plain-text cell as it is.
        public var subject: String
        /// The group mark ("1/2", "r"); else the code of a group across classes ("#w07"); `nil` = the whole class.
        public var group: String?
        /// The code of a group across classes ("#e01"), also when the lesson has a group mark.
        public var code: String?
        /// Usually the teacher's code ("Qa").
        public var teacher: String?
        public var room: String?
    }

    public struct Cell: Hashable, Sendable {
        public var weekday: Weekday
        /// Index into `rows`.
        public var row: Int
        /// Rows covered (a merged cell).
        public var span: Int
        public var lessons: [Lesson]
    }

    /// The name on the page ("2A").
    public var className: String
    public var days: [Weekday]
    public var rows: [Row]
    /// Only cells with lessons.
    public var cells: [Cell]
    /// "Obowiązuje od" as a date, and as written ("3 lutego 2027 zaktualizowany"). Can be years wrong: show it, never date
    /// lessons by it.
    public var validFrom: LocalDate?
    public var validityText: String?
    /// "wygenerowano 29.01.2027".
    public var generated: LocalDate?
    /// Lesson parts without a subject, left out.
    public var unreadable: Int

    /// Polish day names (folded), as the header writes them.
    static let weekdays: [String: Weekday] = ["poniedzialek": .monday, "wtorek": .tuesday, "sroda": .wednesday, "czwartek": .thursday,
                                              "piatek": .friday, "sobota": .saturday, "niedziela": .sunday]

    /// Not Optivum's: `notOptivum`. No table, no class name, unknown headers, a day twice or more lesson cells than days:
    /// `unreadable` (a changed page never becomes a guessed timetable). Over a cap: `tooLarge`.
    public init(answer: Data) throws(OptivumError) {
        let html = try OptivumHTML(answer: answer)
        guard html.isOptivum else { throw .notOptivum }
        var index = 0, title: String?, heading: String?, tableStart: Int?
        while tableStart == nil, let tag = html.tag(from: index) {
            index = tag.range.upperBound
            guard !tag.closing else { continue }
            let kind = html.attribute("class", of: tag)?.lowercased()
            if tag.name == "title", let end = html.tag(from: index) {
                title = html.text(index..<end.range.lowerBound)
            } else if tag.name == "span", kind == "tytulnapis", let end = html.tag(from: index) {
                heading = html.text(index..<end.range.lowerBound)
            } else if tag.name == "table", kind?.split(separator: " ").contains("tabela") == true {
                tableStart = index
            }
        }
        // "Plan lekcji oddziału - 2A" when the heading is missing.
        let fromTitle = title.flatMap { title in title.range(of: " - ").map { String(title[$0.upperBound...]) } }
        guard let name = (heading ?? fromTitle).map(ICSExpansion.clean), !name.isEmpty, let tableStart else { throw .unreadable }
        className = name

        // The table, row by row. A cell ends at the next cell, row or table tag: a missing "</td>" changes nothing.
        struct RawCell { var tag: String; var kind: String; var columns: Int; var rows: Int; var content: Range<Int> }
        var rawRows: [[RawCell]] = [], row: [RawCell]?, cell: RawCell?, depth = 1, cellCount = 0
        index = tableStart
        func endCell(at position: Int) {
            guard var open = cell else { return }
            open.content = open.content.lowerBound..<max(open.content.lowerBound, position)
            if row == nil { row = [] }
            row!.append(open)
            cell = nil
        }
        func endRow(at position: Int) throws(OptivumError) {
            endCell(at: position)
            if let open = row {
                guard rawRows.count < Self.maxRows else { throw .tooLarge }
                rawRows.append(open)
            }
            row = nil
        }
        var tableEnd = html.bytes.count
        while let tag = html.tag(from: index) {
            index = tag.range.upperBound
            if tag.name == "table" {
                depth += tag.closing ? -1 : 1
                if depth == 0 { tableEnd = tag.range.lowerBound; break }
                continue
            }
            guard depth == 1 else { continue }
            switch (tag.name, tag.closing) {
            case ("tr", false):
                try endRow(at: tag.range.lowerBound)
                row = []
            case ("tr", true): try endRow(at: tag.range.lowerBound)
            case ("td", false), ("th", false):
                endCell(at: tag.range.lowerBound)
                cellCount += 1
                guard cellCount <= Self.maxCells else { throw .tooLarge }
                // A merged cell covers at most a week of days and the rows allowed.
                func span(_ name: String, _ limit: Int) -> Int {
                    html.attribute(name, of: tag).flatMap { Int($0.trimmingCharacters(in: .whitespaces)) }.map { min(max($0, 1), limit) } ?? 1
                }
                cell = RawCell(tag: tag.name, kind: html.attribute("class", of: tag)?.lowercased() ?? "", columns: span("colspan", 7),
                               rows: span("rowspan", Self.maxRows), content: tag.range.upperBound..<tag.range.upperBound)
            case ("td", true), ("th", true): endCell(at: tag.range.lowerBound)
            default: break
            }
        }
        try endRow(at: tableEnd)

        // Header: "Nr", "Godz", then the days.
        // Every cell of the header must be a known heading, so a lesson cell in it is `unreadable`, never dropped.
        guard let headerIndex = rawRows.firstIndex(where: { $0.contains { $0.tag == "th" } }) else { throw .unreadable }
        let header = rawRows[headerIndex]
        var days: [Weekday] = []
        for th in header {
            let text = ImportText.fold(html.text(th.content))
            if text == "nr" || text == "godz" || text == "godz." { continue }
            guard let day = Self.weekdays[text], !days.contains(day) else { throw .unreadable }
            days.append(day)
        }
        guard !days.isEmpty else { throw .unreadable }
        self.days = days

        var rows: [Row] = [], cells: [Cell] = [], unreadable = 0, lessonCount = 0
        var busy = [Int](repeating: 0, count: days.count) // rows still covered by a merged cell above, per day
        // Every row but the header is read, also one with a `th` in it (a period label written as `th`): its lessons count.
        for (position, raw) in rawRows.enumerated() where position != headerIndex {
            let label = raw.first { $0.kind == "nr" }.map { html.text($0.content) } ?? ""
            let times = raw.first { $0.kind == "g" }.map { html.text($0.content).split(separator: "-", omittingEmptySubsequences: false) }
            let start = times.flatMap { $0.count == 2 ? Self.time($0[0]) : nil }, end = times.flatMap { $0.count == 2 ? Self.time($0[1]) : nil }
            // A later row with a `th` is read only when its times give the period; else its lessons make the page `unreadable`.
            let known = !raw.contains { $0.tag == "th" } || (start.map { start in end.map { start < $0 } ?? false } ?? false)
            let rowIndex = rows.count
            rows.append(Row(label: label, start: start, end: end))
            var column = 0
            for raw in raw where raw.kind == "l" {
                while column < days.count, busy[column] > 0 { column += 1 }
                guard column < days.count else { throw .unreadable }
                let lessons = try Self.lessons(html, raw.content, unreadable: &unreadable)
                guard lessons.isEmpty || known else { throw .unreadable }
                for covered in column..<min(column + raw.columns, days.count) {
                    busy[covered] = raw.rows
                    guard !lessons.isEmpty else { continue }
                    lessonCount += lessons.count
                    guard lessonCount <= ShareLimits.maxLessons else { throw .tooLarge }
                    cells.append(Cell(weekday: days[covered], row: rowIndex, span: raw.rows, lessons: lessons))
                }
                column += raw.columns
            }
            busy = busy.map { max($0 - 1, 0) }
        }
        self.rows = rows
        self.cells = cells

        // Footer dates, after the table: the text up to the next tag.
        let footer = tableEnd < html.bytes.count ? String(decoding: html.bytes[tableEnd...].prefix(64 * 1024), as: UTF8.self) : ""
        func text(after marker: String) -> String? {
            guard let found = footer.range(of: marker, options: .caseInsensitive) else { return nil }
            let text = ICSExpansion.clean(SchoolHTML.text(footer[found.upperBound...].prefix(200).prefix { $0 != "<" }))
            let value = String(text.drop { $0 == ":" || $0 == " " })
            return value.isEmpty ? nil : value
        }
        validityText = text(after: "Obowiązuje od")
        validFrom = validityText.flatMap(Self.date)
        generated = text(after: "wygenerowano").flatMap(Self.date)
        self.unreadable = unreadable
    }

    /// The lessons of one cell: parts split by `<br>`; in a part, spans and links of class p (subject, or a "#" code), n
    /// (teacher) and s (room) in order, and the text between them (a group mark right after the subject). A part without any of
    /// them is a plain-text lesson; a part with a teacher, room or code but no subject before it is counted in `unreadable`.
    static func lessons(_ html: OptivumHTML, _ range: Range<Int>, unreadable: inout Int) throws(OptivumError) -> [Lesson] {
        struct Piece { var kind: Character?; var element: Int; var text: String }
        // Open spans and links; deeper than 64 only counted (`overflow`), so every close still matches its open.
        var parts: [[Piece]] = [[]], stack: [(kind: Character?, element: Int)] = [], overflow = 0, elements = 0, index = range.lowerBound
        func add(_ text: Range<Int>) {
            guard !text.isEmpty else { return }
            let owner = stack.last { $0.kind != nil }
            let element = owner?.element ?? -1, raw = String(decoding: html.bytes[text], as: UTF8.self)
            let last = parts.count - 1
            if let piece = parts[last].last, piece.element == element {
                parts[last][parts[last].count - 1].text += raw
            } else {
                parts[last].append(Piece(kind: owner?.kind, element: element, text: raw))
            }
        }
        while let tag = html.tag(from: index, to: range.upperBound) {
            add(index..<tag.range.lowerBound)
            index = tag.range.upperBound
            switch (tag.name, tag.closing) {
            case ("br", _):
                parts.append([])
                guard parts.count <= maxLessonsPerCell else { throw .tooLarge }
            case ("span", false), ("a", false):
                let kind = html.attribute("class", of: tag)?.lowercased()
                elements += 1
                if stack.count < 64 { stack.append((kind.flatMap { ["p", "n", "s"].contains($0) ? $0.first : nil }, elements)) } else { overflow += 1 }
            case ("span", true), ("a", true):
                if overflow > 0 { overflow -= 1 } else if !stack.isEmpty { stack.removeLast() }
            default: break
            }
        }
        add(index..<range.upperBound)

        var lessons: [Lesson] = []
        for part in parts {
            var pieces = part.map { ($0.kind, ICSExpansion.clean(SchoolHTML.text(Substring($0.text)))) }.filter { !$0.1.isEmpty }
            guard !pieces.isEmpty else { continue }
            if !pieces.contains(where: { $0.0 != nil }) { pieces = [("p", pieces.map(\.1).joined(separator: " "))] }
            var current: Lesson?, orphan = false, found: [Lesson] = []
            for (kind, text) in pieces {
                switch kind {
                case "p" where text.hasPrefix("#"):
                    guard current != nil else { orphan = true; continue }
                    current!.code = text
                    if current!.group == nil { current!.group = text }
                case "p":
                    if let done = current { found.append(done) }
                    let (subject, group) = Self.splitGroup(text)
                    current = Lesson(subject: subject, group: group)
                case "n", "s":
                    guard current != nil else { orphan = true; continue }
                    if kind == "n" { current!.teacher = text } else { current!.room = text }
                default:
                    // "-2/4" right after the subject, outside its span.
                    guard text.hasPrefix("-"), var lesson = current, lesson.teacher == nil, lesson.room == nil, lesson.code == nil,
                          lesson.group == nil, let mark = text.dropFirst().split(separator: " ").first else { continue }
                    lesson.group = String(mark)
                    current = lesson
                }
            }
            if let done = current { found.append(done) }
            if orphan || found.isEmpty { unreadable += 1 }
            lessons += found
            guard lessons.count <= maxLessonsPerCell else { throw .tooLarge }
        }
        return lessons
    }

    /// "j.niemiecki-1/2" → ("j.niemiecki", "1/2"); only a mark of two numbers is split off (subject names have hyphens).
    static func splitGroup(_ text: String) -> (String, String?) {
        guard let dash = text.lastIndex(of: "-") else { return (text, nil) }
        let mark = text[text.index(after: dash)...], parts = mark.split(separator: "/", omittingEmptySubsequences: false)
        let subject = text[..<dash].trimmingCharacters(in: .whitespaces)
        guard parts.count == 2, parts.allSatisfy({ (1...3).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }), !subject.isEmpty
        else { return (text, nil) }
        return (subject, String(mark))
    }

    /// " 7:10", "8:00".
    static func time(_ text: Substring) -> LocalTime? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, parts.allSatisfy({ (1...2).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let hour = Int(parts[0]), let minute = Int(parts[1]) else { return nil }
        return LocalTime(hour: hour, minute: minute)
    }

    static let months = ["stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca", "lipca", "sierpnia", "wrzesnia", "pazdziernika",
                         "listopada", "grudnia"]

    /// "1.02.2027 r.", "3 lutego 2027 zaktualizowany": the first date in the text.
    static func date(_ text: String) -> LocalDate? {
        let words = ImportText.fold(text).split(whereSeparator: { $0 == " " || $0 == "," }).map(String.init)
        for (position, word) in words.enumerated() {
            let numbers = word.split(separator: ".", omittingEmptySubsequences: true)
            if numbers.count == 3, numbers[2].count == 4, let day = Int(numbers[0]), let month = Int(numbers[1]), let year = Int(numbers[2]) {
                return LocalDate(year: year, month: month, day: day)
            }
            if position + 2 < words.count, let day = Int(word), let month = months.firstIndex(of: words[position + 1]),
               words[position + 2].count == 4, let year = Int(words[position + 2]) {
                return LocalDate(year: year, month: month + 1, day: day)
            }
        }
        return nil
    }
}
