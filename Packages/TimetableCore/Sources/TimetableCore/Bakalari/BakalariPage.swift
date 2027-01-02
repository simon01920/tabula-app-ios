import Foundation

/// A public timetable page (`/Timetable/Public…`): the school's class list (`<select id="selectedClass">`), the views it offers
/// (`name="options"` radios) and, on a class page, the week in `const timetableData = {…};` (JSON, cut by balanced brackets).
public struct BakalariPage: Hashable, Sendable {
    /// A real page is about 160 kB.
    static let maxBytes = 4 * 1024 * 1024
    static let maxClasses = 2_000

    public struct SchoolClass: Codable, Hashable, Sendable {
        /// Bakaláři's ID, for the address; may change between school years.
        public var id: String
        /// "3.A": what the connection is known by.
        public var name: String

        public init(id: String, name: String) {
            self.id = id
            self.name = name
        }
    }

    public var classes: [SchoolClass]
    /// The class the page shows (`selected` option).
    public var selectedClassID: String?
    /// The views the school offers; `nil` when the page shows no choice.
    public var offeredWeeks: Set<BakalariWeekKind>?
    /// The week of a class page; `nil` when no `kind` was asked.
    public var week: BakalariWeek?

    /// `kind`: the view that was requested (`nil` for the class list). `today` places the dates of Actual (this week) and Next.
    /// A sign-in page is `signInRequired`; a page without a class list is `notPublished` when it is a timetable page, else
    /// `unreadable`.
    public init(answer: Data, kind: BakalariWeekKind? = nil, today: LocalDate) throws(BakalariError) {
        guard answer.count <= Self.maxBytes else { throw .tooLarge }
        let page = String(decoding: answer, as: UTF8.self)
        if Self.hasPasswordField(page) { throw .signInRequired }
        let json = Self.embeddedJSON(page, after: "const timetableData =")
        guard let select = Self.element(page, id: "selectedClass", close: "</select>") else {
            throw json == nil ? .unreadable : .notPublished
        }
        var classes: [SchoolClass] = [], selected: String?
        var rest = select[...]
        while let open = rest.range(of: "<option") {
            guard classes.count < Self.maxClasses else { throw .tooLarge }
            guard let tagEnd = rest[open.upperBound...].firstIndex(of: ">") else { throw .unreadable }
            let tag = rest[open.upperBound..<tagEnd]
            let textEnd = rest[tagEnd...].range(of: "</option>")?.lowerBound ?? rest.endIndex
            let name = ICSExpansion.clean(Self.htmlText(rest[rest.index(after: tagEnd)..<textEnd]))
            if let id = Self.attribute(tag, "value").map({ Self.htmlText($0[...]) }), BakalariRequest.isClassID(id), !name.isEmpty {
                classes.append(SchoolClass(id: id, name: name))
                if tag.contains("selected") { selected = id }
            }
            rest = rest[textEnd...]
        }
        self.classes = classes
        selectedClassID = selected
        var offered = Set<BakalariWeekKind>()
        var search = page[...]
        while let found = search.range(of: "name=\"options\"") {
            let tagEnd = search[found.upperBound...].firstIndex(of: ">") ?? search.endIndex
            if let value = Self.attribute(search[found.upperBound..<tagEnd], "value"), let kind = BakalariWeekKind(rawValue: value) {
                offered.insert(kind)
            }
            search = search[tagEnd...]
        }
        offeredWeeks = offered.isEmpty ? nil : offered
        guard let kind else {
            if classes.isEmpty { throw .notPublished }
            return
        }
        // A class page that marks no class cannot be tied to the asked class: a wrong class would replace the user's lessons.
        guard selected != nil else { throw .unreadable }
        guard let json else { throw .unreadable }
        week = try BakalariWeek(json: json, kind: kind, today: today)
    }

    /// The class the page shows, by name.
    public var selectedClassName: String? { selectedClassID.flatMap { id in classes.first { $0.id == id }?.name } }

    /// The current ID of a class known by name (IDs may change between school years): ask again with it when it differs.
    public func classID(named name: String) -> String? { classes.first { $0.name == name }?.id }

    // MARK: HTML

