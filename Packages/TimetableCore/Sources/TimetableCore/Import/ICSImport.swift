import Foundation

// Calendar import (docs/specs/STUDENT_TOOLS.md §4): iCalendar (RFC 5545) → the lessons of a `SharePayloadV1`.
// `ICSReader` reads the file, `ICSExpansion` turns events into dated occurrences, `ICSTimetable` finds the weekly pattern.
// Invariant (property-tested): the imported timetable resolves to exactly those occurrences.

/// One lesson of the file on one date, in the timetable's wall-clock time.
public struct ICSOccurrence: Hashable, Sendable {
    public var date: LocalDate
    public var start: LocalTime
    public var end: LocalTime
    public var subject: String
    public var lessonType: LessonType?
    public var room: String?
}

/// Something the user should know about the import; it does not stop it.
public enum ICSImportNotice: Hashable, Sendable {
    /// Events left out: all-day ones, ones that end after midnight, ones without a name, start or length.
    case allDay(Int), overMidnight(Int), unreadable(Int)
    /// Events whose repetition is not daily or weekly: only their first date was imported.
    case unsupportedRepeat(Int)
    /// Times in a zone nobody knows were taken as they are.
    case unknownTimeZone
    /// Times were converted from this zone (IANA identifier) to the timetable's.
    case convertedTimeZone(String)
    /// The file has lessons outside these dates (or a repetition without an end); they were left out.
    case onlyPeriod(LocalDateRange)

    public var text: LocalizedText {
        switch self {
        case .allDay(let count): return LocalizedText(key: Self.keys[0], args: [.integer(count)])
        case .overMidnight(let count): return LocalizedText(key: Self.keys[1], args: [.integer(count)])
        case .unreadable(let count): return LocalizedText(key: Self.keys[2], args: [.integer(count)])
        case .unsupportedRepeat(let count): return LocalizedText(key: Self.keys[3], args: [.integer(count)])
        case .unknownTimeZone: return LocalizedText(key: Self.keys[4])
        case .convertedTimeZone(let zone): return LocalizedText(key: Self.keys[5], args: [.string(zone)])
        case .onlyPeriod(let range): return LocalizedText(key: Self.keys[6], args: [.date(range.start), .date(range.end)])
        }
    }

    static let keys = ["allDay", "overMidnight", "unreadable", "unsupportedRepeat", "unknownTimeZone", "convertedTimeZone",
                       "onlyPeriod"].map { "import.calendar.notice." + $0 }
}

/// Why nothing could be imported.
public enum ICSImportError: String, Error, Hashable, Sendable, CaseIterable {
    /// Over a limit of `ICSImport` or of the share format.
    case tooLarge
    /// Not an iCalendar file, e.g. the web page of a login form.
    case notACalendar
    /// Cut off or wrongly nested: part of the lessons would be missing.
    case damaged
    /// No event that could be a lesson.
    case noLessons

    public var l10nKey: String { "import.calendar.error." + rawValue }
}

/// A calendar file as a timetable, ready for the import preview (`DatabaseMutation.importShared`).
public struct ICSImportResult: Hashable, Sendable {
    public var payload: SharePayloadV1
    /// Every lesson of the file, ascending by date and time.
    public var occurrences: [ICSOccurrence]
    public var notices: [ICSImportNotice]
    /// One-time events (STUDENT_TOOLS.md §4.1), ascending by date and time (all-day first); apply a choice per event with
    /// `payload(choices:)`. Timed ones are also in `occurrences` and `payload`.
    public var singles: [ICSSingleEvent] = []
    /// The break name `payload` was made with, for `payload(choices:)`.
    var breakName = ""
}

public enum ICSImport {
    /// Largest file, in bytes (5 MB); also the download cap.
    public static let maxBytes = 5 * 1024 * 1024
    static let maxLines = 200_000
    static let maxOccurrences = 20_000
    /// Dates computed for repetitions, so that thousands of long rules cannot hang the import.
    static let maxSteps = 1_000_000

    /// The imported dates: 3 years, from one year before `today`. A rule without an end needs a last date.
    public static func period(today: LocalDate) -> LocalDateRange {
        LocalDateRange(start: today.adding(days: -365), end: today.adding(days: 730))
    }

