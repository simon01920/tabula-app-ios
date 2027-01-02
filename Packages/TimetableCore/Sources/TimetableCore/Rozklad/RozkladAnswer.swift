import Foundation

/// The body of an answer, as the app's transport received it.
public struct RozkladAnswer: Hashable, Sendable {
    /// Largest answer read (a whole semester of one group was 180 KB).
    public static let maxBytes = 4 * 1024 * 1024

    public var body: Data

    public init(body: Data) { self.body = body }

    /// The text: UTF-8 when the bytes are valid UTF-8 (a UTF-8 BOM is dropped), else windows-1251 (some servers ignore
    /// `coding_mode`). No Content-Type header switches it.
    /// Control characters become spaces (a raw line break inside a title is invalid JSON, elsewhere it is plain space).
    func text() throws(RozkladError) -> String {
        guard body.count <= Self.maxBytes else { throw .tooLarge }
        let bytes = body.map { $0 < 0x20 ? 0x20 : $0 }
        let text = String(validating: bytes, as: UTF8.self) ?? Self.windows1251(bytes)
        return text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
    }

    /// windows-1251 (written out here: Foundation's legacy encodings are not all there on Linux). 0x98 is unassigned.
    static func windows1251(_ bytes: [UInt8]) -> String {
        var scalars = String.UnicodeScalarView()
        scalars.reserveCapacity(bytes.count)
        for byte in bytes {
            let value: UInt32 = byte < 0x80 ? UInt32(byte) : byte >= 0xC0 ? 0x0410 + UInt32(byte - 0xC0) : UInt32(high[Int(byte - 0x80)])
            scalars.append(Unicode.Scalar(value)!)
        }
        return String(scalars)
    }

    private static let high: [UInt16] = [
        0x0402, 0x0403, 0x201A, 0x0453, 0x201E, 0x2026, 0x2020, 0x2021,
        0x20AC, 0x2030, 0x0409, 0x2039, 0x040A, 0x040C, 0x040B, 0x040F,
        0x0452, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
        0xFFFD, 0x2122, 0x0459, 0x203A, 0x045A, 0x045C, 0x045B, 0x045F,
        0x00A0, 0x040E, 0x045E, 0x0408, 0x00A4, 0x0490, 0x00A6, 0x00A7,
        0x0401, 0x00A9, 0x0404, 0x00AB, 0x00AC, 0x00AD, 0x00AE, 0x0407,
        0x00B0, 0x00B1, 0x0406, 0x0456, 0x0491, 0x00B5, 0x00B6, 0x00B7,
        0x0451, 0x2116, 0x0454, 0x00BB, 0x0458, 0x0405, 0x0455, 0x0457,
    ]

    /// The `psrozklad_export` object. Its `code` says what happened: "0" fine, "-4" nothing found (for lessons: an empty answer,
    /// never "delete"), the rest an error that names what the user can do.
    func export<Content: Decodable>(_ type: Content.Type) throws(RozkladError) -> (content: Content?, code: Int) {
        let text = try self.text()
        guard text.drop(while: { $0 == " " }).first == "{" else { throw .unreadable }
        let data = Data(text.utf8)
        guard let root = try? TabulaJSON.decodeUntrusted(RozkladExport<Header>.self, from: data), let export = root.psrozklad_export else { throw .unreadable }
        let codeText = export.code?.text ?? export.error?.errorcode?.text ?? (export.error == nil ? "0" : nil)
        guard let codeText, let code = Int(codeText.trimmingCharacters(in: .whitespaces)), (-1000...1000).contains(code) else { throw .unreadable }
        switch code {
        case 0: break
        case -4: return (nil, code)
        case -1, -2, -3: throw .notReady
        case -5, -7, -8, -100, -200: throw .busy
        case -90: throw .groupNotFound
        default: throw .unreadable
        }
        guard let wrapped = try? TabulaJSON.decodeUntrusted(RozkladExport<Content>.self, from: data), let content = wrapped.psrozklad_export else {
            throw .unreadable
        }
        return (content, code)
    }
}

/// `{"psrozklad_export": …}`: every answer of the export is wrapped so.
private struct RozkladExport<Content: Decodable>: Decodable { var psrozklad_export: Content? }

/// The code of an answer: `code`, else the error object's `errorcode`.
private struct Header: Decodable {
    struct ErrorObject: Decodable { var errorcode: Loose? }
    var code: Loose?
    var error: ErrorObject?
}

/// A JSON value read as text whatever its type: a string, an integer or a finite number, a Boolean; `null` and anything else
/// (an object, an array) = `nil`. The servers write every field as a string, but a changed version must not fail on "0" vs 0.
struct Loose: Decodable, Hashable {
    var text: String?

