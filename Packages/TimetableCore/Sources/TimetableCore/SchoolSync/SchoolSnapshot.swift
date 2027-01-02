import Foundation

// What a school system said, in Tabula's terms (docs/specs/SCHOOL_SYNC.md §2). No school system is named here: EduPage, MAIS
// and AIS each map their answers to this. Every item has an `externalID`, stable at that system, which `SchoolSyncPlanner` turns
// into a derived entity ID. A `nil` part means "not asked or not allowed" and changes nothing; an empty list means "there are none".

/// One answer of a school system, ready for `SchoolSyncPlanner`. Also kept on the device as the `previous` of the next refresh.
public struct SchoolSnapshot: Codable, Hashable, Sendable {
    /// Format of this value (the device-local connection file stores it).
    public static let currentVersion = 1

    public var version: Int
    /// The system, e.g. "edupage". Part of every derived ID.
    public var source: String
    /// School plus class or pupil, e.g. "school-a|class:-25". Part of every derived ID.
    public var scope: String
    /// Name of a timetable created from it (cleaned name text).
    public var name: String
    /// Every subject an item below refers to, in display order.
    public var subjects: [SchoolSubject]
    /// The weekly timetable.
    public var timetable: SchoolTimetable?
    /// One-day changes; `range` is required (the days that were read).
    public var changes: SchoolPart<SchoolChange>?
    public var grades: SchoolPart<SchoolGrade>?
    public var tasks: SchoolPart<SchoolTask>?
    public var exams: SchoolPart<SchoolExam>?
    /// The school's last version of items that left the answer (`keepingUnread` fills it). Only a baseline for the planner when
    /// such an item comes back: never applied, counted or shown. `nil` in snapshots saved before 2027-01-02 (the fallback then).
    public var departed: SchoolDeparted?

    public init(source: String, scope: String, name: String, subjects: [SchoolSubject] = [], timetable: SchoolTimetable? = nil,
                changes: SchoolPart<SchoolChange>? = nil, grades: SchoolPart<SchoolGrade>? = nil,
                tasks: SchoolPart<SchoolTask>? = nil, exams: SchoolPart<SchoolExam>? = nil) {
        self.version = Self.currentVersion
        self.source = source
        self.scope = scope
        self.name = name
        self.subjects = subjects
        self.timetable = timetable
        self.changes = changes
        self.grades = grades
        self.tasks = tasks
        self.exams = exams
    }
}

extension SchoolSnapshot {
    /// **Store this as the next `previous`, never the bare answer.** This answer with what it did not read taken from `previous`
    /// (same source and scope): a `nil` part is `previous`'s, and items of a read part dated on days it did not read (outside its
    /// `range` or `dates`) stay, together with the subjects those items use. So the planner still knows them: one the user
    /// deleted stays deleted and one the school withdrew is removed at the next read that covers it. The timetable is kept whole
    /// when not read; a read one is taken as it is (its window holds every lesson the planner may still change: the past is frozen).
    public func keepingUnread(from previous: SchoolSnapshot?) -> SchoolSnapshot {
        guard let previous, previous.source == source, previous.scope == scope else { return self }
        func keeping<Item>(_ new: SchoolPart<Item>?, _ old: SchoolPart<Item>?, _ id: (Item) -> String, _ date: (Item) -> LocalDate?) -> SchoolPart<Item>? {
            guard var new else { return old }
            let ids = Set(new.items.map(id))
            new.items += (old?.items ?? []).filter { item in
                guard !ids.contains(id(item)), let day = date(item) else { return false }
                return !(new.range?.contains(day) ?? true) || !(new.dates?.contains(day) ?? true)
            }
            return new
        }
        var result = self
        result.timetable = timetable ?? previous.timetable
        result.changes = keeping(changes, previous.changes, \.externalID, \.date)
        result.grades = keeping(grades, previous.grades, \.externalID, \.date)
        result.tasks = keeping(tasks, previous.tasks, \.externalID, \.due)
        result.exams = keeping(exams, previous.exams, \.externalID, \.date)
        let used = Set((result.timetable?.lessons.map(\.subjectID) ?? []) + (result.changes?.items.compactMap(\.subjectID) ?? [])
            + (result.grades?.items.map(\.subjectID) ?? []) + (result.tasks?.items.compactMap(\.subjectID) ?? [])
            + (result.exams?.items.compactMap(\.subjectID) ?? []))
        result.addSubjects(previous.subjects.filter { used.contains($0.externalID) })
        // Credits not read this time (a term not read, an unreadable cell) stay as the last answer had them.
        let credits = Dictionary(previous.subjects.compactMap { subject in subject.credits.map { (subject.externalID, $0) } },
                                 uniquingKeysWith: { first, _ in first })
        for index in result.subjects.indices where result.subjects[index].credits == nil {
            result.subjects[index].credits = credits[result.subjects[index].externalID]
        }
        result.departed = SchoolDeparted(previous: previous, now: result)
        return result
    }