    /// Reads `data`. `timeZone` is the zone the timetable's times are in (`CalendarContext.timeZone`), `languages` the app
    /// languages (for "(P)" codes), `name` the timetable's name when the file has none, `breakName` the localised name of
    /// a day without lessons ("No school").
    public static func result(from data: Data, timeZone: TimeZone, today: LocalDate, languages: [String], name: String,
                              breakName: String) throws(ICSImportError) -> ICSImportResult {
        let file = try ICSReader.read(data)
        var expansion = ICSExpansion(file: file, timeZone: timeZone, period: period(today: today), languages: languages, findsExams: true)
        try expansion.run()
        // A file with only exam days (all-day) is a timetable without lessons and the exams the student picks.
        guard !expansion.occurrences.isEmpty || !expansion.examDays.isEmpty else { throw .noLessons }
        let occurrences = expansion.occurrences.sorted {
            ($0.date, $0.start, $0.end, $0.subject, $0.lessonType?.rawValue ?? "", $0.room ?? "")
                < ($1.date, $1.start, $1.end, $1.subject, $1.lessonType?.rawValue ?? "", $1.room ?? "")
        }
        let title = file.name.map { ICSExpansion.clean($0) } ?? ""
        let timetableName = title.isEmpty ? name : title
        // No lesson to measure: the usual school lesson length.
        let payload = occurrences.isEmpty ? ICSTimetable.withoutLessons(name: timetableName, timeStructure: .freeForm(defaultDurationMinutes: 45))
            : ICSTimetable.payload(occurrences, name: timetableName, breakName: breakName)
        do {
            _ = try payload.validate()
        } catch {
            if case .tooMany = error { throw .tooLarge }
            throw .damaged
        }
        return ICSImportResult(payload: payload, occurrences: occurrences, notices: expansion.notices,
                               singles: ICSImportResult.singles(occurrences, examKinds: expansion.examKinds, examDays: expansion.examDays),
                               breakName: breakName)
    }
}

// MARK: - Reader

/// A date or date-time property value (§3.3.4, §3.3.5), to the minute.
enum ICSValue: Hashable {
    case day(LocalDate)
    /// `zone` is the TZID parameter; `nil` = floating.
    case local(LocalDateTime, zone: String?)
    case utc(LocalDateTime)

    init?(_ text: Substring, zone: String?) {
        let bytes = Array(text.utf8)
        func number(_ range: Range<Int>) -> Int? {
            var value = 0
            for byte in bytes[range] {
                guard (48...57).contains(byte) else { return nil }
                value = value * 10 + Int(byte - 48)
            }
            return value
        }
        guard bytes.count >= 8, let year = number(0..<4), let month = number(4..<6), let day = number(6..<8),
              let date = LocalDate(year: year, month: month, day: day) else { return nil }
        if bytes.count == 8 {
            self = .day(date)
            return
        }
        guard (bytes.count == 15 || bytes.count == 16 && bytes[15] | 0x20 == UInt8(ascii: "z")), bytes[8] | 0x20 == UInt8(ascii: "t"),
              let hour = number(9..<11), let minute = number(11..<13), let second = number(13..<15), second <= 60,
              let time = LocalTime(hour: hour, minute: minute) else { return nil }
        let value = LocalDateTime(date: date, time: time)
        self = bytes.count == 16 ? .utc(value) : .local(value, zone: zone)
    }
}

struct ICSEvent {
    var uid = ""
    var summary = ""
    var location = ""
    /// DESCRIPTION; the calendar import ignores it, school sync reads groups and teachers from it.
    var description = ""
    /// CATEGORIES, as written (comma-separated).
    var categories = ""
    var isCancelled = false
    var sequence = 0
    var start: ICSValue?
    var end: ICSValue?
    var duration: Int?
    var rules: [String] = []
    /// RDATE values; a PERIOD has its own end or duration.
    var extra: [(start: ICSValue, end: ICSValue?, duration: Int?)] = []
    var excluded: [ICSValue] = []
    var replaces: ICSValue?
    /// EXRULE or RANGE=THISANDFUTURE: not evaluated.
    var hasUnsupported = false
}

