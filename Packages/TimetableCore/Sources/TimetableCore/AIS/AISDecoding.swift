import Foundation

// Shared reading of AIS answers (owner's coordinator decision M1, 2026-12-31): several spellings of a field are accepted where clients
// disagree. Always refused, with the field's name and never its value: an unknown key at the root, a missing required field, a wrong
// type, an unknown value of a known field. An unknown key inside a list item (`AISObject.classify`): empty value → ignored; a name about
// cancelling, moving, substituting, signing off or repeating → refused; a name about groups, enrolment, state or validity → imported but
// listed in `uncertainFields`; anything else → ignored. Ignored names go to `unknownFields`. Nothing is guessed into the database.

/// What one read produced, before `AISSnapshot.make` joins the reads.
public struct AISRead<Part: Hashable & Sendable>: Hashable, Sendable {
    /// Subjects the part refers to.
    public var subjects: [SchoolSubject]
    public var part: Part
    /// Items understood but left out on purpose (a letter grade of a subject without credits), shown as a count.
    public var leftOut: Int
    /// Names of keys inside list items that were ignored (never values), for the volunteer report.
    public var unknownFields: [String]
    /// Names of unknown keys inside items that could mean the item is not the student's (group, enrolment, state, validity): the
    /// items were imported, and the preview says some may not apply.
    public var uncertainFields: [String]
    /// Timetable reads with odd/even weeks: what the user's odd-week answer belongs to (AiS2: first date of those lessons, UIS: the
    /// term ID). Keep it with the answer and pass it back in `AISWeekAnchor.oddWeek`: a different one means "ask again".
    public var weekTerm: String?

    public init(subjects: [SchoolSubject], part: Part, leftOut: Int = 0, unknownFields: [String] = [], uncertainFields: [String] = [],
                weekTerm: String? = nil) {
        self.subjects = subjects
        self.part = part
        self.leftOut = leftOut
        self.unknownFields = unknownFields
        self.uncertainFields = uncertainFields
        self.weekTerm = weekTerm
    }
}

/// How odd and even weeks are counted for one timetable.
public enum AISWeekAnchor: Hashable, Sendable {
    /// The user said the week containing `containing` is odd, for the term `term` (`AISRead.weekTerm` of that time; `nil` the first
    /// time). A timetable of another term throws `weekParityNeeded` so the user is asked again.
    case oddWeek(containing: LocalDate, term: String?)
    /// Odd = odd ISO calendar week, also across a 53-week year (2026: W53 and W01 are both odd).
    case calendarWeeks
}

/// The person a connection belongs to, only from the refresh's own proof read (`AiS2.person`, `UIS.person`), compared there with
/// the stored one. `AISSnapshot.make` takes nothing else, so a refresh cannot write another student's data into this connection.
public struct AISPerson: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let university: AISUniversity
    /// AiS2 study ID or UIS student number: store it with the connection, never log it.
    public let id: String

    /// `stored` is the connection's person (`nil` when connecting); another one is `wrongPerson`.
    init(university: AISUniversity, id: String, stored: String?) throws(AISError) {
        if let stored, stored != id { throw .wrongPerson }
        self.university = university
        self.id = id
    }

    public var description: String { "AISPerson(\(university.id))" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["university": university.id]) }
}

