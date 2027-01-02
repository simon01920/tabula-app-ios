import Foundation

/// A recurring lesson: subject + when (rotation day, slot) + validity + optional fields.
///
/// Optional fields: `nil` or empty means "inherit the subject default, else absent". The field-visibility
/// rule is applied by the UI; placeholders are never stored.
public struct Lesson: SyncEntity {
    public typealias ID = EntityID<Lesson>
    public static let entityType: EntityType = .lesson

    /// Stable identifier.
    public var id: ID
    /// Sync metadata.
    public var meta: EntityMeta
    /// Owning timetable.
    public var timetableID: Timetable.ID
    /// Subject taught (same timetable).
    public var subjectID: Subject.ID
    /// Day key and optional cycle weeks.
    public var occurrence: LessonOccurrenceRule
    /// Period(s) of the bell schedule, or explicit times.
    public var slot: LessonSlot
    /// Date restriction (always, some terms, a date range).
    public var validity: LessonValidity
    /// Room; empty → subject default.
    public var room: String?
    /// Building/faculty; empty → subject default.
    public var building: String?
    /// Teacher; empty → subject default.
    public var teacher: String?
    /// Lecture/seminar/lab/…
    public var lessonType: LessonType?
    /// Free-form notes.
    public var notes: String?
    /// Items to bring (feeds the "pack tonight" reminder). Order is the user's.
    public var bringList: [String]
    /// The online-lesson link a school connection gave (ПС-Розклад), never the student's note. The sync writes only what
    /// `OnlineLessonLink.validated` accepts; a stored value is kept as decoded (store, iCloud, backup: nothing another version
    /// wrote is dropped) and checked where it is read: open it only through `OnlineLessonLink.url(_:)`. Added 2027-01-02
    /// (owner-approved), optional; never in share payloads, widgets, the watch or notifications.
    public var link: String? = nil

    /// Creates a lesson.
    public init(id: ID, meta: EntityMeta, timetableID: Timetable.ID, subjectID: Subject.ID,
                occurrence: LessonOccurrenceRule, slot: LessonSlot, validity: LessonValidity = .always,
                room: String? = nil, building: String? = nil, teacher: String? = nil,
                lessonType: LessonType? = nil, notes: String? = nil, bringList: [String] = []) {
        self.id = id
        self.meta = meta
        self.timetableID = timetableID
        self.subjectID = subjectID
        self.occurrence = occurrence
        self.slot = slot
        self.validity = validity
        self.room = room
        self.building = building
        self.teacher = teacher
        self.lessonType = lessonType
        self.notes = notes
        self.bringList = bringList
    }
}

/// Where a lesson sits in the day.
///
/// JSON: `{"kind":"period","periodID":"…","span":2}` or `{"kind":"time","start":"08:00","end":"09:30"}`.
public enum LessonSlot: Hashable, Sendable {
    /// Starts at period `periodID` and covers `span` (≥ 1) consecutive **lesson** periods of the applicable
    /// bell schedule; the occurrence runs from the first period's start to the last one's end, including any
    /// break periods in between.
    case period(Period.ID, span: Int)
    /// Explicit wall-clock times; `end > start` (no lesson spans midnight).
    case time(start: LocalTime, end: LocalTime)
}

extension LessonSlot: Codable {
    private enum CodingKeys: String, CodingKey { case kind, periodID, span, start, end }

    /// Decodes the tagged union; an unknown kind is a decoding error (closed union).
    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let kind = try container.decodeKind(forKey: .kind)
        switch kind {
        case "period":
            self = .period(try container.decode(Period.ID.self, forKey: .periodID),
                           span: try container.decode(Int.self, forKey: .span))
        case "time":
            self = .time(start: try container.decode(LocalTime.self, forKey: .start),
                         end: try container.decode(LocalTime.self, forKey: .end))
        default:
            throw TabulaCodingError.unknownKind(kind, key: .kind, in: container, type: "LessonSlot")
        }
    }

    /// Encodes the tagged union.
    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case let .period(periodID, span):
            try container.encode("period", forKey: .kind)
            try container.encode(periodID, forKey: .periodID)
            try container.encode(span, forKey: .span)
        case let .time(start, end):
            try container.encode("time", forKey: .kind)
            try container.encode(start, forKey: .start)
            try container.encode(end, forKey: .end)
        }
    }
}

/// On which dates a recurring lesson exists (before rotation and overrides).
///
/// JSON: `{"kind":"always"}`, `{"kind":"terms","termIDs":[…ascending…]}` or
/// `{"kind":"range","range":{"end":"…","start":"…"}}`.
/// **Open union** (since the pre-freeze QA): an unknown kind, a missing kind or a non-object decodes as
/// `.unknown` and re-encodes unchanged. Such a lesson is **not shown** on any date (it may be a narrower
/// restriction this version cannot evaluate), validation reports `unknownValue` as a **warning**, and share
/// export leaves the lesson out. A known kind with a malformed payload is a decoding error.
public enum LessonValidity: Hashable, Sendable {
    /// Every date.
    case always
    /// Only on dates inside one of these terms (e.g. winter semester only).
    case terms(Set<Term.ID>)
    /// Only on dates inside this inclusive range.
    case range(LocalDateRange)
    /// A validity kind from a newer app version; preserved, admits no date.
    case unknown(JSONValue)

    /// `false` for `.unknown`.
    public var isKnown: Bool {
        if case .unknown = self { return false }
        return true
    }
}

extension LessonValidity: Codable {
    private enum CodingKeys: String, CodingKey { case kind, termIDs, range }