struct ICSFile {
    var name: String?
    var events: [ICSEvent] = []
    /// TZID → X-LIC-LOCATION of the file's VTIMEZONEs.
    var zoneLocations: [String: String] = [:]
}

enum ICSReader {
    /// Components nest at most this deep (VCALENDAR › VEVENT › VALARM is 3).
    private static let maxDepth = 8
    private static let eventProperties: Set<String> = ["UID", "SUMMARY", "DESCRIPTION", "CATEGORIES", "LOCATION", "STATUS", "SEQUENCE", "DTSTART", "DTEND", "DURATION",
                                                       "RRULE", "RDATE", "EXDATE", "EXRULE", "RECURRENCE-ID"]

    static func read(_ data: Data) throws(ICSImportError) -> ICSFile {
        guard data.count <= ICSImport.maxBytes else { throw .tooLarge }
        var bytes = [UInt8](data)
        if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { bytes.removeFirst(3) }

        var file = ICSFile()
        var stack: [String] = []
        var hasCalendar = false
        var event = ICSEvent()
        var zone = "", location = ""

        func handle(_ line: ArraySlice<UInt8>) throws(ICSImportError) {
            guard let nameEnd = line.firstIndex(where: { $0 == UInt8(ascii: ":") || $0 == UInt8(ascii: ";") }),
                  nameEnd - line.startIndex <= 40 else { return }
            let name = String(decoding: line[..<nameEnd], as: UTF8.self).uppercased()
            switch name {
            case "BEGIN":
                let component = value(line, nameEnd)
                guard stack.count < maxDepth, component != "VEVENT" || stack.last == "VCALENDAR" else { throw .damaged }
                if component == "VCALENDAR" { hasCalendar = true }
                if component == "VEVENT" { event = ICSEvent() }
                if component == "VTIMEZONE" { (zone, location) = ("", "") }
                stack.append(component)
            case "END":
                guard let open = stack.popLast(), open == value(line, nameEnd) else {
                    throw hasCalendar ? .damaged : .notACalendar
                }
                if open == "VEVENT" { file.events.append(event) }
                if open == "VTIMEZONE", !location.isEmpty { file.zoneLocations[zone] = location }
            default:
                switch stack.last {
                case "VEVENT" where eventProperties.contains(name):
                    let (parameters, value) = split(line, nameEnd)
                    set(name, parameters, value, on: &event)
                case "VTIMEZONE" where name == "TZID": zone = split(line, nameEnd).value
                case "VTIMEZONE" where name == "X-LIC-LOCATION": location = split(line, nameEnd).value
                case "VCALENDAR" where name == "X-WR-CALNAME" || name == "NAME": file.name = unescaped(split(line, nameEnd).value)
                default: break
                }
            }
        }

        // Unfold (§3.1) on bytes: a fold may cut a UTF-8 sequence.
        var logical: [UInt8] = []
        var lines = 0
        var index = 0
        while index < bytes.count {
            let end = bytes[index...].firstIndex(of: UInt8(ascii: "\n")) ?? bytes.count
            lines += 1
            guard lines <= ICSImport.maxLines else { throw .tooLarge }
            let stop = end > index && bytes[end - 1] == UInt8(ascii: "\r") ? end - 1 : end
            if bytes[index] == UInt8(ascii: " ") || bytes[index] == UInt8(ascii: "\t") {
                logical += bytes[min(index + 1, stop)..<stop]
            } else {
                try handle(logical[...])
                logical = Array(bytes[index..<stop])
            }
            index = end + 1
        }
        try handle(logical[...])
        guard hasCalendar else { throw .notACalendar }
        guard stack.isEmpty else { throw .damaged }
        return file
    }

    /// The upper-cased value of a BEGIN or END line.
    private static func value(_ line: ArraySlice<UInt8>, _ nameEnd: Int) -> String {
        split(line, nameEnd).value.trimmingCharacters(in: .whitespaces).uppercased()
    }