/// One refresh's snapshot plus what the preview shows besides it.
public struct AISSnapshot: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let snapshot: SchoolSnapshot
    /// Items left out on purpose, by kind (grades of subjects without credits).
    public let leftOut: [SchoolSyncKind: Int]
    /// Ignored key names of all reads, for the volunteer report.
    public let unknownFields: [String]
    /// Uncertain key names of all reads (`AISRead.uncertainFields`).
    public let uncertainFields: [String]

    // The snapshot's scope holds the person's ID: never in logs.
    public var description: String { "AISSnapshot(\(snapshot.source), \(snapshot.subjects.count) subjects)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["source": snapshot.source, "leftOut": leftOut.count]) }

    /// One snapshot from the reads of one refresh. Subjects are joined by external ID (the first name read wins) and sorted, so the
    /// same answers always give the same snapshot. `nil` parts were not read and change nothing (SCHOOL_SYNC.md §2).
    public static func make(person: AISPerson, name: String,
                            timetable: AISRead<SchoolTimetable>? = nil, changes: AISRead<SchoolPart<SchoolChange>>? = nil,
                            grades: AISRead<SchoolPart<SchoolGrade>>? = nil, exams: AISRead<SchoolPart<SchoolExam>>? = nil) -> AISSnapshot {
        var subjects: [String: SchoolSubject] = [:]
        let all = (timetable?.subjects ?? []) + (changes?.subjects ?? []) + (grades?.subjects ?? []) + (exams?.subjects ?? [])
        for subject in all {
            if var known = subjects[subject.externalID] {
                if known.shortName == nil { known.shortName = subject.shortName }
                if known.credits == nil { known.credits = subject.credits }
                subjects[subject.externalID] = known
            } else {
                subjects[subject.externalID] = subject
            }
        }
        let university = person.university
        let snapshot = SchoolSnapshot(source: university.product.source, scope: university.scope(person: person.id), name: name,
                                      subjects: subjects.values.sorted(by: AISText.subjectOrder), timetable: timetable?.part,
                                      changes: changes?.part, grades: grades?.part, exams: exams?.part)
        let counts: [(SchoolSyncKind, Int?)] = [(.lessons, timetable?.leftOut), (.changes, changes?.leftOut), (.grades, grades?.leftOut),
                                                (.exams, exams?.leftOut)]
        let unknown = [timetable?.unknownFields, changes?.unknownFields, grades?.unknownFields, exams?.unknownFields].compactMap { $0 }.joined()
        let uncertain = [timetable?.uncertainFields, changes?.uncertainFields, grades?.uncertainFields, exams?.uncertainFields]
            .compactMap { $0 }.joined()
        return AISSnapshot(snapshot: snapshot, leftOut: Dictionary(uniqueKeysWithValues: counts.compactMap { kind, count in
            count.flatMap { $0 > 0 ? (kind, $0) : nil }
        }), unknownFields: Set(unknown).sorted(), uncertainFields: Set(uncertain).sorted())
    }
}

/// Names of fields that were not understood, collected while decoding.
struct AISReport {
    private(set) var fields: Set<String> = []
    /// Ignored keys inside list items.
    private(set) var ignored: Set<String> = []
    /// Unknown keys inside items that were imported anyway but may mean "not the student's".
    private(set) var uncertain: Set<String> = []

    mutating func add(_ path: String) { if fields.count < 40 { fields.insert(path) } }

    mutating func ignore(_ path: String) { if ignored.count < 40 { ignored.insert(path) } }

    mutating func doubt(_ path: String) { if uncertain.count < 40 { uncertain.insert(path) } }

    func finish() throws(AISError) {
        if !fields.isEmpty { throw .unexpectedAnswer(fields: fields.sorted()) }
    }

    var unknownFields: [String] { ignored.sorted() }
    var uncertainFields: [String] { uncertain.sorted() }
}

/// One JSON object: every key must be known at the root; inside list items unknown keys are classified (`classify`).
struct AISObject {
    let members: [String: JSONValue]
    let path: String

    /// Folded name parts that mean cancelled, moved, substituted, signed off or repeating: refused when the value is not empty.
    static let refusedNameParts = ["zrus", "storno", "cancel", "odpad", "presun", "nahrad", "supl", "odhlas", "tyzd", "tyden", "week",
                                   "parit", "pravid", "period", "freq", "cykl", "cycle"]
    /// Folded name parts about group, enrolment, state or validity: imported, but listed in `uncertainFields`.
    static let uncertainNameParts = ["skup", "group", "kruz", "zapis", "zaps", "regist", "prihl", "stav", "status", "state", "platn",
                                     "valid", "datum", "date", "aktiv", "active"]

    enum Kind { case ignored, refused, uncertain }

    /// What an unknown key inside a list item means: empty values say nothing; the name decides the rest.
    static func classify(_ key: String, _ value: JSONValue) -> Kind {
        switch value {
        case .null, .bool(false), .integer(0), .array([]): return .ignored
        case .double(let number) where number == 0: return .ignored
        case .string(let text) where AISText.clean(text).isEmpty: return .ignored
        default: break
        }
        let folded = ImportText.fold(key).lowercased()
        if refusedNameParts.contains(where: folded.contains) { return .refused }
        if uncertainNameParts.contains(where: folded.contains) { return .uncertain }
        return .ignored
    }