    init(from decoder: any Decoder) throws {
        let value = try decoder.singleValueContainer()
        if let string = try? value.decode(String.self) { text = string }
        else if let number = try? value.decode(Int64.self) { text = String(number) }
        else if let number = try? value.decode(Double.self), number.isFinite { text = String(number) }
        else if let flag = try? value.decode(Bool.self) { text = flag ? "true" : "false" }
        else { text = nil }
    }
}

/// One group of the server's list.
public struct RozkladGroup: Codable, Hashable, Sendable {
    /// ПС-Розклад's ID ("-3722"), `RozkladRequest.isGroupID`.
    public var id: String
    public var name: String
    /// The faculty or department it is listed under.
    public var department: String

    public init(id: String, name: String, department: String) {
        self.id = id
        self.name = name
        self.department = department
    }

    public static let maxGroups = 20_000

    /// The group list (`RozkladRequest.groupList`). A row without a name or with an ID that is not an ID is dropped, so one bad
    /// row never hides the others; no group at all is `notPublished`.
    public static func list(answer: RozkladAnswer) throws(RozkladError) -> [RozkladGroup] {
        struct Content: Decodable { var departments: [Department]? }
        struct Department: Decodable { var name: Loose?, objects: [Object]? }
        struct Object: Decodable {
            var name: Loose?, id: Loose?
            enum CodingKeys: String, CodingKey { case name, id = "ID" }
        }
        let (content, _) = try answer.export(Content.self)
        var groups: [RozkladGroup] = [], rows = 0
        for department in content?.departments ?? [] {
            let departmentName = RozkladLesson.clean(department.name?.text) ?? ""
            for object in department.objects ?? [] {
                rows += 1
                guard rows <= maxGroups else { throw .tooLarge }
                guard let id = object.id?.text?.trimmingCharacters(in: .whitespaces), RozkladRequest.isGroupID(id),
                      let name = RozkladLesson.clean(object.name?.text) else { continue }
                groups.append(RozkladGroup(id: id, name: name, department: departmentName))
            }
        }
        guard !groups.isEmpty else { throw .notPublished }
        return groups
    }

    /// Groups whose name contains every word of `text`, ignoring case and diacritics; names that start with the first word first.
    public static func search(_ groups: [RozkladGroup], text: String) -> [RozkladGroup] {
        search(groups, folded: folded(groups), text: text)
    }

    /// The names as the search compares them, folded once for a long list (20 000 groups, searched at every keystroke).
    public static func folded(_ groups: [RozkladGroup]) -> [String] { groups.map { ImportText.fold($0.name) } }

    /// `search(_:text:)` with `folded` = `folded(groups)`, made once when the list loads.
    public static func search(_ groups: [RozkladGroup], folded: [String], text: String) -> [RozkladGroup] {
        let words = ImportText.fold(text).split(separator: " ").map(String.init)
        guard let first = words.first, folded.count == groups.count else { return groups }
        let found = groups.indices.filter { index in words.allSatisfy { folded[index].contains($0) } }
        return found.filter { folded[$0].hasPrefix(first) }.map { groups[$0] } + found.filter { !folded[$0].hasPrefix(first) }.map { groups[$0] }
    }
}

/// One dated lesson as the server gives it (text cleaned and capped).
public struct RozkladLesson: Hashable, Sendable {
    public var date: LocalDate
    /// The pair's number ("4"), `nil` when it gives none.
    public var number: Int?
    /// `nil` when the answer has no real time ("00:00-00:00", empty).
    public var start: LocalTime?
    public var end: LocalTime?
    /// "1 півпара", "2 півпара": half a pair; empty = the whole pair.
    public var half: String?
    /// The title, else the reservation text ("Практика" comes without a title).
    public var subject: String?
    /// The kind as the server writes it ("Л", "Лаб", "ПрС").
    public var kind: String?
    /// The substitute when the server says so ("Заміна! … замість …"), else the teacher (and co-teachers).
    public var teacher: String?
    /// The new room when the server says the lesson moved, else the room.
    public var room: String?
    /// Subgroup, stream or elective text ("підгр. 1", "Збірна група …"); `nil` = the whole group.
    public var group: String?
    /// An https link for an online lesson; never opened by the core, anything else is dropped.
    public var link: String?
    /// The server marks it cancelled ("Заняття відмінено").
    public var cancelled: Bool
    /// The server gave two times that are no lesson ("23:00-01:00" across midnight, an end before the start): such a lesson never
    /// takes another lesson's time. `false` for no time at all ("00:00-00:00", empty).
    public var badTime = false

    /// Single-line text (control and bidi characters removed, at most `ShareLimits.maxNameLength` characters), `nil` when empty.
    static func clean(_ value: String?) -> String? { value.map(ICSExpansion.clean).flatMap { $0.isEmpty ? nil : $0 } }
}

/// A lessons answer (`RozkladRequest.lessons`).
public struct RozkladLessons: Hashable, Sendable {
    public static let maxLessons = 2_000

    /// The group the server says these lessons are for (`object`); `nil` when it sent none (an empty answer).
    public var object: String?
    public var lessons: [RozkladLesson]
    /// Rows without a readable date.
    public var unreadable: Int