    /// Adds subjects not in the list yet (by `externalID`), e.g. those of grades read after the timetable.
    public mutating func addSubjects(_ more: [SchoolSubject]) {
        var known = Set(subjects.map(\.externalID))
        subjects += more.filter { known.insert($0.externalID).inserted }
    }
}

/// Per part, the school's last version of items that left the answer, newest departure last (SCHOOL_SYNC §2, "An item that comes
/// back"). When one returns, the planner merges against it as if it were in `previous`: a field follows the school exactly when
/// the school changed it. Bounded: a record whose own date lies more than `maxAgeDays` before the lower median of the dates its
/// part knows goes, and at most `maxPerPart` stay (the earliest departures go first). Kept in the device-local connection file only.
/// A lesson that left a window feed and started before the window is remembered cut like the planner cut it (to the day before
/// the window): that end is the sync's, so it follows the school when the lesson returns.
public struct SchoolDeparted: Codable, Hashable, Sendable {
    public static let maxAgeDays = 400, maxPerPart = 2000

    public var subjects: [SchoolSubject] = []
    public var lessons: [SchoolLesson] = []
    public var changes: [SchoolChange] = []
    public var grades: [SchoolGrade] = []
    public var tasks: [SchoolTask] = []
    public var exams: [SchoolExam] = []

    /// What `now` (the next `previous`) no longer has of `previous` and its remembered records; `nil` when nothing.
    init?(previous: SchoolSnapshot, now: SchoolSnapshot) {
        func remember<Item>(_ kept: [Item], _ left: [Item], _ present: [Item], _ id: (Item) -> String, _ date: (Item) -> LocalDate?) -> [Item] {
            let here = Set(present.map(id))
            var seen = Set<String>()
            // The latest version of each, at its latest departure; one back in the answer is no longer remembered.
            var list = Array((kept + left).reversed().filter { !here.contains(id($0)) && seen.insert(id($0)).inserted }.reversed())
            // The reference is the lower median of the dates the part knows (answer and records), not the newest: one item dated
            // 2100 or 1970 moves it by one rank at most, so it cannot make the other records go (the snapshot carries no clock).
            let dates = (present + list).compactMap(date).sorted()
            if !dates.isEmpty {
                let limit = dates[(dates.count - 1) / 2].adding(days: -Self.maxAgeDays)
                list.removeAll { date($0).map { $0 < limit } ?? false }
            }
            return Array(list.suffix(Self.maxPerPart))
        }
        let old = previous.departed
        subjects = remember(old?.subjects ?? [], previous.subjects, now.subjects, \.externalID) { _ in nil }
        // The planner's window rule (SchoolSyncPlanner `lessons()`): a lesson that left the window and started before it ends the
        // day before the window; remembered so, that cut is not taken for the school's dates when the lesson comes back.
        let window = now.timetable?.range
        let left = (previous.timetable?.lessons ?? []).map { lesson -> SchoolLesson in
            guard let window, let had = lesson.validity, had.start < window.start, had.end >= window.start else { return lesson }
            var cut = lesson
            cut.validity = LocalDateRange(start: had.start, end: window.start.adding(days: -1))
            return cut
        }
        lessons = remember(old?.lessons ?? [], left, now.timetable?.lessons ?? [], \.externalID) { $0.validity?.end }
        changes = remember(old?.changes ?? [], previous.changes?.items ?? [], now.changes?.items ?? [], \.externalID, \.date)
        grades = remember(old?.grades ?? [], previous.grades?.items ?? [], now.grades?.items ?? [], \.externalID, \.date)
        tasks = remember(old?.tasks ?? [], previous.tasks?.items ?? [], now.tasks?.items ?? [], \.externalID, \.due)
        exams = remember(old?.exams ?? [], previous.exams?.items ?? [], now.exams?.items ?? [], \.externalID, \.date)
        if self == SchoolDeparted() { return nil }
    }

    init() {}
}