    /// Parameters (upper-cased names, unquoted values) and the raw value of `NAME;PARAM="x":value` (§3.1).
    private static func split(_ line: ArraySlice<UInt8>, _ nameEnd: Int) -> (parameters: [String: String], value: String) {
        var parameters: [String: String] = [:]
        var index = nameEnd
        while index < line.endIndex, line[index] == UInt8(ascii: ";") {
            var isQuoted = false
            var end = index + 1
            while end < line.endIndex, isQuoted || (line[end] != UInt8(ascii: ":") && line[end] != UInt8(ascii: ";")) {
                if line[end] == UInt8(ascii: "\"") { isQuoted.toggle() }
                end += 1
            }
            let pair = String(decoding: line[(index + 1)..<end], as: UTF8.self).split(separator: "=", maxSplits: 1)
            if pair.count == 2 {
                parameters[pair[0].uppercased()] = pair[1].trimmingCharacters(in: CharacterSet(charactersIn: "\" "))
            }
            index = end
        }
        return (parameters, String(decoding: line[min(index + 1, line.endIndex)...], as: UTF8.self))
    }

    private static func set(_ name: String, _ parameters: [String: String], _ value: String, on event: inout ICSEvent) {
        let zone = parameters["TZID"]
        func date(_ text: Substring) -> ICSValue? { ICSValue(Substring(text.trimmingCharacters(in: .whitespaces)), zone: zone) }
        switch name {
        case "UID": event.uid = value
        case "SUMMARY": event.summary = unescaped(value)
        case "LOCATION": event.location = unescaped(value)
        case "DESCRIPTION": event.description = unescaped(value)
        case "CATEGORIES": event.categories += (event.categories.isEmpty ? "" : ",") + unescaped(value)
        case "STATUS": event.isCancelled = value.trimmingCharacters(in: .whitespaces).uppercased() == "CANCELLED"
        case "SEQUENCE": event.sequence = Int(value) ?? 0
        case "DTSTART": event.start = date(value[...])
        case "DTEND": event.end = date(value[...])
        case "DURATION": event.duration = duration(value[...])
        case "RRULE": event.rules.append(value)
        case "EXDATE": event.excluded += value.split(separator: ",").compactMap(date)
        case "RDATE":
            for item in value.split(separator: ",") {
                let period = item.split(separator: "/", maxSplits: 1)
                guard let first = period.first, let start = date(first) else { continue }
                event.extra.append((start, period.count == 2 ? date(period[1]) : nil, period.count == 2 ? duration(period[1]) : nil))
            }
        case "EXRULE": event.hasUnsupported = true
        case "RECURRENCE-ID":
            event.replaces = date(value[...])
            if parameters["RANGE"] != nil { event.hasUnsupported = true }
        default: break
        }
    }

    /// Minutes of a DURATION such as "PT1H30M" or "P1W" (§3.3.6); `nil` when malformed or negative.
    private static func duration(_ text: Substring) -> Int? {
        var minutes = 0
        var number: Int?
        var characters = text.uppercased()[...]
        if characters.first == "+" { characters.removeFirst() }
        guard characters.popFirst() == "P" else { return nil }
        for character in characters {
            if let digit = character.wholeNumberValue, character.isASCII {
                number = (number ?? 0) * 10 + digit
                guard number! < 1_000_000 else { return nil }
                continue
            }
            let unit: Int
            switch character {
            case "T" where number == nil: continue
            case "W": unit = 7 * 1440
            case "D": unit = 1440
            case "H": unit = 60
            case "M": unit = 1
            case "S": unit = 0
            default: return nil
            }
            guard let count = number else { return nil }
            minutes += count * unit
            number = nil
        }
        return minutes
    }

    /// TEXT without its escapes (§3.3.11).
    private static func unescaped(_ text: String) -> String {
        guard text.contains("\\") else { return text }
        var result = ""
        var isEscaped = false
        for character in text {
            if isEscaped {
                result.append(character == "n" || character == "N" ? "\n" : character)
                isEscaped = false
            } else if character == "\\" {
                isEscaped = true
            } else {
                result.append(character)
            }
        }
        return result
    }
}