    /// `type="password"`, `type='password'` or `type=password`, any case and spacing: a sign-in page. One pass over the page.
    static func hasPasswordField(_ page: String) -> Bool {
        let bytes = Array(page.utf8)
        func lower(_ byte: UInt8) -> UInt8 { (65...90).contains(byte) ? byte + 32 : byte }
        func matches(_ word: String, at index: Int) -> Bool {
            let word = Array(word.utf8)
            return index + word.count <= bytes.count && (0..<word.count).allSatisfy { lower(bytes[index + $0]) == word[$0] }
        }
        func spaces(_ index: Int) -> Int {
            var index = index
            while index < bytes.count, bytes[index] == 32 || bytes[index] == 9 || bytes[index] == 10 || bytes[index] == 13 { index += 1 }
            return index
        }
        var index = 0
        while index + 4 <= bytes.count {
            if lower(bytes[index]) == 116, matches("type", at: index) {
                var next = spaces(index + 4)
                if next < bytes.count, bytes[next] == 61 {
                    next = spaces(next + 1)
                    if next < bytes.count, bytes[next] == 34 || bytes[next] == 39 { next += 1 }
                    if matches("password", at: next) { return true }
                }
            }
            index += 1
        }
        return false
    }

    /// The text from the tag with `id="…"` to `close`.
    static func element(_ page: String, id: String, close: String) -> Substring? {
        guard let start = page.range(of: "id=\"\(id)\"") else { return nil }
        let end = page[start.upperBound...].range(of: close)?.lowerBound ?? page.endIndex
        return page[start.upperBound..<end]
    }

    /// The value of `name="…"` inside a tag.
    static func attribute(_ tag: Substring, _ name: String) -> String? {
        guard let start = tag.range(of: name + "=\"") else { return nil }
        let end = tag[start.upperBound...].firstIndex(of: "\"") ?? tag.endIndex
        return String(tag[start.upperBound..<end])
    }

    /// Text with its tags removed and character references ("&#225;", "&amp;") turned into characters.
    static func htmlText(_ html: Substring) -> String {
        var out = "", index = html.startIndex
        while index < html.endIndex {
            let character = html[index]
            if character == "<" {
                // A "<" that never closes ends the text: one pass, never a search per "<".
                guard let end = html[index...].firstIndex(of: ">") else { break }
                out += " "
                index = html.index(after: end)
                continue
            }
            if character == "&", let end = html[index...].prefix(12).firstIndex(of: ";") {
                let name = html[html.index(after: index)..<end]
                let named: [Substring: String] = ["amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": " "]
                var scalar: Unicode.Scalar?
                if name.hasPrefix("#x") || name.hasPrefix("#X") { scalar = UInt32(name.dropFirst(2), radix: 16).flatMap(Unicode.Scalar.init) }
                else if name.hasPrefix("#") { scalar = UInt32(name.dropFirst()).flatMap(Unicode.Scalar.init) }
                if let text = scalar.map({ String(Character($0)) }) ?? named[name] {
                    out += text
                    index = html.index(after: end)
                    continue
                }
            }
            out.append(character)
            index = html.index(after: index)
        }
        return out
    }

    /// The JSON object after `marker`, cut by balanced brackets outside strings (never by searching for "};", which may be in a
    /// value); `nil` when it never closes or nests deeper than `TabulaJSON.maxNestingDepth`.
    static func embeddedJSON(_ page: String, after marker: String) -> Data? {
        guard let found = page.range(of: marker) else { return nil }
        let bytes = Array(page.utf8[found.upperBound...])
        guard let start = bytes.firstIndex(where: { $0 != 32 && $0 != 9 && $0 != 10 && $0 != 13 }), bytes[start] == 123 else { return nil }
        var depth = 0, inString = false, escaped = false
        for index in start..<bytes.count {
            let byte = bytes[index]
            if inString {
                if escaped { escaped = false } else if byte == 92 { escaped = true } else if byte == 34 { inString = false }
                continue
            }
            switch byte {
            case 34: inString = true
            case 123, 91:
                depth += 1
                if depth > TabulaJSON.maxNestingDepth { return nil }
            case 125, 93:
                depth -= 1
                if depth == 0 { return Data(bytes[start...index]) }
            default: break
            }
        }
        return nil
    }
}

/// One week of a class as the page gives it: the bell periods and, per day, its lessons ("atoms").
public struct BakalariWeek: Hashable, Sendable {
    static let maxAtoms = ShareLimits.maxLessons