    public init(object: String?, lessons: [RozkladLesson], unreadable: Int = 0) {
        self.object = object
        self.lessons = lessons
        self.unreadable = unreadable
    }

    /// "Nothing found" (-4) is an empty answer, not an error: the planner's much-smaller-answer rule decides what it means. Rows
    /// that name two different groups make the answer `unreadable` (it cannot be tied to the asked group).
    public init(answer: RozkladAnswer) throws(RozkladError) {
        struct Content: Decodable { var roz_items: [Item]? }
        struct Item: Decodable {
            var object, date, lesson_number, lesson_time, half, teacher, teachers_add, room, group, title, type: Loose?
            var replacement, reservation, link: Loose?
        }
        let (content, code) = try answer.export(Content.self)
        guard code == 0 else { self.init(object: nil, lessons: []); return }
        guard let items = content?.roz_items else { throw .unreadable }
        guard items.count <= Self.maxLessons else { throw .tooLarge }
        var object: String?, lessons: [RozkladLesson] = [], unreadable = 0
        for item in items {
            guard let date = item.date?.text.flatMap(Self.date) else { unreadable += 1; continue }
            if let name = RozkladLesson.clean(item.object?.text) {
                guard object == nil || object == name else { throw .unreadable }
                object = name
            }
            let times = item.lesson_time?.text.flatMap(Self.times)
            let replacement = RozkladLesson.clean(item.replacement?.text) ?? ""
            let teachers = [item.teacher, item.teachers_add].compactMap { RozkladLesson.clean($0?.text) }.joined(separator: ", ")
            let number = item.lesson_number?.text.flatMap { Int($0.trimmingCharacters(in: .whitespaces)) }.flatMap { (0...20).contains($0) ? $0 : nil }
            let link = item.link?.text.map { $0.trimmingCharacters(in: .whitespaces) }.flatMap { text -> String? in
                guard text.utf8.count <= 500, text.lowercased().hasPrefix("https://"), text.unicodeScalars.allSatisfy({ $0.value > 32 && $0.value < 127 }),
                      URLComponents(string: text)?.host?.isEmpty == false else { return nil }
                return text
            }
            lessons.append(RozkladLesson(
                date: date, number: number, start: times?.0, end: times?.1, half: RozkladLesson.clean(item.half?.text),
                subject: RozkladLesson.clean(item.title?.text) ?? RozkladLesson.clean(item.reservation?.text),
                kind: RozkladLesson.clean(item.type?.text),
                teacher: Self.substitute(replacement) ?? RozkladLesson.clean(teachers),
                room: Self.movedRoom(replacement) ?? RozkladLesson.clean(item.room?.text),
                group: RozkladLesson.clean(item.group?.text), link: link,
                cancelled: replacement.lowercased().contains("відмінено") || replacement.lowercased().contains("скасовано"),
                badTime: times == nil && (item.lesson_time?.text).map(Self.isBadTime) == true))
        }
        self.init(object: object, lessons: lessons, unreadable: unreadable)
    }

    /// "dd.mm.yyyy".
    static func date(_ text: String) -> LocalDate? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3, parts.allSatisfy({ (1...4).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let day = Int(parts[0]), let month = Int(parts[1]), let year = Int(parts[2]), (2000...2100).contains(year) else { return nil }
        return LocalDate(year: year, month: month, day: day)
    }

    /// "08:30-09:50"; "00:00-00:00", an end not after the start or anything else = no time.
    static func times(_ text: String) -> (LocalTime, LocalTime)? {
        let parts = text.split(separator: "-").map { BakalariWeek.time(String($0)) }
        guard parts.count == 2, let start = parts[0], let end = parts[1], start < end else { return nil }
        return (start, end)
    }

    /// Two readable times that are not "00:00-00:00" and whose end is not after the start.
    static func isBadTime(_ text: String) -> Bool {
        let parts = text.split(separator: "-").map { BakalariWeek.time(String($0)) }
        guard parts.count == 2, let start = parts[0], let end = parts[1] else { return false }
        return start >= end && !(start == LocalTime(hour: 0, minute: 0) && end == start)
    }

    /// "Увага! Заміна! <teacher> замість: <teacher>" → the substitute.
    static func substitute(_ text: String) -> String? {
        guard let marker = text.range(of: "Заміна!"), let until = text.range(of: "замість", range: marker.upperBound..<text.endIndex) else { return nil }
        return RozkladLesson.clean(String(text[marker.upperBound..<until.lowerBound]))
    }

    /// "Увага! Заняття перенесено у іншу аудиторію <room>!" → the room.
    static func movedRoom(_ text: String) -> String? {
        guard let marker = text.range(of: "аудиторію") else { return nil }
        return RozkladLesson.clean(String(text[marker.upperBound...]).trimmingCharacters(in: CharacterSet(charactersIn: " !")))
    }
}
