import Foundation

// Absence tracking (human decisions 2026-11-27, docs/specs/ABSENCES.md): a record of **missed lessons**, not
// attendance. No record means "nothing recorded", never "attended". Synced and in backups, never shared or exported.

/// One missed occurrence of a recurring lesson.
///
/// Identity is the occurrence: (`lessonID`, `date`) — the same pair as `OccurrenceID.lesson(_:on:)`, which a
/// `modifyLesson` override (substitute, room, a move to another time on the same date) never changes. The ID is
/// derived from that pair (`Absence.id(lessonID:date:)`), so marking the same occurrence twice, or on two devices,
/// always yields the same entity and `SyncMerge` folds it into one record.
/// `subjectID`/`lessonType` are a snapshot taken when marking, used **only** when the lesson no longer exists
/// (`AbsenceCounter`); otherwise the lesson's current subject and type decide the group.
public struct Absence: SyncEntity {
    public typealias ID = EntityID<Absence>
    public static let entityType: EntityType = .absence

    /// `Absence.id(lessonID: lessonID, date: date)`.
    public var id: ID
    /// Sync metadata. Clearing a mark tombstones the record; marking again restores it.
    public var meta: EntityMeta
    /// Timetable of the lesson.
    public var timetableID: Timetable.ID
    /// The recurring lesson.
    public var lessonID: Lesson.ID
    /// The occurrence's scheduled date (wall-clock).
    public var date: LocalDate
    /// Snapshot of the lesson's subject when marked.
    public var subjectID: Subject.ID
    /// Snapshot of the lesson's type when marked (`nil` = no type).
    public var lessonType: LessonType?

    /// Creates a record with the derived ID.
    public init(meta: EntityMeta, timetableID: Timetable.ID, lessonID: Lesson.ID, date: LocalDate,
                subjectID: Subject.ID, lessonType: LessonType? = nil) {
        self.id = Self.id(lessonID: lessonID, date: date)
        self.meta = meta
        self.timetableID = timetableID
        self.lessonID = lessonID
        self.date = date
        self.subjectID = subjectID
        self.lessonType = lessonType
    }

    /// The ID of the record for `lessonID` on `date`: a name-based UUID (version 8) from the SHA-256 of
    /// `"tabula.absence.v1|<UPPERCASE-LESSON-UUID>|<yyyy-MM-dd>"`. Frozen: changing it would duplicate records.
    public static func id(lessonID: Lesson.ID, date: LocalDate) -> ID {
        ID(DerivedUUID.make("tabula.absence.v1|\(lessonID.uuidString)|\(date.isoString)"))
    }

    /// The occurrence this record marks.
    public var occurrenceID: OccurrenceID { .lesson(lessonID, on: date) }

    /// `false` for data that did not come from this app's mutations (validation reports it).
    public var hasDerivedID: Bool { id == Self.id(lessonID: lessonID, date: date) }
}

/// How absences are summarised. Open; an unknown value is treated as `.perCourse` (`effective`).
public struct AbsenceMode: OpenVocabulary {
    public let rawValue: String
    public init(rawValue: String) { self.rawValue = rawValue }

    /// Per subject × lesson type, compared with allowances (university).
    public static let perCourse = AbsenceMode(rawValue: "perCourse")
    /// One total of missed lessons (schools).
    public static let overall = AbsenceMode(rawValue: "overall")

    public static let knownValues: [AbsenceMode] = [.perCourse, .overall]

    /// `self` when known, else `.perCourse`.
    public var effective: AbsenceMode { isKnown ? self : .perCourse }
}

/// Which dates absences are counted over.
///
/// JSON: `{"kind":"currentTerm"}`, `{"kind":"schoolYear"}`, `{"kind":"range","range":{…}}`,
/// `{"kind":"term","termID":"…"}`. **Open union**: an unknown kind, or a known kind with a malformed payload, is
/// preserved as `.unknown` and counted as `.schoolYear`.
public enum AbsencePeriod: Hashable, Sendable {
    /// The timetable's term containing today; none → the school year.
    case currentTerm
    /// 1 September – 31 August containing today.
    case schoolYear
    /// A custom inclusive range.
    case range(LocalDateRange)
    /// One term; missing or deleted → `.currentTerm`.
    case term(Term.ID)
    /// A kind from a newer app version.
    case unknown(JSONValue)