/// A list that was read, and the dates it covers: `range == nil` = everything the system has. Items outside `range` that are
/// missing from a later answer were simply not asked for, so they are never deleted.
public struct SchoolPart<Item: Codable & Hashable & Sendable>: Codable, Hashable, Sendable {
    public var items: [Item]
    public var range: LocalDateRange?
    /// The days inside `range` that were really read (a day the school did not publish keeps its earlier items); `nil` = all.
    public var dates: Set<LocalDate>?

    public init(items: [Item], range: LocalDateRange? = nil, dates: Set<LocalDate>? = nil) {
        self.items = items
        self.range = range
        self.dates = dates
    }
}

public struct SchoolSubject: Codable, Hashable, Sendable {
    public var externalID: String
    public var name: String
    public var shortName: String?
    /// The course's credits and whether the student earned them; `nil` = not read (changes nothing, SCHOOL_SYNC §2).
    public var credits: SubjectCredits?

    public init(externalID: String, name: String, shortName: String? = nil, credits: SubjectCredits? = nil) {
        self.externalID = externalID
        self.name = name
        self.shortName = shortName
        self.credits = credits
    }
}

/// The weekly timetable: bell periods, school days, an optional week cycle and the lessons. With `periods` empty the timetable
/// is free-form (lessons at their own times, no bell schedule); otherwise it uses a bell schedule of these periods.
public struct SchoolTimetable: Codable, Hashable, Sendable {
    /// Ascending, not overlapping.
    public var periods: [SchoolPeriod]
    public var days: Set<Weekday>
    public var weekCycle: SchoolWeekCycle?
    public var lessons: [SchoolLesson]
    /// The dates a feed of a window covers (`nil` = the whole timetable). A lesson that left the feed is kept when its dates lie
    /// outside, shortened to the days before when it started earlier, and deleted only when it lay inside.
    public var range: LocalDateRange?

    public init(periods: [SchoolPeriod], days: Set<Weekday>, weekCycle: SchoolWeekCycle? = nil, lessons: [SchoolLesson],
                range: LocalDateRange? = nil) {
        self.periods = periods
        self.days = days
        self.weekCycle = weekCycle
        self.lessons = lessons
        self.range = range
    }
}

public struct SchoolPeriod: Codable, Hashable, Sendable {
    public var externalID: String
    /// What the school calls it ("0", "1."), `nil` = numbered by the app.
    public var label: String?
    public var start: LocalTime
    public var end: LocalTime

    public init(externalID: String, label: String?, start: LocalTime, end: LocalTime) {
        self.externalID = externalID
        self.label = label
        self.start = start
        self.end = end
    }
}

/// A cycle of 2…6 weeks. By default the week containing `anchorDate` is `anchorWeek` and weeks count on continuously
/// (`WeekCycleAnchor.referenceWeek`). With `isoWeekParityOffset` the cycle follows the printed calendar week number instead
/// (`WeekCycleAnchor.isoWeekParity`, policy `.strict`): cycle week = (ISO week − 1 + offset) mod length + 1, so after a 53-week
/// year (2026) W53 and W01 are the same week; `anchorDate`/`anchorWeek` are then unused.
public struct SchoolWeekCycle: Codable, Hashable, Sendable {
    public var length: Int
    public var labels: [String]?
    public var anchorDate: LocalDate
    public var anchorWeek: Int
    public var isoWeekParityOffset: Int?

    public init(length: Int, labels: [String]?, anchorDate: LocalDate, anchorWeek: Int) {
        self.length = length
        self.labels = labels
        self.anchorDate = anchorDate
        self.anchorWeek = anchorWeek
    }

    /// A cycle by the printed ISO week number (odd/even weeks for length 2).
    public init(length: Int, labels: [String]?, isoWeekParityOffset offset: Int) {
        self.init(length: length, labels: labels, anchorDate: .earliest, anchorWeek: 1)
        isoWeekParityOffset = offset
    }

    /// The model's anchor.
    public var anchor: WeekCycleAnchor {
        isoWeekParityOffset.map { .isoWeekParity(policy: .strict, offset: $0) } ?? .referenceWeek(date: anchorDate, cycleWeek: anchorWeek)
    }
}