    /// `nil` (reported) when `value` is not an object. Unknown keys are refused at `(root)`, else classified.
    init?(_ value: JSONValue, path: String, known: Set<String>, report: inout AISReport) {
        guard case .object(let members) = value else { report.add(path); return nil }
        self.members = members
        self.path = path
        for (key, member) in members where !known.contains(key) {
            let name = path + "." + Self.safeName(key)
            guard path != "(root)" else { report.add(name); continue }
            switch Self.classify(key, member) {
            case .ignored: report.ignore(name)
            case .refused: report.add(name)
            case .uncertain: report.doubt(name)
            }
        }
    }

    /// A key as it may appear in a report: a plain identifier, else "?" (a key could itself be data).
    static func safeName(_ key: String) -> String {
        let bytes = Array(key.utf8)
        let isLetter = { (b: UInt8) in (0x41...0x5A).contains(b) || (0x61...0x7A).contains(b) || b == 0x5F }
        guard let first = bytes.first, bytes.count <= 40, isLetter(first),
              bytes.allSatisfy({ isLetter($0) || (0x30...0x39).contains($0) }) else { return "?" }
        return key
    }

    /// The first of `keys` that is present and not `null` or an empty string.
    func first(_ keys: [String]) -> (key: String, value: JSONValue)? {
        for key in keys {
            switch members[key] {
            case nil, .null?: continue
            case .string(let text)? where AISText.clean(text).isEmpty: continue
            case let value?: return (key, value)
            }
        }
        return nil
    }

    func has(_ key: String) -> Bool { members[key] != nil }

    /// Cleaned text of a string or integer field; anything else is reported.
    func text(_ keys: String..., report: inout AISReport) -> String? {
        guard let (key, value) = first(keys) else { return nil }
        switch value {
        case .string(let text): return AISText.clean(text)
        case .integer(let number): return String(number)
        default: report.add(path + "." + key); return nil
        }
    }

    /// A number given as a number or as text with a decimal comma or point.
    func number(_ keys: String..., report: inout AISReport) -> Double? {
        guard let (key, value) = first(keys) else { return nil }
        switch value {
        case .integer(let number): return Double(number)
        case .double(let number) where number.isFinite: return number
        case .string(let text):
            // Not `Double(text)`: it takes "0x10", "nan" and "inf" (SchoolNumber is what the Kotlin twin reads).
            if let number = SchoolNumber.double(AISText.clean(text).replacingOccurrences(of: ",", with: ".")) { return number }
        default: break
        }
        report.add(path + "." + key)
        return nil
    }

    /// `true`/`false` as JSON or as the text "true"/"false" (UIS sends booleans as text: mendelu-is-extension reis-data.md).
    func flag(_ keys: String..., report: inout AISReport) -> Bool? {
        guard let (key, value) = first(keys) else { return nil }
        switch value {
        case .bool(let flag): return flag
        case .string(let text) where AISText.clean(text) == "true": return true
        case .string(let text) where AISText.clean(text) == "false": return false
        default: report.add(path + "." + key); return nil
        }
    }

    /// An array field; `null` or missing is `nil`, any other type is reported.
    func list(_ key: String, report: inout AISReport) -> [JSONValue]? {
        switch members[key] {
        case nil, .null?: return nil
        case .array(let items)?: return items
        default: report.add(path + "." + key); return nil
        }
    }

    /// An array field that must be there: missing or `null` is reported too.
    func requiredList(_ key: String, report: inout AISReport) -> [JSONValue]? {
        guard let items = list(key, report: &report) else { report.add(path + "." + key); return nil }
        return items
    }
}

enum AISText {
    /// Control characters and runs of white space become one space; at most 300 characters.
    static func clean(_ text: String) -> String {
        var out = ""
        var space = false
        for scalar in text.unicodeScalars {
            if CharacterSet.whitespacesAndNewlines.contains(scalar) || CharacterSet.controlCharacters.contains(scalar) {
                space = !out.isEmpty
            } else {
                if space { out.unicodeScalars.append(" ") }
                space = false
                out.unicodeScalars.append(scalar)
            }
        }
        return String(out.prefix(300))
    }

    static func subjectOrder(_ a: SchoolSubject, _ b: SchoolSubject) -> Bool {
        let (x, y) = (ImportText.fold(a.name), ImportText.fold(b.name))
        return x != y ? x < y : a.externalID < b.externalID
    }