    public struct Period: Hashable, Sendable {
        /// What the school calls it ("0", "1", even "-1").
        public var caption: String
        public var start: LocalTime
        public var end: LocalTime
    }

    public struct Atom: Hashable, Sendable {
        /// Subject name (`SubjectText`, else the abbreviation); `nil` when the page names none.
        public var subject: String?
        public var subjectShort: String?
        /// Full name, else the abbreviation.
        public var teacher: String?
        public var room: String?
        /// Group names ("A1"); empty = the whole class.
        public var groups: [String]
        /// Week cycles the lesson is in ("L", "S"); empty = every week.
        public var cycles: [String]
        public var start: LocalTime
        public var end: LocalTime
        /// Cancelled or removed this week (`Type` "removed", `InfoChangeCode` 0 or 5).
        public var cancelled: Bool
        public var changed: Bool
    }

    public struct Day: Hashable, Sendable {
        public var weekday: Weekday
        /// `nil` in the permanent week.
        public var date: LocalDate?
        /// A day the school names off ("vánoční prázdniny", "ředitelské volno").
        public var offName: String?
        public var atoms: [Atom]
    }

    public var kind: BakalariWeekKind
    /// Ascending, not overlapping (a period overlapping an earlier one is left out; its lessons keep their own times).
    public var periods: [Period]
    public var days: [Day]
    /// Atoms without valid times or of an unknown type, left out.
    public var unreadable: Int

    struct Raw: Decodable {
        var hours: [RawHour]?
        var days: [RawDay]?
        enum CodingKeys: String, CodingKey { case hours = "Hours", days = "Days" }
    }

    struct RawHour: Decodable {
        var caption: String?, begin: String?, end: String?
        enum CodingKeys: String, CodingKey { case caption = "Caption", begin = "BeginTime", end = "EndTime" }
    }

    struct RawDay: Decodable {
        var abbrev: String?, date: String?, off: Bool?, offName: String?, hours: [RawSlot]?
        enum CodingKeys: String, CodingKey { case abbrev = "DayAbbrev", date = "Date", off = "DayOff", offName = "DayOffName", hours = "Hours" }
    }

    struct RawSlot: Decodable {
        var atoms: [RawAtom]?
        enum CodingKeys: String, CodingKey { case atoms = "Atoms" }
    }

    struct RawAtom: Decodable {
        var type: String?, subject: String?, subjectAbbrev: String?, teacher: String?, teacherAbbrev: String?, room: String?
        var roomFull: String?, groups: String?, cycles: [String]?, begin: String?, end: String?, changed: Bool?, changeCode: Int?
        enum CodingKeys: String, CodingKey {
            case type = "Type", subject = "SubjectText", subjectAbbrev = "SubjectAbbrev", teacher = "TeacherFullname", teacherAbbrev = "Teacher"
            case room = "Room", roomFull = "RoomFullName", groups = "GroupsNames", cycles = "CycleAbbreviations", begin = "Begin", end = "End"
            case changed = "HasChanged", changeCode = "InfoChangeCode"
        }
    }

    /// Czech day abbreviations (the requests ask for Czech), and English ones.
    static let weekdays: [String: Weekday] = ["po": .monday, "ut": .tuesday, "st": .wednesday, "ct": .thursday, "pa": .friday, "so": .saturday,
                                              "ne": .sunday, "mo": .monday, "tu": .tuesday, "we": .wednesday, "th": .thursday, "fr": .friday,
                                              "sa": .saturday, "su": .sunday]