    /// The inclusive date range counted on `today`. `terms`: the timetable's terms (tombstones are skipped).
    public func dateRange(today: LocalDate, terms: [Term]) -> LocalDateRange {
        let live = terms.filter { !$0.isDeleted }
        switch self {
        case .schoolYear, .unknown:
            return Self.schoolYear(containing: today)
        case .range(let range):
            return range
        case .term(let id):
            if let term = live.first(where: { $0.id == id }) { return term.range }
            return AbsencePeriod.currentTerm.dateRange(today: today, terms: terms)
        case .currentTerm:
            let current = live.filter { $0.range.contains(today) }
                .min { ($0.range.start, $0.id) < ($1.range.start, $1.id) }
            return current?.range ?? Self.schoolYear(containing: today)
        }
    }

    /// 1 September – 31 August containing `date`.
    public static func schoolYear(containing date: LocalDate) -> LocalDateRange {
        let startYear = date.month >= 9 ? date.year : date.year - 1
        let start = LocalDate(year: max(startYear, LocalDate.validYears.lowerBound), month: 9, day: 1) ?? .earliest
        let end = LocalDate(year: min(startYear + 1, LocalDate.validYears.upperBound), month: 8, day: 31) ?? .latest
        return LocalDateRange(start: start, end: end)
    }
}

extension AbsencePeriod: Codable {
    private enum CodingKeys: String, CodingKey { case kind, range, termID }

    /// Decodes a known kind, or preserves the whole value as `.unknown`.
    public init(from decoder: any Decoder) throws {
        guard let container = try? decoder.container(keyedBy: CodingKeys.self),
              let kind = (try? container.decodeIfPresent(String.self, forKey: .kind)) ?? nil else {
            self = .unknown(try JSONValue(from: decoder))
            return
        }
        // A malformed payload is kept as `.unknown` instead of failing the whole settings decode (settings are the root).
        switch kind {
        case "currentTerm": self = .currentTerm
        case "schoolYear": self = .schoolYear
        case "range" where (try? container.decode(LocalDateRange.self, forKey: .range)) != nil:
            self = .range(try container.decode(LocalDateRange.self, forKey: .range))
        case "term" where (try? container.decode(Term.ID.self, forKey: .termID)) != nil:
            self = .term(try container.decode(Term.ID.self, forKey: .termID))
        default: self = .unknown(try JSONValue(from: decoder))
        }
    }

    /// Encodes the tagged union; `.unknown` re-encodes its JSON unchanged.
    public func encode(to encoder: any Encoder) throws {
        if case .unknown(let raw) = self {
            try raw.encode(to: encoder)
            return
        }
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .currentTerm: try container.encode("currentTerm", forKey: .kind)
        case .schoolYear: try container.encode("schoolYear", forKey: .kind)
        case .range(let range):
            try container.encode("range", forKey: .kind)
            try container.encode(range, forKey: .range)
        case .term(let id):
            try container.encode("term", forKey: .kind)
            try container.encode(id, forKey: .termID)
        case .unknown: break
        }
    }
}

/// The allowance that applies to one group.
public enum AbsenceAllowance: Hashable, Sendable {
    /// The lesson type is not tracked (e.g. lectures are not mandatory): no comparison, not listed per course.
    case untracked
    /// No allowance set anywhere.
    case unset
    /// At most this many absences (0 allowed).
    case limit(Int)
}

/// The effective absence settings (not persisted as such; read with `AppSettings.absenceSettings`, written with
/// `AppSettings.setAbsenceSettings(_:)`).
///
/// Lesson-type keys (`typeAllowances`, `untrackedTypes`, `Subject.absenceAllowances`): `AbsenceSettings.key(for:)`,
/// the type's raw value, `""` for "no type".
public struct AbsenceSettings: Hashable, Sendable {
    /// Tracking switched on.
    public var isEnabled: Bool
    /// Summary mode.
    public var mode: AbsenceMode
    /// App-wide default allowance; `nil` = unset.
    public var defaultAllowance: Int?
    /// Counting period.
    public var period: AbsencePeriod
    /// Default allowance per lesson type (between the subject override and the app-wide default).
    public var typeAllowances: [String: Int]
    /// Lesson types that are not tracked.
    public var untrackedTypes: Set<String>

    /// Creates settings.
    public init(isEnabled: Bool, mode: AbsenceMode, defaultAllowance: Int?, period: AbsencePeriod,
                typeAllowances: [String: Int] = [:], untrackedTypes: Set<String> = []) {
        self.isEnabled = isEnabled
        self.mode = mode
        self.defaultAllowance = defaultAllowance
        self.period = period
        self.typeAllowances = typeAllowances
        self.untrackedTypes = untrackedTypes
    }