    /// A subject from a code and a name, either of which may be missing; `nil` when both are.
    static func subject(code: String?, name: String?) -> SchoolSubject? {
        guard let externalID = code ?? name else { return nil }
        return SchoolSubject(externalID: externalID, name: name ?? externalID, shortName: name != nil && code != name ? code : nil)
    }

    /// Unique values in order, joined by ", "; `nil` when empty.
    static func join(_ values: [String]) -> String? {
        var seen = Set<String>()
        let unique = values.filter { !$0.isEmpty && seen.insert($0).inserted }
        return unique.isEmpty ? nil : unique.joined(separator: ", ")
    }
}

enum AISDates {
    /// Accepts `YYYYMMDD` (UIS, mendelu-is-extension), `YYYY-MM-DD` alone or with a time and zone (ais2-exam-watcher `datumEn`; see
    /// `zoned`) and `D.M.YYYY`
    /// with optional spaces and anything after (`datumSk`, ais-euba `skDate`: "18.12.2026, 08.00"). Years 2000…2100 only.
    static func date(_ text: String) -> LocalDate? {
        let bytes = Array(text.utf8)
        let digit = { (i: Int) in i < bytes.count && (0x30...0x39).contains(bytes[i]) }
        func number(_ range: Range<Int>) -> Int? { range.allSatisfy(digit) ? Int(String(decoding: bytes[range], as: UTF8.self)) : nil }
        var result: LocalDate?
        if bytes.count == 8, let y = number(0..<4), let m = number(4..<6), let d = number(6..<8) {
            result = LocalDate(year: y, month: m, day: d)
        } else if bytes.count >= 10, bytes[4] == 0x2D, bytes[7] == 0x2D, !digit(10), let y = number(0..<4), let m = number(5..<7),
                  let d = number(8..<10) {
            guard let day = LocalDate(year: y, month: m, day: d) else { return nil }
            result = bytes.count == 10 ? day : zoned(day, Array(bytes[10...]))
        } else {
            // D.M.YYYY
            var index = 0, parts: [Int] = []
            for part in 0..<3 {
                let start = index
                while digit(index), index - start < (part == 2 ? 4 : 2) { index += 1 }
                guard index > start, let value = number(start..<index) else { return nil }
                if part == 2 { guard index - start == 4, !digit(index) else { return nil } }
                parts.append(value)
                if part < 2 {
                    guard index < bytes.count, bytes[index] == 0x2E else { return nil }
                    index += 1
                    while index < bytes.count, bytes[index] == 0x20 { index += 1 }
                }
            }
            result = LocalDate(year: parts[2], month: parts[1], day: parts[0])
        }
        return result.flatMap { (2000...2100).contains($0.year) ? $0 : nil }
    }

    static let zone = TimeZone(identifier: "Europe/Bratislava")!