    /// Decodes a known kind, or preserves the whole value as `.unknown`.
    public init(from decoder: any Decoder) throws {
        guard let container = try? decoder.container(keyedBy: CodingKeys.self),
              let kind = (try? container.decodeIfPresent(String.self, forKey: .kind)) ?? nil else {
            self = .unknown(try JSONValue(from: decoder))
            return
        }
        switch kind {
        case "always": self = .always
        case "terms": self = .terms(Set(try container.decode([Term.ID].self, forKey: .termIDs)))
        case "range": self = .range(try container.decode(LocalDateRange.self, forKey: .range))
        default: self = .unknown(try JSONValue(from: decoder))
        }
    }

    /// Encodes the tagged union (`termIDs` ascending); `.unknown` re-encodes its JSON unchanged.
    public func encode(to encoder: any Encoder) throws {
        if case .unknown(let raw) = self {
            try raw.encode(to: encoder)
            return
        }
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .always:
            try container.encode("always", forKey: .kind)
        case .terms(let ids):
            try container.encode("terms", forKey: .kind)
            try container.encodeSorted(ids, forKey: .termIDs)
        case .range(let range):
            try container.encode("range", forKey: .kind)
            try container.encode(range, forKey: .range)
        case .unknown:
            break
        }
    }
}

/// A term or semester of a timetable (lesson validity, rotation context, exam periods).
public struct Term: SyncEntity {
    public typealias ID = EntityID<Term>
    public static let entityType: EntityType = .term

    /// Stable identifier.
    public var id: ID
    /// Sync metadata.
    public var meta: EntityMeta
    /// Owning timetable.
    public var timetableID: Timetable.ID
    /// Name (user text, e.g. "Winter semester").
    public var name: String
    /// Inclusive date range.
    public var range: LocalDateRange

    /// Creates a term.
    public init(id: ID, meta: EntityMeta, timetableID: Timetable.ID, name: String, range: LocalDateRange) {
        self.id = id
        self.meta = meta
        self.timetableID = timetableID
        self.name = name
        self.range = range
    }
}

/// A holiday/vacation/exam-period range during which regular lessons do not take place.
public struct CalendarBreak: SyncEntity {
    public typealias ID = EntityID<CalendarBreak>
    public static let entityType: EntityType = .calendarBreak

    /// Stable identifier.
    public var id: ID
    /// Sync metadata.
    public var meta: EntityMeta
    /// Timetable it applies to; `nil` = every timetable.
    public var timetableID: Timetable.ID?
    /// Name (user text, e.g. "Christmas holidays").
    public var name: String
    /// Inclusive date range.
    public var range: LocalDateRange
    /// Holiday, vacation, exam period, no school, … (open).
    public var kind: BreakKind

    /// Creates a calendar break.
    public init(id: ID, meta: EntityMeta, timetableID: Timetable.ID? = nil, name: String, range: LocalDateRange,
                kind: BreakKind = .holiday) {
        self.id = id
        self.meta = meta
        self.timetableID = timetableID
        self.name = name
        self.range = range
        self.kind = kind
    }
}

/// The check of `Lesson.link` and `SchoolLesson.link` (DOMAIN_MODEL §3.5), by its own rule so Darwin and Linux agree (Foundation
/// parses URLs differently on each and decodes percent signs in hosts): printable ASCII without a backslash, at most `maxBytes` bytes,
/// `https://` (any case, kept as written), then an authority up to the first `/`, `?`, `#` or the end that is `host`, `host:port`
/// or `[ipv6]` with an optional port (1–5 digits). A host has only `A–Z a–z 0–9 . -`, 1…253 bytes, no empty label, no label that
/// starts or ends with a hyphen (so no `@`, `%` or user info; punycode `xn--` passes, raw IDN does not).
public enum OnlineLessonLink {
    public static let maxBytes = 500

    /// `text` unchanged when it passes, else `nil` (never repaired).
    public static func validated(_ text: String?) -> String? {
        guard let text, host(of: text) != nil else { return nil }
        return text
    }

    /// The URL to open, or `nil` when the text does not pass `validated`.
    public static func url(_ text: String?) -> URL? { validated(text).flatMap(URL.init(string:)) }

    /// The host to show instead of the whole link, lower-cased ("meet.example", "[2001:db8::1]"), from the same parse.
    public static func host(_ text: String?) -> String? { text.flatMap(host(of:)) }

    private static func host(of text: String) -> String? {
        guard (1...maxBytes).contains(text.utf8.count), text.unicodeScalars.allSatisfy({ (0x21...0x7E).contains($0.value) && $0 != "\\" }),
              text.prefix(8).lowercased() == "https://" else { return nil }
        var host = text.dropFirst(8).prefix { !"/?#".contains($0) }
        var port: Substring?
        if host.hasPrefix("[") {
            guard let close = host.firstIndex(of: "]") else { return nil }
            let inner = host[host.index(after: host.startIndex)..<close], after = host[host.index(after: close)...]
            guard (2...45).contains(inner.count), inner.contains(":"), inner.allSatisfy({ $0.isHexDigit || $0 == ":" || $0 == "." }),
                  after.isEmpty || after.first == ":" else { return nil }
            if !after.isEmpty { port = after.dropFirst() }
            host = host[...close]
        } else {
            if let colon = host.firstIndex(of: ":") {
                port = host[host.index(after: colon)...]
                host = host[..<colon]
            }
            guard (1...253).contains(host.utf8.count), host.split(separator: ".", omittingEmptySubsequences: false).allSatisfy({ label in
                !label.isEmpty && label.first != "-" && label.last != "-" && label.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" }
            }) else { return nil }
        }
        if let port, !(1...5).contains(port.count) || !port.allSatisfy(\.isNumber) { return nil }
        return host.lowercased()
    }
}