    /// The defaults for `profile`, used while the user has not set anything (`AppSettings.absenceSettingsCustomized`).
    /// University: on, per course, 2, current term. Elementary/secondary: off, overall, no allowance, school year.
    /// Other: off, per course, no allowance, current term.
    public static func defaults(for profile: UserProfile) -> AbsenceSettings {
        switch profile.effective {
        case .university:
            return AbsenceSettings(isEnabled: true, mode: .perCourse, defaultAllowance: 2, period: .currentTerm)
        case .elementary, .secondary:
            return AbsenceSettings(isEnabled: false, mode: .overall, defaultAllowance: nil, period: .schoolYear)
        default:
            return AbsenceSettings(isEnabled: false, mode: .perCourse, defaultAllowance: nil, period: .currentTerm)
        }
    }

    /// The map key of `type`: its raw value; `nil` or an empty raw value → `""` ("no type").
    public static func key(for type: LessonType?) -> String { type?.rawValue ?? "" }

    /// The default allowance of `type`, if set.
    public func typeAllowance(for type: LessonType?) -> Int? { typeAllowances[Self.key(for: type)] }

    /// Sets (`nil` removes) the default allowance of `type`.
    public mutating func setTypeAllowance(_ allowance: Int?, for type: LessonType?) {
        typeAllowances[Self.key(for: type)] = allowance
    }

    /// `false` when `type` is not tracked.
    public func isTracked(_ type: LessonType?) -> Bool { !untrackedTypes.contains(Self.key(for: type)) }

    /// Marks `type` tracked or not tracked.
    public mutating func setTracked(_ tracked: Bool, for type: LessonType?) {
        if tracked { untrackedTypes.remove(Self.key(for: type)) } else { untrackedTypes.insert(Self.key(for: type)) }
    }

    /// The allowance of the group `type` of `subject`. Order: the subject × type override (which also makes an
    /// untracked type tracked for that subject), "not tracked", the type default, the app-wide default, unset.
    public func allowance(for type: LessonType?, subject: Subject?) -> AbsenceAllowance {
        if let own = subject?.absenceAllowance(for: type) { return .limit(own) }
        if !isTracked(type) { return .untracked }
        if let typed = typeAllowance(for: type) { return .limit(typed) }
        if let fallback = defaultAllowance { return .limit(fallback) }
        return .unset
    }
}

extension AppSettings {
    /// The effective absence settings: the stored choice once the user (or onboarding) set it, else the defaults of
    /// `profile` — so a later profile change never overwrites a choice. Type defaults and untracked types are stored
    /// values in both cases (no profile default).
    public var absenceSettings: AbsenceSettings {
        var result = AbsenceSettings.defaults(for: profile)
        if absenceSettingsCustomized == true {
            result.isEnabled = absenceTrackingEnabled ?? result.isEnabled
            result.mode = absenceMode ?? result.mode
            result.defaultAllowance = absenceDefaultAllowance  // nil = explicitly unset
            result.period = absencePeriod ?? result.period
        }
        result.typeAllowances = absenceTypeAllowances ?? [:]
        result.untrackedTypes = Set(absenceUntrackedTypes ?? [])
        return result
    }

    /// Stores `settings` as the user's explicit choice (every field, plus `absenceSettingsCustomized`).
    public mutating func setAbsenceSettings(_ settings: AbsenceSettings) {
        absenceSettingsCustomized = true
        absenceTrackingEnabled = settings.isEnabled
        absenceMode = settings.mode
        absenceDefaultAllowance = settings.defaultAllowance
        absencePeriod = settings.period
        absenceTypeAllowances = settings.typeAllowances.isEmpty ? nil : settings.typeAllowances
        absenceUntrackedTypes = settings.untrackedTypes.isEmpty ? nil : settings.untrackedTypes.sorted()
    }
}

extension Subject {
    /// This subject's own allowance for lessons of `type`, if set (`nil` → type default / app default).
    public func absenceAllowance(for type: LessonType?) -> Int? {
        absenceAllowances?[AbsenceSettings.key(for: type)]
    }

    /// Sets (`nil` removes) this subject's allowance for lessons of `type`.
    public mutating func setAbsenceAllowance(_ allowance: Int?, for type: LessonType?) {
        var map = absenceAllowances ?? [:]
        map[AbsenceSettings.key(for: type)] = allowance
        absenceAllowances = map.isEmpty ? nil : map
    }
}