    /// The day of `day` + `rest` (`T`/space, `HH:MM[:SS[.fff]]`, then nothing, `Z` or `±HH[:]MM`) in Europe/Bratislava: a time with a
    /// zone is converted ("2026-12-07T23:30:00Z" is 8 December there), a time without one is local. Anything else is `nil`.
    static func zoned(_ day: LocalDate, _ rest: [UInt8]) -> LocalDate? {
        var index = 1
        func two() -> Int? {
            guard index + 2 <= rest.count, rest[index..<(index + 2)].allSatisfy({ (0x30...0x39).contains($0) }) else { return nil }
            defer { index += 2 }
            return Int(String(decoding: rest[index..<(index + 2)], as: UTF8.self))
        }
        guard let first = rest.first, first == UInt8(ascii: "T") || first == 0x20, let hour = two(), hour < 24,
              index < rest.count, rest[index] == 0x3A else { return nil }
        index += 1
        guard let minute = two(), minute < 60 else { return nil }
        var second = 0
        if index < rest.count, rest[index] == 0x3A {
            index += 1
            guard let value = two(), value < 61 else { return nil }
            second = value
            if index < rest.count, rest[index] == 0x2E {
                index += 1
                let start = index
                while index < rest.count, (0x30...0x39).contains(rest[index]) { index += 1 }
                guard index > start else { return nil }
            }
        }
        guard index < rest.count else { return day }
        var offset = 0
        switch rest[index] {
        case UInt8(ascii: "Z"): index += 1
        case UInt8(ascii: "+"), UInt8(ascii: "-"):
            let sign = rest[index] == UInt8(ascii: "-") ? -1 : 1
            index += 1
            guard let hours = two(), hours < 15 else { return nil }
            if index < rest.count, rest[index] == 0x3A { index += 1 }
            guard let minutes = two(), minutes < 60 else { return nil }
            offset = sign * (hours * 3600 + minutes * 60)
        default: return nil
        }
        guard index == rest.count else { return nil }
        let instant = day.daysSinceEpoch * 86_400 + hour * 3600 + minute * 60 + second - offset
        let local = instant + zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(instant)))
        return LocalDate(daysSinceEpoch: Int((Double(local) / 86_400).rounded(.down)))
    }

    /// The first `H:MM` or `HH:MM` in `text` ("09:15 - 10:45 (90min)" → 09:15, as ais-euba `hhmm`).
    static func time(_ text: String) -> LocalTime? {
        let bytes = Array(text.utf8)
        let digit = { (i: Int) in i >= 0 && i < bytes.count && (0x30...0x39).contains(bytes[i]) }
        for colon in bytes.indices where bytes[colon] == 0x3A && digit(colon - 1) && digit(colon + 1) && digit(colon + 2) && !digit(colon + 3) {
            let start = digit(colon - 2) ? colon - 2 : colon - 1
            guard !digit(start - 1) else { continue }
            let hour = Int(String(decoding: bytes[start..<colon], as: UTF8.self))!
            let minute = Int(String(decoding: bytes[(colon + 1)...(colon + 2)], as: UTF8.self))!
            return LocalTime(hour: hour, minute: minute)
        }
        return nil
    }
}

/// Slovak university letter grades (SCHOOL_SYNC_MAIS.md §2, owner decision M-1): A=1, B=1.5, C=2, D=2.5, E=3, FX=4; the weight is the
/// subject's credits and the letter is the grade's title.
public enum AISLetterGrade: String, CaseIterable, Hashable, Sendable {
    case a = "A", b = "B", c = "C", d = "D", e = "E", fx = "FX"

    public init?(text: String) {
        self.init(rawValue: AISText.clean(text).uppercased())
    }

    public var valueHundredths: Int {
        switch self {
        case .a: 100
        case .b: 150
        case .c: 200
        case .d: 250
        case .e: 300
        case .fx: 400
        }
    }
}

/// Odd or even weeks of a lesson.
enum AISWeekParity: Hashable {
    case odd, even

    /// From words only ("nepárny týždeň", "sudý týden", "odd weeks"); a code nobody has shown is `nil`. With `needsWeekWord` the
    /// word for "week" must follow, so a free note that merely contains "párny" is not read (AIS+ schedule.js reads notes that way).
    init?(_ text: String, needsWeekWord: Bool = false) {
        let words = ImportText.fold(text).split { !$0.isLetter }.map(String.init)
        for (index, word) in words.enumerated() {
            let parity: AISWeekParity? = if ["neparny", "neparne", "neparnom", "neparnych", "lichy", "liche", "lichem", "lichych", "odd"]
                .contains(word) { .odd } else if ["parny", "parne", "parnom", "parnych", "sudy", "sude", "sudem", "sudych", "even"]
                .contains(word) { .even } else { nil }
            guard let parity else { continue }
            if needsWeekWord {
                let next = index + 1 < words.count ? words[index + 1] : ""
                guard ["tyzden", "tyzdne", "tyzdni", "tyzdnoch", "tyden", "tydny", "tydnu", "tydnech", "week", "weeks"].contains(next)
                else { continue }
            }
            self = parity
            return
        }
        return nil
    }

    var cycleWeeks: Set<Int> { self == .odd ? [1] : [2] }

    /// The two-week cycle in which the week of `oddWeek` (any day of it) is week 1.
    static func cycle(oddWeek: LocalDate) -> SchoolWeekCycle {
        SchoolWeekCycle(length: 2, labels: nil, anchorDate: oddWeek, anchorWeek: 1)
    }
}