    /// Wrong types, a missing day list, unknown day names, repeated days or dates that are not the asked week are `unreadable`:
    /// a changed page never becomes a guessed timetable.
    init(json: Data, kind: BakalariWeekKind, today: LocalDate) throws(BakalariError) {
        guard let raw = try? TabulaJSON.decodeUntrusted(Raw.self, from: json), let rawDays = raw.days, (1...7).contains(rawDays.count),
              (raw.hours?.count ?? 0) <= 200 else { throw .unreadable }
        self.kind = kind
        var periods: [Period] = []
        for hour in raw.hours ?? [] {
            guard let start = hour.begin.flatMap(Self.time), let end = hour.end.flatMap(Self.time), start < end else { continue }
            periods.append(Period(caption: ICSExpansion.clean(hour.caption ?? ""), start: start, end: end))
        }
        periods.sort { ($0.start, $0.end) < ($1.start, $1.end) }
        var kept: [Period] = []
        for period in periods where !period.caption.isEmpty && (kept.last.map { $0.end <= period.start } ?? true)
            && !kept.contains(where: { $0.caption == period.caption }) {
            kept.append(period)
        }
        self.periods = Array(kept.prefix(ShareLimits.maxPeriodsPerSchedule))
        let reference = kind == .next ? today.adding(days: 7) : today
        var days: [Day] = [], unreadable = 0, atomCount = 0
        for rawDay in rawDays {
            guard let weekday = rawDay.abbrev.flatMap({ Self.weekdays[ImportText.fold($0)] }), !days.contains(where: { $0.weekday == weekday })
            else { throw .unreadable }
            var date: LocalDate?
            if kind != .permanent {
                guard let found = rawDay.date.flatMap({ Self.date($0, near: reference) }), found.weekday == weekday else { throw .unreadable }
                date = found
            }
            var atoms: [Atom] = []
            for slot in rawDay.hours ?? [] {
                for atom in slot.atoms ?? [] {
                    atomCount += 1
                    guard atomCount <= Self.maxAtoms else { throw .tooLarge }
                    guard let start = atom.begin.flatMap(Self.time), let end = atom.end.flatMap(Self.time), start < end,
                          atom.type == "atom" || atom.type == "removed" else { unreadable += 1; continue }
                    let groups = (atom.groups ?? "").replacingOccurrences(of: "<", with: ",<").split(separator: ",")
                        .map { ICSExpansion.clean(BakalariPage.htmlText($0)) }.filter { !$0.isEmpty }
                    atoms.append(Atom(subject: Self.text(atom.subject) ?? Self.text(atom.subjectAbbrev), subjectShort: Self.text(atom.subjectAbbrev),
                                      teacher: Self.text(atom.teacher) ?? Self.text(atom.teacherAbbrev), room: Self.text(atom.room) ?? Self.text(atom.roomFull),
                                      groups: Array(Set(groups)).sorted(), cycles: Array(Set((atom.cycles ?? []).compactMap(Self.text))).sorted(),
                                      start: start, end: end, cancelled: atom.type == "removed" || atom.changeCode == 0 || atom.changeCode == 5,
                                      changed: atom.changed ?? false))
                }
            }
            let offName = Self.text(rawDay.offName)
            days.append(Day(weekday: weekday, date: date, offName: offName ?? (rawDay.off == true ? "" : nil), atoms: atoms))
        }
        let dates = days.compactMap(\.date)
        if let first = dates.min(), let last = dates.max(), first.days(to: last) > 6 { throw .unreadable }
        self.days = days.sorted { $0.weekday < $1.weekday }
        self.unreadable = unreadable
    }

    /// Clean single-line text, `nil` when empty.
    static func text(_ value: String?) -> String? { value.map(ICSExpansion.clean).flatMap { $0.isEmpty ? nil : $0 } }

    /// "8:00", "08:00:00".
    static func time(_ text: String) -> LocalTime? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":", omittingEmptySubsequences: false)
        guard (2...3).contains(parts.count), parts.allSatisfy({ (1...2).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let hour = Int(parts[0]), let minute = Int(parts[1]) else { return nil }
        return LocalTime(hour: hour, minute: minute)
    }

    /// "4.1." (or "4.1.2027") as the date nearest to `reference` (the page gives no year; a week can cross New Year). More than
    /// two weeks away is not the asked week: `nil`.
    static func date(_ text: String, near reference: LocalDate) -> LocalDate? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ".", omittingEmptySubsequences: true)
        guard (2...3).contains(parts.count), parts.allSatisfy({ (1...4).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let day = Int(parts[0]), let month = Int(parts[1]) else { return nil }
        let years = parts.count == 3 ? [Int(parts[2]) ?? 0] : [reference.year - 1, reference.year, reference.year + 1]
        let best = years.compactMap { LocalDate(year: $0, month: month, day: day) }.min { abs(reference.days(to: $0)) < abs(reference.days(to: $1)) }
        return best.flatMap { abs(reference.days(to: $0)) <= 14 ? $0 : nil }
    }
}