/// A weekly lesson in a bell period (`periodID`, `span`) or at its own times (`start`, `end`): exactly one of the two forms, else
/// the planner leaves it out.
public struct SchoolLesson: Codable, Hashable, Sendable {
    public var externalID: String
    public var subjectID: String
    public var weekday: Weekday
    /// 1-based weeks of `SchoolTimetable.weekCycle`; `nil` = every week.
    public var cycleWeeks: Set<Int>?
    public var periodID: String?
    /// Consecutive periods, ≥ 1 (period form only).
    public var span: Int
    public var start: LocalTime?
    public var end: LocalTime?
    /// Only on these dates (block teaching, part of a term); `nil` = always.
    public var validity: LocalDateRange?
    public var room: String?
    public var building: String?
    public var teacher: String?
    public var lessonType: LessonType?
    /// The school's online-lesson link (ПС-Розклад); the planner stores it only through `OnlineLessonLink.validated`. Not part of any ID.
    public var link: String?
    /// Which part of the class it is for (e.g. sorted group names); not stored, only used to find a lesson that merely moved.
    public var groups: String?

    public init(externalID: String, subjectID: String, weekday: Weekday, cycleWeeks: Set<Int>? = nil, periodID: String? = nil, span: Int = 1,
                start: LocalTime? = nil, end: LocalTime? = nil, validity: LocalDateRange? = nil, room: String? = nil,
                building: String? = nil, teacher: String? = nil, lessonType: LessonType? = nil, groups: String? = nil,
                link: String? = nil) {
        self.groups = groups
        self.link = link
        self.externalID = externalID
        self.subjectID = subjectID
        self.weekday = weekday
        self.cycleWeeks = cycleWeeks
        self.periodID = periodID
        self.span = span
        self.start = start
        self.end = end
        self.validity = validity
        self.room = room
        self.building = building
        self.teacher = teacher
        self.lessonType = lessonType
    }
}

/// A change on one date. `lessonID` names the weekly lesson for `cancel` and `modify`; for `modify` a non-nil field is the new
/// value (an empty room, building or teacher clears it; `periodID` or `start`+`end` moves it); `add` needs `subjectID` and a slot
/// in one of the two forms of `SchoolLesson`; `cancelDay` may carry a `note`.
public struct SchoolChange: Codable, Hashable, Sendable {
    public enum Kind: String, Codable, Hashable, Sendable { case cancel, modify, add, cancelDay }

    public var externalID: String
    public var date: LocalDate
    public var kind: Kind
    public var lessonID: String?
    public var subjectID: String?
    public var periodID: String?
    public var span: Int?
    public var start: LocalTime?
    public var end: LocalTime?
    public var room: String?
    public var building: String?
    public var teacher: String?
    public var note: String?

    public init(externalID: String, date: LocalDate, kind: Kind, lessonID: String? = nil, subjectID: String? = nil,
                periodID: String? = nil, span: Int? = nil, start: LocalTime? = nil, end: LocalTime? = nil, room: String? = nil,
                building: String? = nil, teacher: String? = nil, note: String? = nil) {
        self.externalID = externalID
        self.date = date
        self.kind = kind
        self.lessonID = lessonID
        self.subjectID = subjectID
        self.periodID = periodID
        self.span = span
        self.start = start
        self.end = end
        self.room = room
        self.building = building
        self.teacher = teacher
        self.note = note
    }
}

/// A grade in hundredths (`Grade`'s scale rules).
public struct SchoolGrade: Codable, Hashable, Sendable {
    public var externalID: String
    public var subjectID: String
    public var title: String
    public var valueHundredths: Int
    public var weightHundredths: Int
    public var date: LocalDate

    public init(externalID: String, subjectID: String, title: String, valueHundredths: Int, weightHundredths: Int = 100,
                date: LocalDate) {
        self.externalID = externalID
        self.subjectID = subjectID
        self.title = title
        self.valueHundredths = valueHundredths
        self.weightHundredths = weightHundredths
        self.date = date
    }
}

/// Homework or an assignment (`TaskKind.homework` / `.assignment`).
public struct SchoolTask: Codable, Hashable, Sendable {
    public var externalID: String
    public var subjectID: String?
    public var title: String
    public var kind: TaskKind
    public var due: LocalDate?
    public var notes: String?

    public init(externalID: String, subjectID: String?, title: String, kind: TaskKind, due: LocalDate?, notes: String? = nil) {
        self.externalID = externalID
        self.subjectID = subjectID
        self.title = title
        self.kind = kind
        self.due = due
        self.notes = notes
    }
}

public struct SchoolExam: Codable, Hashable, Sendable {
    public var externalID: String
    public var subjectID: String?
    public var title: String
    public var kind: ExamKind
    public var date: LocalDate
    public var notes: String?

    public init(externalID: String, subjectID: String?, title: String, kind: ExamKind, date: LocalDate, notes: String? = nil) {
        self.externalID = externalID
        self.subjectID = subjectID
        self.title = title
        self.kind = kind
        self.date = date
        self.notes = notes
    }
}