enum AISLessons {
    /// A free-form timetable (lessons at their own times, no bells) with IDs; a two-week cycle when a lesson has odd or even weeks.
    /// `term` is the answer's `weekTerm`.
    static func timetable(subjects: [String: SchoolSubject], lessons: [SchoolLesson], weeks: AISWeekAnchor?, term: String?,
                          report: AISReport) throws(AISError) -> AISRead<SchoolTimetable> {
        var cycle: SchoolWeekCycle?
        let lessons = withIDs(lessons)
        // Without a term from the answer, the odd/even lessons themselves are the term: when they change, ask again.
        let parityIDs = lessons.filter { $0.cycleWeeks != nil }.map(\.externalID).sorted()
        let term = term ?? (parityIDs.isEmpty ? nil : "lessons:" + DerivedUUID.make("ais.weekTerm|" + parityIDs.joined(separator: "\n")).uuidString)
        if !parityIDs.isEmpty {
            switch weeks {
            case nil: throw .weekParityNeeded
            case .oddWeek(let date, let answered)?:
                if let answered, answered != term { throw .weekParityNeeded }
                cycle = AISWeekParity.cycle(oddWeek: date)
            case .calendarWeeks?:
                cycle = SchoolWeekCycle(length: 2, labels: nil, isoWeekParityOffset: 0)
            }
        }
        return AISRead(subjects: subjects.values.sorted(by: AISText.subjectOrder),
                       part: SchoolTimetable(periods: [], days: days(lessons), weekCycle: cycle, lessons: lessons),
                       unknownFields: report.unknownFields, uncertainFields: report.uncertainFields, weekTerm: cycle == nil ? nil : term)
    }

    /// Weekdays shown: Monday–Friday plus any day that has a lesson.
    static func days(_ lessons: [SchoolLesson]) -> Set<Weekday> { Weekday.workweek.union(lessons.map(\.weekday)) }

    /// Content-derived external IDs (subject, type, day, times, weeks, first date), numbered when equal, in a fixed order. AiS2 shows no
    /// lesson ID and UIS's `id` is only seen on dated lessons; room and teacher stay out, so a room change updates the lesson.
    static func withIDs(_ lessons: [SchoolLesson]) -> [SchoolLesson] {
        func key(_ l: SchoolLesson) -> String {
            let weeks = l.cycleWeeks.map { $0.sorted().map(String.init).joined(separator: ",") } ?? "*"
            return [l.subjectID, l.lessonType?.rawValue ?? "", String(l.weekday.rawValue), l.start?.isoString ?? "", l.end?.isoString ?? "",
                    weeks, l.validity.map { "\($0.start)" } ?? ""].joined(separator: "|")
        }
        func order(_ l: SchoolLesson) -> String { key(l) + "|" + (l.validity.map { "\($0.end)" } ?? "") + "|" + [l.room, l.building, l.teacher].map { $0 ?? "" }.joined(separator: "|") }
        var counts: [String: Int] = [:]
        return lessons.sorted { order($0) < order($1) }.map { lesson in
            var lesson = lesson
            let base = key(lesson)
            counts[base, default: 0] += 1
            lesson.externalID = base + "#" + String(counts[base]!)
            return lesson
        }.sorted { ($0.weekday, $0.start?.minuteOfDay ?? 0, $0.externalID) < ($1.weekday, $1.start?.minuteOfDay ?? 0, $1.externalID) }
    }

    /// Week of `cycle` that contains `date` (weeks start on Monday, as at Slovak universities).
    static func cycleWeek(of date: LocalDate, in cycle: SchoolWeekCycle) -> Int {
        if let offset = cycle.isoWeekParityOffset {
            return WeekParity.cycleWeek(for: WeekParity.representativeISOWeek(containing: date, firstWeekday: .monday), policy: .strict,
                                        offset: offset, length: cycle.length)
        }
        let monday = { (d: LocalDate) in d.adding(days: 1 - d.weekday.rawValue) }
        let weeks = monday(cycle.anchorDate).days(to: monday(date)) / 7
        return LocalDate.floorMod(weeks + cycle.anchorWeek - 1, cycle.length) + 1
    }

    /// Whether the weekly `lesson` takes place on `date`.
    static func occurs(_ lesson: SchoolLesson, on date: LocalDate, cycle: SchoolWeekCycle?) -> Bool {
        guard lesson.weekday == date.weekday, lesson.validity?.contains(date) ?? true else { return false }
        guard let weeks = lesson.cycleWeeks, let cycle else { return true }
        return weeks.contains(cycleWeek(of: date, in: cycle))
    }
}
